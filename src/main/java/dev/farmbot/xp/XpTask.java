package dev.farmbot.xp;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.CommandParser;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.MiningTarget;
import dev.farmbot.task.MineTask;
import dev.farmbot.task.SpotHolder;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.task.XpTaskAccess;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.ToolGuard;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code xp <levels> [ores|mobfarm|auto]}: farms experience until the bot's experience level reaches the
 * target.
 * <ul>
 * <li><b>ores</b>: drives a {@link MineTask} (caves / strip mining, deposits, tool rules) over every XP ore
 * the best non-Silk-Touch pickaxe can harvest in this dimension ({@link XpPlanner#planOres}); walks over XP
 * orbs that did not fly to it. With a Silk Touch pickaxe in the inventory Baritone's tool switching is
 * turned off and the bot holds the non-Silk-Touch pickaxe itself.</li>
 * <li><b>mobfarm</b>: walks to the saved xp spot, stands there and hits attackable hostiles in reach
 * ({@link XpCombat}, {@link XpGuard}); leaves the spot only to fetch orbs within 4 blocks of it.</li>
 * </ul>
 * Survival modules pre-empt it like any task (suspend/resume).
 */
public final class XpTask extends WorkTask implements SpotHolder {
	enum Phase { ORES, GOING, AT_SPOT, FETCH }

	/** Horizontal distance to the spot centre at which the bot counts as standing on it. */
	static final double SPOT_REACHED = 0.75;
	/** Never further from the spot than this while standing (then it walks back). */
	static final double SPOT_LEAVE = 2.0;
	/** Orbs are fetched only within this distance of the spot. */
	static final double ORB_RADIUS_SPOT = 4.0;
	/** While fetching an orb the bot never gets further than this from the spot. */
	static final double FETCH_LIMIT = 4.5;
	/** Ore mode: orbs within this distance of the bot are fetched. */
	static final double ORB_RADIUS_ORES = 6.0;
	/** Near the spot Baritone may neither break nor place blocks (the farm stays intact). */
	static final double GENTLE_RADIUS = 6.0;
	private static final int ORB_CHECK_TICKS = 10;
	private static final int RECHECK_TICKS = 20;
	private static final int REPATH_TICKS = 40;
	private static final int TOOL_CLICK_TICKS = 10;
	private static final int MAX_QUICK_REPLANS = 3;

	private final int target;
	private final XpPlanner.Mode requested;
	private XpPlanner.Mode mode;
	private Phase phase;
	private int level;
	private float levelProgress;
	private final OrbCollector orbs = new OrbCollector();
	private final XpCombat combat = new XpCombat();
	private long nextOrbCheck;

	// ores
	private MineTask inner;
	private XpPlanner.OrePlan plan;
	private XpPlanner.PickCheck picks;
	private boolean collecting;
	private long lastToolClick = -1000;
	private long lastReplan = -1000;
	private int quickReplans;
	private boolean silkStopReported;

	// mobfarm
	private Home spot;
	private long lastPath = -1000;
	private long phaseSince;
	private boolean nearSpot;
	private boolean announcedSpot;

	public XpTask(int target, XpPlanner.Mode requested) {
		// XP with the canonical command line, for TaskManager/DeathHandler (resume re-parses it)
		super(new BotCommand(BotCommand.Type.XP, "xp " + target + " " + requested.id(), target, requested.id()));
		this.target = target;
		this.requested = requested;
	}

	@Override
	public String name() {
		return "xp " + target + " " + requested.id();
	}

	/** Ore mode gathers items: the auto-deposit may interrupt it when the inventory is full. */
	@Override
	public boolean gathers() {
		return mode == XpPlanner.Mode.ORES;
	}

	/** Near the mob-farm spot Baritone may not break or place blocks (homeGuard reads this every tick). */
	@Override
	public boolean gentle() {
		return mode == XpPlanner.Mode.MOBFARM && nearSpot;
	}

	private static int levelOf(BotContext ctx) {
		return ctx.player().experienceLevel;
	}

	private void readLevel(BotContext ctx) {
		int now = levelOf(ctx);
		if (now > level) {
			XpEvents.event(XpEvents.Type.XP_LEVEL, "level=" + now + " target=" + target);
		}
		level = now;
		levelProgress = ctx.player().experienceProgress;
	}

	// ------------------------------------------------------------------ start

	@Override
	public TaskStatus start(BotContext ctx) {
		level = levelOf(ctx);
		levelProgress = ctx.player().experienceProgress;
		if (XpPlanner.reached(level, target)) {
			XpEvents.event(XpEvents.Type.XP_REACHED, "level=" + level + " target=" + target + " already=true");
			return TaskStatus.done("already at level " + level + " (target " + target + ")");
		}
		Home s = ctx.cfg().xp.spot;
		XpPlanner.Choice c = XpPlanner.chooseMode(requested, s == null ? null : s.dimension(), ctx.dimension());
		if (!c.ok()) {
			XpEvents.event(XpEvents.Type.XP_REFUSED, "reason=" + c.error().replace(' ', '_'));
			return TaskStatus.failed(c.error());
		}
		mode = c.mode();
		XpEvents.event(XpEvents.Type.XP_STARTED, "level=" + level + " target=" + target + " mode=" + mode.id()
				+ " requested=" + requested.id() + " reason=" + c.reason().replace(' ', '_'));
		if (mode == XpPlanner.Mode.ORES) {
			return startOres(ctx);
		}
		spot = s;
		if (XpCombat.bestWeapon(ctx, true) < 0) {
			XpEvents.event(XpEvents.Type.XP_REFUSED, "reason=no_weapon");
			return TaskStatus.failedNoTool("the mob farm needs a usable sword or axe (none above its durability limit)",
					"sword", ItemRanks.TIER_WOOD);
		}
		phase = Phase.GOING;
		phaseSince = ctx.tick();
		ctx.chat().reply(ctx.bot().tasks().owner(), "XP from the mob farm (" + c.reason() + "): going to the xp spot "
				+ spot.describe() + ", " + XpPlanner.levelText(level, levelProgress, target));
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ ores

	/** Pickaxes in inventory slots 0-35: tier, Silk Touch, usable by the durability rule. */
	private static List<XpPlanner.Pick> pickaxes(BotContext ctx) {
		List<XpPlanner.Pick> out = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			int tier = s.isEmpty() ? 0 : ItemRanks.pickaxeTier(Ids.of(s));
			if (tier > 0) {
				out.add(new XpPlanner.Pick(tier, hasSilkTouch(s), ToolGuard.usable(s, ctx.cfg().toolLimits())));
			}
		}
		return out;
	}

	static boolean hasSilkTouch(ItemStack s) {
		ItemEnchantments e = s.get(DataComponents.ENCHANTMENTS);
		if (e == null) {
			return false;
		}
		for (var holder : e.keySet()) {
			if (holder.is(Enchantments.SILK_TOUCH)) {
				return true;
			}
		}
		return false;
	}

	private static TaskStatus refuse(XpPlanner.PickCheck pc) {
		XpEvents.event(XpEvents.Type.XP_REFUSED, "reason=" + (pc.noTool() ? "no_pickaxe" : "silk_touch_only"));
		// no non-Silk-Touch pickaxe: craft.autoReplace may craft one (a crafted pickaxe never has Silk Touch)
		return pc.noTool() ? TaskStatus.failedNoTool(pc.refusal(), "pickaxe", ItemRanks.TIER_WOOD) : TaskStatus.failed(pc.refusal());
	}

	private TaskStatus startOres(BotContext ctx) {
		XpPlanner.PickCheck pc = XpPlanner.checkPicks(pickaxes(ctx));
		if (!pc.ok()) {
			return refuse(pc);
		}
		XpPlanner.OrePlan p = XpPlanner.planOres(ctx.dimension(), pc.tier());
		if (p == null) {
			XpEvents.event(XpEvents.Type.XP_REFUSED, "reason=no_xp_ores_in_dimension dim=" + ctx.dimension());
			return TaskStatus.failed("no XP ores generate in " + ctx.dimension() + " - use a mob farm there (setxpspot, then xp <levels> mobfarm)");
		}
		picks = pc;
		plan = p;
		phase = Phase.ORES;
		XpEvents.event(XpEvents.Type.XP_ORES, "anchor=" + p.anchor().key() + " y=" + p.anchorY() + " ores=" + String.join(",", p.keys())
				+ " tier=" + pc.tier() + " manualTool=" + pc.manualTool());
		inner = new MineTask(new BotCommand(BotCommand.Type.MINE, "xp_ores", CommandParser.MAX_COUNT, ""),
				new MiningTarget("XP ores", p.blockIds(), p.dropIds(), p.requiredTier()), false);
		inner.excludeSilkTouch(); // the cave miner's own pickaxe choice must skip Silk Touch too
		applyToolMode(ctx);
		TaskStatus st = inner.start(ctx);
		if (st.state() != TaskStatus.State.RUNNING) {
			return st; // stop() cleans up the sub-task
		}
		ctx.chat().reply(ctx.bot().tasks().owner(), "XP from ores: " + String.join(", ", p.keys()) + " (" + XpPlanner.levelText(level,
				levelProgress, target) + "), searching around Y " + p.anchorY()
				+ (pc.manualTool() ? "; I hold my pickaxe without Silk Touch myself" : ""));
		return TaskStatus.RUNNING;
	}

	/** Baritone's tool switching is off while a Silk Touch pickaxe could be chosen; FarmBot holds the pickaxe. */
	private void applyToolMode(BotContext ctx) {
		BaritoneBridge.setAutoTool(picks == null || !picks.manualTool());
	}

	/** Best usable pickaxe without Silk Touch (inventory index 0-35), -1 if none. */
	private static int bestPlainPickaxe(BotContext ctx) {
		int best = -1;
		int bestScore = -1;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			int tier = s.isEmpty() ? 0 : ItemRanks.pickaxeTier(Ids.of(s));
			if (tier <= 0 || hasSilkTouch(s) || !ToolGuard.usable(s, ctx.cfg().toolLimits())) {
				continue;
			}
			int score = tier * 100_000 + Math.min(99_999, ToolGuard.remaining(s));
			if (score > bestScore) {
				bestScore = score;
				best = i;
			}
		}
		return best;
	}

	/**
	 * Manual tool mode: keep the best non-Silk-Touch pickaxe selected in hotbar slot 1-7 (Baritone's
	 * inventory moves only ever replace slot 0 (best tool) and slot 8 (throwaway blocks)), and stop any
	 * block break done with a Silk Touch item.
	 */
	private void holdPickaxe(BotContext ctx) {
		LocalPlayer p = ctx.player();
		var gm = ctx.mc().gameMode;
		ItemStack held = p.getMainHandItem();
		if (gm.isDestroying() && hasSilkTouch(held)) {
			gm.stopDestroyBlock();
			if (!silkStopReported) {
				silkStopReported = true;
				Log.info("xp: stopped breaking with Silk Touch " + Ids.of(held));
			}
		}
		int best = bestPlainPickaxe(ctx);
		if (best < 0) {
			return; // the next re-check fails the task
		}
		if (best >= 1 && best <= 7) {
			if (p.getInventory().getSelectedSlot() != best) {
				p.getInventory().setSelectedSlot(best);
			}
			return;
		}
		if (ctx.tick() - lastToolClick < TOOL_CLICK_TICKS || !InventoryUtil.canClick(p) || p.isUsingItem()) {
			return;
		}
		int to = toolHotbarSlot(ctx);
		lastToolClick = ctx.tick();
		gm.handleContainerInput(p.inventoryMenu.containerId, InventoryUtil.menuSlot(best), to, ContainerInput.SWAP, p);
		p.getInventory().setSelectedSlot(to);
	}

	/** Hotbar slot 1-7 for the pickaxe: an empty one, else one without a tool/weapon/food, else 1. */
	private static int toolHotbarSlot(BotContext ctx) {
		int fallback = -1;
		for (int h = 1; h <= 7; h++) {
			ItemStack s = InventoryUtil.get(ctx.player(), h);
			if (s.isEmpty()) {
				return h;
			}
			String id = Ids.of(s);
			if (fallback < 0 && !ItemRanks.isBreakingTool(id) && ItemRanks.weaponScore(id) <= 0 && !s.has(DataComponents.FOOD)) {
				fallback = h;
			}
		}
		return fallback < 0 ? 1 : fallback;
	}

	/** Periodic pickaxe re-check: refusal, or a new plan when the usable tier changed. */
	private TaskStatus recheckTools(BotContext ctx) {
		XpPlanner.PickCheck pc = XpPlanner.checkPicks(pickaxes(ctx));
		if (!pc.ok()) {
			return refuse(pc);
		}
		boolean manualChanged = pc.manualTool() != picks.manualTool();
		if (pc.tier() != picks.tier()) {
			return replan(ctx, "usable pickaxe tier changed " + picks.tier() + " -> " + pc.tier());
		}
		picks = pc;
		if (manualChanged) {
			applyToolMode(ctx);
		}
		return null;
	}

	/** Restarts the ore sub-task with a fresh plan (tool change). Null = running again. */
	private TaskStatus replan(BotContext ctx, String why) {
		quickReplans = ctx.tick() - lastReplan < 200 ? quickReplans + 1 : 0;
		lastReplan = ctx.tick();
		if (quickReplans >= MAX_QUICK_REPLANS) {
			return TaskStatus.failed("XP ore plan keeps changing (" + why + ")");
		}
		Log.info("xp: re-planning ores: " + why);
		if (inner != null) {
			inner.stop(ctx);
			inner = null;
		}
		orbs.stop();
		collecting = false;
		BaritoneBridge.cancelAll();
		TaskStatus st = startOres(ctx);
		return st.state() == TaskStatus.State.RUNNING ? null : st;
	}

	private TaskStatus oresTick(BotContext ctx) {
		if (inner == null) {
			return TaskStatus.failed("no XP ore plan");
		}
		if (ctx.tick() % RECHECK_TICKS == 0) {
			TaskStatus st = recheckTools(ctx);
			if (st != null) {
				return st;
			}
			if (inner == null) {
				return TaskStatus.failed("no XP ore plan");
			}
		}
		applyToolMode(ctx);
		if (picks.manualTool()) {
			if (bestPlainPickaxe(ctx) < 0) {
				// only Silk Touch (or retired) pickaxes left: stop at once, never mine with a retired one
				if (ctx.mc().gameMode.isDestroying()) {
					ctx.mc().gameMode.stopDestroyBlock();
				}
				XpEvents.event(XpEvents.Type.XP_REFUSED, "reason=no_plain_pickaxe");
				return TaskStatus.failedNoTool("no usable pickaxe without Silk Touch left", "pickaxe", ItemRanks.TIER_WOOD);
			}
			holdPickaxe(ctx);
		}
		if (collecting) {
			if (orbs.tick(ctx) == OrbCollector.Result.DONE) {
				collecting = false;
				BaritoneBridge.cancelAll();
				XpTaskAccess.resume(inner, ctx);
			}
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() >= nextOrbCheck && !ctx.mc().gameMode.isDestroying()) {
			nextOrbCheck = ctx.tick() + ORB_CHECK_TICKS;
			LocalPlayer p = ctx.player();
			ExperienceOrb orb = orbs.findStuck(ctx, new Vec3(p.getX(), p.getY(), p.getZ()), ORB_RADIUS_ORES, 3.0);
			if (orb != null) {
				XpTaskAccess.suspend(inner, ctx); // keeps the mining progress / cave state
				collecting = true;
				orbs.begin(ctx, orb);
				return TaskStatus.RUNNING;
			}
		}
		TaskStatus st = inner.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return TaskStatus.RUNNING;
		}
		if (st.noTool()) {
			XpPlanner.PickCheck pc = XpPlanner.checkPicks(pickaxes(ctx));
			if (pc.ok() && pc.tier() != picks.tier()) {
				TaskStatus again = replan(ctx, st.message());
				return again == null ? TaskStatus.RUNNING : again;
			}
		}
		return new TaskStatus(TaskStatus.State.FAILED, "ore mining stopped: " + st.message(), st.noTool(), st.neededTool(), st.neededTier());
	}

	// ------------------------------------------------------------------ mob farm

	private Vec3 spotCenter() {
		return new Vec3(spot.x() + 0.5, spot.y(), spot.z() + 0.5);
	}

	private double spotDistance(BotContext ctx) {
		double dx = ctx.player().getX() - (spot.x() + 0.5);
		double dz = ctx.player().getZ() - (spot.z() + 0.5);
		return Math.sqrt(dx * dx + dz * dz);
	}

	private double spotDy(BotContext ctx) {
		return Math.abs(ctx.player().getY() - spot.y());
	}

	/** Radius (horizontal, and 4 vertically) around the xp spot that is protected in every phase. */
	static final double PROTECT_RADIUS = 6.0;

	/**
	 * True while the bot is within {@link #PROTECT_RADIUS} of the spot of this mob-farm task, in any phase
	 * (also after knockback, while walking there or fetching): Defend then ignores mobs it cannot hit and
	 * Baritone may not break blocks, also during survival actions (the farm must never be dug through).
	 */
	@Override
	public boolean protectsSpot(BotContext ctx) {
		return mode == XpPlanner.Mode.MOBFARM && spot != null && spot.dimension().equals(ctx.dimension())
				&& spotDistance(ctx) <= PROTECT_RADIUS && spotDy(ctx) <= 4;
	}

	/** Near the spot, mobs that cannot be hit from where the bot stands are not walked to. */
	@Override
	public boolean defendShouldIgnore(BotContext ctx, net.minecraft.world.entity.LivingEntity e) {
		return protectsSpot(ctx) && (!XpCombat.attackable(e, ctx.player()) || !XpCombat.hittable(ctx.player(), e));
	}

	/**
	 * True while the bot stands on (or fetches an orb next to) the spot of a running mob-farm task whose
	 * target is not reached yet: then {@link XpGuard} keeps DefendModule from walking off.
	 */
	boolean holdsSpot(BotContext ctx) {
		if (mode != XpPlanner.Mode.MOBFARM || spot == null || (phase != Phase.AT_SPOT && phase != Phase.FETCH)
				|| !spot.dimension().equals(ctx.dimension()) || XpPlanner.reached(levelOf(ctx), target)) {
			return false;
		}
		return spotDistance(ctx) <= (phase == Phase.FETCH ? FETCH_LIMIT : SPOT_LEAVE) && spotDy(ctx) < 2.0;
	}

	private void setPhase(BotContext ctx, Phase p) {
		phase = p;
		phaseSince = ctx.tick();
		lastPath = -1000;
	}

	private TaskStatus mobTick(BotContext ctx) {
		if (!spot.dimension().equals(ctx.dimension())) {
			return TaskStatus.failed("the xp spot is in " + spot.dimension());
		}
		double d = spotDistance(ctx);
		double dy = spotDy(ctx);
		nearSpot = d <= GENTLE_RADIUS && dy <= 4;
		if (ctx.tick() % RECHECK_TICKS == 0 && XpCombat.bestWeapon(ctx, true) < 0) {
			XpEvents.event(XpEvents.Type.XP_LEFT_SPOT, "reason=no_weapon");
			return TaskStatus.failedNoTool("no usable weapon left (sword/axe above its durability limit) - leaving the mob farm",
					"sword", ItemRanks.TIER_WOOD);
		}
		switch (phase) {
			case GOING -> {
				if (d <= SPOT_REACHED && dy < 1.0) {
					BaritoneBridge.cancelAll();
					setPhase(ctx, Phase.AT_SPOT);
					if (!announcedSpot) {
						announcedSpot = true;
						XpEvents.event(XpEvents.Type.XP_AT_SPOT, "at=" + spot.x() + "," + spot.y() + "," + spot.z() + " dim=" + spot.dimension());
						ctx.chat().reply(ctx.bot().tasks().owner(), "At the xp spot, waiting for mobs ("
								+ XpPlanner.levelText(level, levelProgress, target) + ").");
					}
					return TaskStatus.RUNNING;
				}
				if (ctx.tick() - lastPath >= REPATH_TICKS && !BaritoneBridge.isPathing()) {
					lastPath = ctx.tick();
					BaritoneBridge.goTo(new BlockPos(spot.x(), spot.y(), spot.z()));
				}
				if (ctx.tick() - phaseSince > ctx.cfg().taskStallSeconds * 20L) {
					XpEvents.event(XpEvents.Type.XP_LEFT_SPOT, "reason=unreachable");
					return TaskStatus.failed("could not reach the xp spot " + spot.describe() + " within " + ctx.cfg().taskStallSeconds + " s");
				}
			}
			case AT_SPOT -> {
				if (d > SPOT_LEAVE || dy >= 1.5) {
					setPhase(ctx, Phase.GOING); // pushed off (knockback, water): walk back
					return TaskStatus.RUNNING;
				}
				if (BaritoneBridge.isPathing()) {
					BaritoneBridge.cancelAll();
				}
				boolean fighting = combat.tick(ctx);
				if (!fighting && ctx.tick() >= nextOrbCheck) {
					nextOrbCheck = ctx.tick() + ORB_CHECK_TICKS;
					ExperienceOrb orb = orbs.findStuck(ctx, spotCenter(), ORB_RADIUS_SPOT, 2.0);
					if (orb != null) {
						setPhase(ctx, Phase.FETCH);
						orbs.begin(ctx, orb);
					}
				}
			}
			case FETCH -> {
				if (d > FETCH_LIMIT || orbs.tick(ctx) == OrbCollector.Result.DONE) {
					orbs.stop();
					BaritoneBridge.cancelAll();
					setPhase(ctx, Phase.GOING); // back onto the spot
				}
			}
			default -> {
				return TaskStatus.failed("bad xp phase " + phase);
			}
		}
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ WorkTask

	@Override
	public TaskStatus tick(BotContext ctx) {
		readLevel(ctx);
		if (XpPlanner.reached(level, target)) {
			XpEvents.event(XpEvents.Type.XP_REACHED, "level=" + level + " target=" + target + " mode=" + mode.id());
			return TaskStatus.done("reached level " + level);
		}
		return mode == XpPlanner.Mode.ORES ? oresTick(ctx) : mobTick(ctx);
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		if (mode == XpPlanner.Mode.ORES) {
			if (collecting) {
				collecting = false; // the sub-task is already suspended; it resumes with this task
				orbs.stop();
			} else if (inner != null) {
				XpTaskAccess.suspend(inner, ctx);
			}
			BaritoneBridge.setAutoTool(true); // survival modules get Baritone's normal tool switching
		} else {
			if (phase == Phase.FETCH) {
				orbs.stop();
				phase = Phase.AT_SPOT;
			}
			combat.reset();
		}
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		if (mode == XpPlanner.Mode.ORES) {
			applyToolMode(ctx);
			if (inner != null) {
				XpTaskAccess.resume(inner, ctx);
			}
		} else if (spot != null) {
			boolean onSpot = spot.dimension().equals(ctx.dimension()) && spotDistance(ctx) <= SPOT_LEAVE && spotDy(ctx) < 1.5;
			setPhase(ctx, onSpot && phase != Phase.GOING ? Phase.AT_SPOT : Phase.GOING);
		}
	}

	@Override
	public void stop(BotContext ctx) {
		if (inner != null) {
			inner.stop(ctx);
		}
		orbs.reset();
		collecting = false;
		BaritoneBridge.cancelAll();
		BaritoneBridge.setAutoTool(true);
	}

	@Override
	public String progress() {
		String lv = XpPlanner.levelText(level, levelProgress, target);
		if (mode == null) {
			return lv;
		}
		if (mode == XpPlanner.Mode.ORES) {
			String ip = inner == null ? "" : inner.progress().replaceFirst("^(\\d+)/\\d+ \\S+", "$1 drops");
			return lv + ", mode ores" + (plan == null ? "" : " (" + String.join("/", plan.keys()) + ", Y " + plan.anchorY() + ")")
					+ (picks != null && picks.manualTool() ? ", holding non-silk pickaxe" : "")
					+ (collecting ? ", collecting XP orbs" : "") + (ip.isEmpty() ? "" : ": " + ip);
		}
		if (phase == null || spot == null) {
			return lv + ", mode " + mode.id();
		}
		String where = switch (phase) {
			case GOING -> "walking to the xp spot";
			case AT_SPOT -> "at the xp spot";
			case FETCH -> "fetching an XP orb";
			default -> "";
		};
		return lv + ", mode mobfarm: " + where + " " + spot.describe();
	}
}
