package dev.farmbot.mobfarm;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.task.DepositProcess;
import dev.farmbot.task.SpotHolder;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.EntityFetcher;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.xp.XpCombat;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code mobfarm [minutes | <item> <count>]}: stands on the mob spot, hits attackable mobs in reach (shared
 * {@link XpCombat} with {@link MobFarmCombat}'s rules), picks up item drops lying within 4 blocks of the spot,
 * deposits into the mob chest (or the home chests) when only {@code mobfarm.depositAtFreeSlots} slots are
 * free, and stops at the time limit / item target or on {@code stop}.
 *
 * <p>Farm protection: while this task is current, Baritone may neither break nor place blocks anywhere
 * ({@link #protectsSpot} - also during survival actions), and {@link MobFarmProtection} cancels every block
 * break, block placement, block use or bucket use inside the {@link FarmZone} around the spot and the chest.
 * Anything that cannot be reached without digging is skipped (drops) or ends the run with a report (spot,
 * chest).
 */
public final class MobFarmTask extends WorkTask implements SpotHolder {
	enum Phase { GOING, AT_SPOT, PICKUP, DEPOSIT }

	/** Horizontal distance to the spot centre at which the bot counts as standing on it. */
	static final double SPOT_REACHED = 0.75;
	/** Never further from the spot than this while standing (then it walks back). */
	static final double SPOT_LEAVE = 2.0;
	/** Drops are picked up only within this distance of the spot. */
	static final double DROP_RADIUS = 4.0;
	/** While picking up the bot never gets further than this from the spot. */
	static final double FETCH_LIMIT = 4.5;
	private static final int DROP_STUCK_TICKS = 20;
	private static final int DROP_FETCH_TIMEOUT = 100;
	private static final int DROP_IGNORE_TICKS = 600;
	private static final int DROP_CHECK_TICKS = 10;
	private static final int DEPOSIT_CHECK_TICKS = 20;
	private static final int RECHECK_TICKS = 20;
	private static final int REPATH_TICKS = 40;
	/** Walking to the spot without getting 1 block closer for this long = unreachable without digging. */
	static final int NO_PROGRESS_TICKS = 1200;
	/** A hit mob that dies within this many ticks of the bot's last hit counts as a kill. */
	static final int KILL_WINDOW = 200;
	private static final int MAX_TRACKED_HITS = 64;

	private final MobFarmCommandParser.Parsed request;
	private Home spot;
	private Home chest;
	private FarmZone zone;
	private Phase phase;
	private long startNanos;
	private boolean started;
	private long phaseSince;
	private long lastPath = -1000;
	private double bestDist = Double.MAX_VALUE;
	private long bestDistTick;
	private boolean announcedSpot;
	private boolean noDestinationWarned;
	private boolean depositOnlyWhenFull;
	private long nextDropCheck;
	private long nextDepositCheck;

	private int kills;
	private int deposits;
	private int depositedItems;
	private final Map<String, Integer> collected = new LinkedHashMap<>();
	private Map<String, Integer> lastCounts = new LinkedHashMap<>();
	private final Map<Integer, Hit> hits = new LinkedHashMap<>();
	private DepositProcess deposit;
	private String depositLabel = "";
	private String endReason = "cancelled";
	private boolean ended;
	/** Who started the run (TaskManager forgets it before {@link #stop} runs). */
	private dev.farmbot.chat.ReplyTarget owner = dev.farmbot.chat.ReplyTarget.LOCAL;

	private MobFarmCombat rules;
	private XpCombat combat;
	private final EntityFetcher<ItemEntity> drops = new EntityFetcher<>(ItemEntity.class, DROP_STUCK_TICKS, DROP_FETCH_TIMEOUT,
			DROP_IGNORE_TICKS, i -> !i.getItem().isEmpty(), i -> Log.info("mobfarm: picking up " + i.getItem().getCount() + " "
					+ Ids.shortId(Ids.of(i.getItem())) + " at " + i.blockPosition().toShortString()));

	private record Hit(LivingEntity entity, long lastHit) {
	}

	public MobFarmTask(MobFarmCommandParser.Parsed request) {
		super(new BotCommand(BotCommand.Type.MOBFARM, request.describe(), Math.max(request.count(), request.minutes())));
		this.request = request;
	}

	@Override
	public String name() {
		return request.describe();
	}

	/** The zone {@link MobFarmProtection} guards while this task is current (null before start). */
	FarmZone zone() {
		return zone;
	}

	// ------------------------------------------------------------------ SpotHolder

	/** Baritone may neither break nor place blocks while this task runs (survival actions included). */
	@Override
	public boolean protectsSpot(BotContext ctx) {
		return true;
	}

	/**
	 * In the zone, DefendModule leaves alone what it cannot hit from where it stands or what the farm rules do
	 * not allow (it would walk toward it), and - while the bot holds the spot - everything: the task fights from
	 * the spot itself (farm rules, Looting, enderman-safe aiming).
	 */
	@Override
	public boolean defendIgnores(BotContext ctx, LivingEntity e) {
		if (zone == null || rules == null) {
			return false;
		}
		BlockPos me = ctx.player().blockPosition();
		if (!zone.contains(ctx.dimension(), me.getX(), me.getY(), me.getZ())) {
			return false;
		}
		return holdsSpot(ctx) || !rules.attackable(e, ctx.player()) || !XpCombat.hittable(ctx.player(), e);
	}

	/** Standing on the spot (or picking up a drop next to it). */
	boolean holdsSpot(BotContext ctx) {
		if (spot == null || (phase != Phase.AT_SPOT && phase != Phase.PICKUP) || !spot.dimension().equals(ctx.dimension())) {
			return false;
		}
		return spotDistance(ctx) <= (phase == Phase.PICKUP ? FETCH_LIMIT : SPOT_LEAVE) && spotDy(ctx) < 2.0;
	}

	// ------------------------------------------------------------------ helpers

	private double spotDistance(BotContext ctx) {
		double dx = ctx.player().getX() - (spot.x() + 0.5);
		double dz = ctx.player().getZ() - (spot.z() + 0.5);
		return Math.sqrt(dx * dx + dz * dz);
	}

	private double spotDy(BotContext ctx) {
		return Math.abs(ctx.player().getY() - spot.y());
	}

	private Vec3 spotCenter() {
		return new Vec3(spot.x() + 0.5, spot.y(), spot.z() + 0.5);
	}

	private void setPhase(BotContext ctx, Phase p) {
		phase = p;
		phaseSince = ctx.tick();
		lastPath = -1000;
		if (p == Phase.GOING) {
			bestDist = Double.MAX_VALUE;
			bestDistTick = ctx.tick();
		}
	}

	/** Real time since the start in ticks (wall clock: also counts while suspended or when the client lags). */
	private long elapsedTicks() {
		return started ? (System.nanoTime() - startNanos) / 50_000_000L : 0;
	}

	/** Item counts of inventory slots 0-35, armor 36-39 and the offhand 40 (equipping armor is not a pickup). */
	private static Map<String, Integer> snapshot(LocalPlayer p) {
		Map<String, Integer> out = new LinkedHashMap<>();
		Inventory inv = p.getInventory();
		for (int i = 0; i <= InventoryUtil.OFFHAND_INDEX; i++) {
			ItemStack s = inv.getItem(i);
			if (s != null && !s.isEmpty()) {
				out.merge(Ids.of(s), s.getCount(), Integer::sum);
			}
		}
		return out;
	}

	/**
	 * Counts picked-up items: per-item increases of the inventory. Skipped while a container is open (the
	 * deposit; a rejected click may give items back) - the baseline is then compared after it closes.
	 */
	private void tally(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (p.containerMenu != p.inventoryMenu || !p.inventoryMenu.getCarried().isEmpty()) {
			return;
		}
		Map<String, Integer> now = snapshot(p);
		for (Map.Entry<String, Integer> e : MobFarmRules.increases(lastCounts, now).entrySet()) {
			int total = collected.merge(e.getKey(), e.getValue(), Integer::sum);
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_PICKUP, "item=" + e.getKey() + " count=" + e.getValue() + " total=" + total);
		}
		lastCounts = now;
	}

	private void onHit(LivingEntity t, long tick) {
		hits.remove(t.getId());
		hits.put(t.getId(), new Hit(t, tick));
		if (hits.size() > MAX_TRACKED_HITS) {
			Iterator<Integer> it = hits.keySet().iterator();
			it.next();
			it.remove();
		}
	}

	/** A mob the bot hit that dies (health 0) within {@link #KILL_WINDOW} ticks of the last hit is a kill. */
	private void trackKills(BotContext ctx) {
		Iterator<Hit> it = hits.values().iterator();
		while (it.hasNext()) {
			Hit h = it.next();
			LivingEntity e = h.entity();
			if (e.isDeadOrDying()) {
				it.remove();
				kills++;
				MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_KILL, "type=" + XpCombat.typeId(e) + " id=" + e.getId() + " kills=" + kills);
			} else if (e.isRemoved() || ctx.tick() - h.lastHit() > KILL_WINDOW) {
				it.remove();
			}
		}
	}

	/** The mob chest (same dimension) or the home chests, or null if there is nowhere to deposit. */
	private DepositProcess.Target depositTarget(BotContext ctx) {
		if (chest != null && chest.dimension().equals(ctx.dimension())) {
			return new DepositProcess.Target(new BlockPos(chest.x(), chest.y(), chest.z()), chest.dimension(), "the mob chest");
		}
		return null;
	}

	private boolean canDeposit(BotContext ctx) {
		return depositTarget(ctx) != null || ctx.cfg().home != null && ctx.inHomeDimension();
	}

	private void beginDeposit(BotContext ctx) {
		DepositProcess.Target t = depositTarget(ctx);
		deposit = t != null ? new DepositProcess(s -> false, t) : new DepositProcess();
		depositLabel = t != null ? "chest" : "home";
		BaritoneBridge.cancelAll();
		setPhase(ctx, Phase.DEPOSIT);
		Log.info("mobfarm: " + InventoryUtil.freeSlots(ctx.player()) + " free slots - depositing at " + (t != null ? t.label() : "home"));
	}

	private TaskStatus end(BotContext ctx, TaskStatus st, String reason) {
		endReason = reason;
		return st;
	}

	// ------------------------------------------------------------------ start

	@Override
	public TaskStatus start(BotContext ctx) {
		MobFarmConfig cfg = ctx.cfg().mobfarm;
		spot = cfg.spot;
		if (spot == null) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_REFUSED, "reason=no_spot");
			return end(ctx, TaskStatus.failed("no mob spot set - stand on the AFK spot and use setmobspot"), "no_spot");
		}
		if (!spot.dimension().equals(ctx.dimension())) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_REFUSED, "reason=other_dimension dim=" + spot.dimension());
			return end(ctx, TaskStatus.failed("the mob spot is in " + spot.dimension() + ", I am in " + ctx.dimension()), "other_dimension");
		}
		if (MobFarmCombat.weaponSlot(ctx, true) < 0) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_REFUSED, "reason=no_weapon");
			return end(ctx, TaskStatus.failedNoTool("the mob farm needs a usable sword or axe (none above its durability limit)",
					"sword", ItemRanks.TIER_WOOD), "no_weapon");
		}
		chest = cfg.chest != null && cfg.chest.dimension().equals(spot.dimension()) ? cfg.chest : null;
		zone = FarmZone.of(spot.dimension(), spot.x(), spot.y(), spot.z(), chest == null ? null : new int[] {chest.x(), chest.y(), chest.z()},
				cfg.protectRadius, cfg.protectHeight);
		MobFarmProtection.register(ctx, this, zone); // shared farm protection (owner mobfarm)
		rules = new MobFarmCombat(cfg.attackEndermen, cfg.goldFarm, t -> onHit(t, ctx.bot().tickCount()));
		combat = new XpCombat(rules);
		startNanos = System.nanoTime();
		started = true;
		lastCounts = snapshot(ctx.player());
		setPhase(ctx, Phase.GOING);
		String dest = chest != null ? "chest " + chest.x() + "," + chest.y() + "," + chest.z()
				: ctx.cfg().home != null && ctx.inHomeDimension() ? "home" : "none";
		MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_STARTED, "spot=" + spot.x() + "," + spot.y() + "," + spot.z() + " dim=" + spot.dimension()
				+ " minutes=" + request.minutes() + " item=" + (request.item() == null ? "none" : request.item()) + " count=" + request.count()
				+ " deposit=" + dest + " goldFarm=" + cfg.goldFarm + " attackEndermen=" + cfg.attackEndermen
				+ " zone=" + zone.radius() + "/" + zone.height());
		owner = ctx.bot().tasks().owner();
		String goal = request.item() != null ? request.count() + " " + Ids.shortId(request.item())
				: request.minutes() > 0 ? request.minutes() + " min" : "until stopped";
		ctx.chat().reply(owner, "Mob farm (" + goal + "): going to the mob spot " + spot.describe() + "; deposits: "
				+ (dest.equals("none") ? "nowhere (no mob chest / home set)" : dest.equals("home") ? "home chests" : "the mob chest")
				+ ". I never break or place blocks within " + zone.radius() + " blocks of the farm.");
		if (cfg.goldFarm) {
			ctx.chat().reply(owner, "Warning: goldFarm is on - I hit every zombified piglin in reach, which angers its whole group.");
		}
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ tick

	/**
	 * mobfarm.pumpkinHelmet: with an enderman within 64 blocks, a carved pumpkin from the inventory goes onto the
	 * head (the helmet goes where the pumpkin was; ArmorModule leaves a pumpkin alone).
	 */
	private static void wearPumpkin(BotContext ctx) {
		var p = ctx.player();
		if (Ids.of(p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD)).equals("minecraft:carved_pumpkin")
				|| !dev.farmbot.util.InventoryUtil.canClick(p) || p.isUsingItem()
				|| p.level().getEntitiesOfClass(net.minecraft.world.entity.monster.Enderman.class, p.getBoundingBox().inflate(64)).isEmpty()) {
			return;
		}
		int slot = dev.farmbot.util.InventoryUtil.find(p, s -> Ids.of(s).equals("minecraft:carved_pumpkin"));
		if (slot < 0) {
			return;
		}
		int from = dev.farmbot.util.InventoryUtil.menuSlot(slot);
		int head = net.minecraft.world.inventory.InventoryMenu.ARMOR_SLOT_START;
		int id = p.inventoryMenu.containerId;
		var gm = ctx.mc().gameMode;
		gm.handleContainerInput(id, from, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, p);
		gm.handleContainerInput(id, head, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, p);
		gm.handleContainerInput(id, from, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, p);
		dev.farmbot.core.Log.info("mobfarm: wearing a carved pumpkin (endermen near)");
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		if (!spot.dimension().equals(ctx.dimension())) {
			return end(ctx, TaskStatus.failed("the mob spot is in " + spot.dimension()), "other_dimension");
		}
		tally(ctx);
		trackKills(ctx);
		if (ctx.cfg().mobfarm.pumpkinHelmet && ctx.tick() % 20 == 0) {
			wearPumpkin(ctx);
		}
		String stop = MobFarmRules.stopReason(elapsedTicks(), request.minutes(), request.item(), request.count(),
				request.item() == null ? 0 : collected.getOrDefault(request.item(), 0));
		if (stop != null) {
			return end(ctx, TaskStatus.done(stop), request.item() != null && stop.startsWith("collected") ? "item_target" : "time");
		}
		if (ctx.tick() % RECHECK_TICKS == 0 && MobFarmCombat.weaponSlot(ctx, true) < 0) {
			return end(ctx, TaskStatus.failedNoTool("no usable weapon left (sword/axe above its durability limit) - leaving the mob farm",
					"sword", ItemRanks.TIER_WOOD), "no_weapon");
		}
		double d = spotDistance(ctx);
		double dy = spotDy(ctx);
		switch (phase) {
			case GOING -> {
				return going(ctx, d, dy);
			}
			case AT_SPOT -> {
				return atSpot(ctx, d, dy);
			}
			case PICKUP -> {
				return pickup(ctx, d);
			}
			case DEPOSIT -> {
				return depositTick(ctx);
			}
			default -> {
				return end(ctx, TaskStatus.failed("bad mob farm phase " + phase), "error");
			}
		}
	}

	private TaskStatus going(BotContext ctx, double d, double dy) {
		if (d <= SPOT_REACHED && dy < 1.0) {
			BaritoneBridge.cancelAll();
			setPhase(ctx, Phase.AT_SPOT);
			if (!announcedSpot) {
				announcedSpot = true;
				MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_AT_SPOT, "at=" + spot.x() + "," + spot.y() + "," + spot.z() + " dim=" + spot.dimension());
				ctx.chat().reply(ctx.bot().tasks().owner(), "At the mob spot, waiting for mobs.");
			}
			return TaskStatus.RUNNING;
		}
		double dist3 = Math.sqrt(d * d + dy * dy);
		if (dist3 < bestDist - 1.0) {
			bestDist = dist3;
			bestDistTick = ctx.tick();
		} else if (ctx.tick() - bestDistTick > NO_PROGRESS_TICKS) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_REFUSED, "reason=spot_unreachable distance=" + Math.round(dist3));
			return end(ctx, TaskStatus.failed("cannot reach the mob spot " + spot.describe() + " without breaking or placing blocks (no progress for "
					+ NO_PROGRESS_TICKS / 20 + " s, " + Math.round(dist3) + " blocks away)"), "spot_unreachable");
		}
		if (ctx.tick() - lastPath >= REPATH_TICKS && !BaritoneBridge.isPathing()) {
			lastPath = ctx.tick();
			BaritoneBridge.goTo(new BlockPos(spot.x(), spot.y(), spot.z()));
		}
		if (ctx.tick() - phaseSince > ctx.cfg().taskStallSeconds * 20L) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_REFUSED, "reason=spot_unreachable");
			return end(ctx, TaskStatus.failed("could not reach the mob spot " + spot.describe() + " within " + ctx.cfg().taskStallSeconds + " s"),
					"spot_unreachable");
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus atSpot(BotContext ctx, double d, double dy) {
		if (d > SPOT_LEAVE || dy >= 1.5) {
			setPhase(ctx, Phase.GOING); // pushed off (knockback, water): walk back (never digging)
			return TaskStatus.RUNNING;
		}
		if (BaritoneBridge.isPathing()) {
			BaritoneBridge.cancelAll();
		}
		if (combat.tick(ctx)) {
			return TaskStatus.RUNNING;
		}
		// idle: look at the ground, never into an enderman's eyes
		float[] look = rules.idleLook(ctx);
		LocalPlayer p = ctx.player();
		p.setYRot(look[0]);
		p.setXRot(look[1]);
		p.setYHeadRot(look[0]);
		if (ctx.tick() >= nextDepositCheck) {
			nextDepositCheck = ctx.tick() + DEPOSIT_CHECK_TICKS;
			int free = InventoryUtil.freeSlots(p);
			int threshold = ctx.cfg().mobfarm.depositAtFreeSlots;
			if (MobFarmRules.shouldDeposit(free, threshold, DepositProcess.hasDepositable(ctx), depositOnlyWhenFull)) {
				if (canDeposit(ctx)) {
					beginDeposit(ctx);
					return TaskStatus.RUNNING;
				}
				if (free <= 0) {
					return end(ctx, TaskStatus.failed("inventory full and nowhere to deposit (setmobchest or sethome)"), "inventory_full");
				}
				if (!noDestinationWarned) {
					noDestinationWarned = true;
					ctx.chat().reply(ctx.bot().tasks().owner(), "Only " + free + " free slots and no mob chest or home to deposit into"
							+ " (setmobchest / sethome); I stop when the inventory is full.");
				}
			} else if (free <= 0 && !DepositProcess.hasDepositable(ctx)) {
				return end(ctx, TaskStatus.failed("inventory full of items I keep (gear, food, keepItems)"), "inventory_full");
			}
		}
		if (ctx.tick() >= nextDropCheck && InventoryUtil.freeSlots(p) > 0) {
			nextDropCheck = ctx.tick() + DROP_CHECK_TICKS;
			ItemEntity drop = drops.findStuck(ctx, spotCenter(), DROP_RADIUS, 2.0);
			if (drop != null) {
				setPhase(ctx, Phase.PICKUP);
				drops.begin(ctx, drop);
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus pickup(BotContext ctx, double d) {
		ItemEntity cur = drops.current();
		if (cur != null && cur.position().distanceTo(spotCenter()) > FETCH_LIMIT) {
			drops.skipCurrent(ctx); // drifted away from the spot (water, pushed): leave it
		}
		if (d > FETCH_LIMIT || !drops.active()) {
			drops.stop();
			BaritoneBridge.cancelAll();
			setPhase(ctx, Phase.GOING); // back onto the spot
			return TaskStatus.RUNNING;
		}
		if (combat.tick(ctx)) {
			if (BaritoneBridge.isPathing()) {
				BaritoneBridge.cancelAll(); // fight first; the fetch re-paths afterwards (its timeout keeps running)
			}
			return TaskStatus.RUNNING;
		}
		if (drops.tick(ctx) == EntityFetcher.Result.DONE) {
			drops.stop();
			BaritoneBridge.cancelAll();
			setPhase(ctx, Phase.GOING);
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus depositTick(BotContext ctx) {
		if (deposit == null) {
			setPhase(ctx, Phase.GOING);
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() - phaseSince > ctx.cfg().taskStallSeconds * 20L) {
			deposit.abort(ctx);
			deposit = null;
			return end(ctx, TaskStatus.failed("deposit took longer than " + ctx.cfg().taskStallSeconds + " s"), "deposit_failed");
		}
		TaskStatus st = deposit.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return TaskStatus.RUNNING;
		}
		DepositProcess p = deposit;
		deposit = null;
		p.abort(ctx);
		if (st.state() == TaskStatus.State.FAILED) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_REFUSED, "reason=deposit_failed to=" + depositLabel);
			return end(ctx, TaskStatus.failed("deposit failed: " + st.message()), "deposit_failed");
		}
		deposits++;
		depositedItems += p.deposited();
		ctx.bot().stats().deposits++;
		Log.event(Events.Type.DEPOSITED, "items=" + p.deposited() + " containers=" + p.chestsUsed() + " mobfarm=true");
		MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_DEPOSIT, "items=" + p.deposited() + " containers=" + p.chestsUsed() + " to=" + depositLabel
				+ " deposits=" + deposits);
		int free = InventoryUtil.freeSlots(ctx.player());
		switch (MobFarmRules.afterDeposit(free, ctx.cfg().mobfarm.depositAtFreeSlots)) {
			case STOP -> {
				return end(ctx, TaskStatus.failed("inventory still full after depositing (" + st.message() + ")"), "inventory_full");
			}
			case ONLY_WHEN_FULL -> {
				if (!depositOnlyWhenFull) {
					depositOnlyWhenFull = true;
					ctx.chat().reply(ctx.bot().tasks().owner(), "After depositing only " + free + " slots are free (" + st.message()
							+ "); I deposit again only when the inventory is full.");
				}
			}
			case CONTINUE -> depositOnlyWhenFull = false;
		}
		setPhase(ctx, Phase.GOING);
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ WorkTask

	@Override
	protected void onSuspend(BotContext ctx) {
		if (phase == Phase.PICKUP) {
			drops.stop();
			phase = Phase.AT_SPOT; // onResume decides whether it is still on the spot
		} else if (phase == Phase.DEPOSIT && deposit != null) {
			deposit.interrupt(ctx); // restarts its walk when the task resumes
		}
		if (combat != null) {
			combat.reset();
		}
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		if (spot == null || phase == Phase.DEPOSIT) {
			return;
		}
		boolean onSpot = spot.dimension().equals(ctx.dimension()) && spotDistance(ctx) <= SPOT_LEAVE && spotDy(ctx) < 1.5;
		setPhase(ctx, onSpot && phase != Phase.GOING ? Phase.AT_SPOT : Phase.GOING);
	}

	@Override
	public void stop(BotContext ctx) {
		MobFarmProtection.clear();
		if (deposit != null) {
			deposit.abort(ctx);
			deposit = null;
		}
		drops.reset();
		BaritoneBridge.cancelAll();
		if (!ended && started) {
			ended = true;
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_DONE, "reason=" + endReason + " minutes=" + (elapsedTicks() / 1200L) + " kills=" + kills
					+ " collected=" + collected.values().stream().mapToInt(Integer::intValue).sum() + " deposits=" + deposits
					+ " top=" + MobFarmRules.top(collected, 5).replace(", ", ",").replace(' ', ':'));
			ctx.chat().reply(owner, "Mob farm summary: " + summary(ctx));
		}
	}

	private String summary(BotContext ctx) {
		String top = MobFarmRules.top(collected, 5);
		return MobFarmRules.minutesText(elapsedTicks(), request.minutes()) + ", kills " + kills + ", items "
				+ (top.isEmpty() ? "none" : top) + ", deposits " + deposits + (depositedItems > 0 ? " (" + depositedItems + " items)" : "");
	}

	@Override
	public String progress() {
		if (phase == null || spot == null) {
			return "mob farm";
		}
		String where = switch (phase) {
			case GOING -> "walking to the mob spot";
			case AT_SPOT -> "at the mob spot";
			case PICKUP -> "picking up drops";
			case DEPOSIT -> "depositing (" + depositLabel + (deposit == null ? "" : ": " + deposit.describe()) + ")";
		};
		long el = elapsedTicks();
		String target = request.item() == null ? ""
				: ", " + Ids.shortId(request.item()) + " " + collected.getOrDefault(request.item(), 0) + "/" + request.count();
		String top = MobFarmRules.top(collected, 5);
		return where + " " + spot.x() + " " + spot.y() + " " + spot.z() + " | " + MobFarmRules.minutesText(el, request.minutes()) + target
				+ " | kills " + kills + " | items " + (top.isEmpty() ? "none" : top) + " | deposits " + deposits;
	}

}
