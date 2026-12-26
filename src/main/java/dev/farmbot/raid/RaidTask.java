package dev.farmbot.raid;

import dev.farmbot.breeze.SafeRetreat;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;
import dev.farmbot.protect.FarmProtection;
import dev.farmbot.protect.FarmZone;
import dev.farmbot.task.DepositProcess;
import dev.farmbot.task.SpotHolder;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.SweepGuard;
import dev.farmbot.util.ToolGuard;
import dev.farmbot.util.UseKey;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * {@code raid [raids|<minutes>m]}: the raid farm loop - stand on the spot, drink an ominous bottle, jump
 * until the raid starts, fight raiders in reach without leaving the spot (at most 2 blocks), pick up the
 * loot, deposit when the inventory is full, repeat. The farm is a protection zone ({@link FarmProtection}):
 * FarmBot never breaks or places a block there.
 */
public final class RaidTask extends WorkTask implements SpotHolder {
	static final String OWNER = "raid";
	/** Max horizontal distance from the spot while fighting. */
	static final double MAX_DRIFT = 2.0;
	private static final double LOOT_RADIUS = 5.0;
	private static final int DRINK_TIMEOUT = 20 * 6;
	private static final int ARMED_TICKS = 20 * 45;
	private static final int TRAVEL_RETRY = 60;
	private static final int MAX_TRAVEL_RETRIES = 4;
	private static final int WALK_BACK_TIMEOUT = 20 * 15;
	private static final int LOOT_TIMEOUT = 20 * 30;
	private static final double SHIELD_RADIUS = 24;
	private static final float MIN_ATTACK_STRENGTH = 0.95f;

	private final RaidCommandParser.Parsed request;
	private BlockPos spot;
	private String spotDim;
	private RaidLogic.Phase phase = RaidLogic.Phase.TRAVEL;
	private long phaseStart;
	private long startTick;
	private String doneReason;
	private boolean doneOk;

	// counters
	private int won;
	private int lost;
	private int emeralds;
	private int totems;
	private final RaidLogic.WaveCounter waves = new RaidLogic.WaveCounter();
	private int raidWaves;

	// travel
	private long travelIssued = -1000;
	private int travelRetries;
	private long protectBlockedAt;

	// drink
	private boolean drinkStarted;
	private long drinkEnded = -1;
	private boolean drinkFailed;

	// jump
	private boolean jumpDown;

	// fight
	private int aimedId = -1;
	private long aimedSince;
	private boolean shieldUp;
	private long driftSince = -1;
	private boolean walkingBack;

	// loot / deposit
	private ItemEntity lootTarget;
	private long lootIssued = -1000;
	private int emeraldsBefore;
	private int totemsBefore;
	private DepositProcess deposit;
	private boolean depositDone;
	private boolean needDeposit;

	RaidTask(BotCommand command, RaidCommandParser.Parsed request) {
		super(command);
		this.request = request;
	}

	@Override
	public String name() {
		return request.describe();
	}

	@Override
	public String progress() {
		return won + " raid(s) won" + (lost > 0 ? ", " + lost + " lost" : "") + ", " + waves.waves() + " wave(s), "
				+ bottlesLeft + " bottle(s) left, +" + emeralds + " emeralds, +" + totems + " totems - " + phase.name().toLowerCase();
	}

	private int bottlesLeft;
	private long lastRaiderTick = Long.MIN_VALUE / 2;
	private boolean heroAtFightStart;
	private boolean lastOutcomeWon;
	private boolean lastOutcomeLost;
	/** Travel: closest distance to the spot so far and when it last improved by a block. */
	private double bestTravelDist = Double.MAX_VALUE;
	private long bestTravelTick;
	static final int NO_PROGRESS_TICKS = 1200;

	private void phase(BotContext ctx, RaidLogic.Phase p) {
		if (p != phase) {
			Log.info("raid: " + phase + " -> " + p);
		}
		phase = p;
		phaseStart = ctx.tick();
		walkingBack = false;
		driftSince = -1;
	}

	// ------------------------------------------------------------------ lifecycle

	@Override
	public TaskStatus start(BotContext ctx) {
		RaidConfig cfg = ctx.cfg().raid;
		if (cfg.spot == null) {
			return TaskStatus.failed("no raid spot set - stand on the farm's trigger spot and use setraidspot");
		}
		if (!cfg.spot.dimension().equals(ctx.dimension())) {
			return TaskStatus.failed("the raid spot is in " + cfg.spot.dimension() + " but I am in " + ctx.dimension());
		}
		spot = new BlockPos(cfg.spot.x(), cfg.spot.y(), cfg.spot.z());
		spotDim = cfg.spot.dimension();
		bottlesLeft = RaidWorld.bottles(ctx.player()).size();
		if (bottlesLeft == 0 && RaidWorld.omen(ctx.player()) == RaidLogic.Omen.NONE) {
			return TaskStatus.failed("I have no ominous bottle (and no Bad Omen)");
		}
		registerZones(ctx);
		startTick = ctx.tick();
		protectBlockedAt = FarmProtection.blockedCount();
		phase(ctx, RaidLogic.Phase.TRAVEL);
		Log.info("raid: farming at " + spot.toShortString() + ", target " + (request.raids() > 0 ? request.raids() + " raids"
				: request.minutes() > 0 ? request.minutes() + " min" : "until the bottles run out") + ", " + bottlesLeft + " bottle(s)");
		return TaskStatus.RUNNING;
	}

	/** Protection zones: the farm around the spot and the raid chest; alive while this task is current. */
	private void registerZones(BotContext ctx) {
		// the zones themselves come from the config (FarmZones, always active); the run only adds its give-up
		dev.farmbot.protect.FarmZones.sync(ctx.cfg());
		var bot = ctx.bot();
		FarmProtection.setGiveUp(OWNER, msg -> {
			// MAX_BLOCKS refusals within a minute: stop the run (walking there: the spot needs digging)
			doneOk = false;
			doneReason = phase == RaidLogic.Phase.TRAVEL ? "can't reach the raid spot without breaking blocks" : msg;
			var mc = net.minecraft.client.Minecraft.getInstance();
			if (mc.player != null && mc.level != null && bot.tasks().current() == this) {
				bot.tasks().cancel(new BotContext(bot, mc, mc.player, mc.level, bot.config(), bot.chat(), bot.tickCount()), doneReason);
			}
		});
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		releaseKeys(ctx);
		BaritoneBridge.cancelAll();
		if (deposit != null) {
			deposit.interrupt(ctx);
		}
		travelIssued = -1000;
		lootIssued = -1000;
	}

	@Override
	protected void onResume(BotContext ctx) {
		travelIssued = -1000;
		if (phase == RaidLogic.Phase.DRINK) {
			drinkStarted = false; // re-check the effect / drink again
		}
	}

	@Override
	public void stop(BotContext ctx) {
		releaseKeys(ctx);
		BaritoneBridge.cancelAll();
		if (deposit != null) {
			deposit.abort(ctx);
		}
		FarmProtection.clearGiveUp(OWNER); // the zones stay (config-scoped)
		LocalPlayer p = ctx.player();
		String why = doneReason != null ? doneReason : p.isDeadOrDying() || p.getHealth() <= 0 ? "died" : "stopped";
		RaidEvents.log(RaidEvents.Type.RAID_DONE, "won=" + won + " lost=" + lost + " waves=" + waves.waves() + " emeralds=" + emeralds
				+ " totems=" + totems + " bottles_left=" + bottlesLeft + " reason=" + why.replace(' ', '_'));
	}

	private void releaseKeys(BotContext ctx) {
		if (jumpDown) {
			jumpDown = false;
			ctx.mc().options.keyJump.setDown(false);
		}
		lowerShield(ctx);
		UseKey.release(ctx.mc());
	}

	// ------------------------------------------------------------------ tick

	@Override
	public TaskStatus tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (jumpDown) { // a tap: down for exactly one tick
			jumpDown = false;
			ctx.mc().options.keyJump.setDown(false);
		}
		if (!ctx.dimension().equals(spotDim)) {
			return finish(false, "I left the raid spot's dimension");
		}
		bottlesLeft = RaidWorld.bottles(p).size();
		RaidConfig cfg = ctx.cfg().raid;

		RaidLogic.Bar bar = RaidWorld.bar(ctx.mc());
		List<LivingEntity> raiders = RaidWorld.raidersNear(ctx, spot);
		RaidLogic.Omen omen = RaidWorld.omen(p);
		if (phase == RaidLogic.Phase.TRIGGER || phase == RaidLogic.Phase.ARMED || phase == RaidLogic.Phase.FIGHT) {
			if (waves.update(raiders.size(), ctx.tick())) {
				raidWaves++;
				RaidEvents.log(RaidEvents.Type.RAID_WAVE, "wave=" + raidWaves + " raiders=" + raiders.size());
			}
		}
		// stop conditions only between raids
		if (phase == RaidLogic.Phase.SETTLE || phase == RaidLogic.Phase.COOLDOWN) {
			long limit = request.minutes() * 1200L;
			String stop = RaidLogic.stopReason(won, request.raids(), ctx.tick() - startTick, limit);
			if (stop != null) {
				return finish(true, stop);
			}
		}

		// phase actions
		switch (phase) {
			case TRAVEL -> {
				TaskStatus st = travel(ctx);
				if (st != null) {
					return st;
				}
			}
			case SETTLE, ARMED, COOLDOWN -> {
				holdSpot(ctx, false);
				if (phase != RaidLogic.Phase.ARMED && raiders.isEmpty() && atSpot(p)) {
					eat(ctx); // to full between raids (drinking waits until the bot is done)
				}
			}
			case DRINK -> drink(ctx);
			case TRIGGER -> {
				holdSpot(ctx, true);
				if (p.onGround() && atSpot(p)) {
					ctx.mc().options.keyJump.setDown(true); // released next tick (one jump per landing)
					jumpDown = true;
				}
			}
			case FIGHT -> {
				TaskStatus st = fight(ctx, raiders);
				if (st != null) {
					return st;
				}
			}
			case LOOT -> loot(ctx);
			case DEPOSIT -> {
				TaskStatus st = depositTick(ctx);
				if (st != null) {
					return st;
				}
			}
			case DONE -> {
				return end();
			}
		}

		if (!raiders.isEmpty()) {
			lastRaiderTick = ctx.tick();
		}
		boolean inReach = false;
		for (LivingEntity r : raiders) {
			if (RaidWorld.isTarget(r) && canHit(ctx, r)) {
				inReach = true;
				break;
			}
		}
		boolean holding = phase != RaidLogic.Phase.TRAVEL && phase != RaidLogic.Phase.DEPOSIT && drift(p) <= MAX_DRIFT + 1;
		boolean heroNew = RaidWorld.hero(p) && !heroAtFightStart;
		RaidLogic.Inputs in = new RaidLogic.Inputs(atSpot(p), omen, bar, raiders.size(), heroNew, bottlesLeft,
				ctx.tick() - phaseStart, cfg.triggerSeconds * 20, ARMED_TICKS, cfg.cooldownSeconds * 20, drinkFailed,
				phase == RaidLogic.Phase.LOOT && lootFinished(ctx), needDeposit, depositDone, holding && inReach,
				ctx.tick() - lastRaiderTick, RaidWorld.barReadable());
		RaidLogic.Step step = RaidLogic.next(phase, in);
		if (step.next() != phase) {
			onTransition(ctx, step, in);
		}
		return phase == RaidLogic.Phase.DONE ? end() : TaskStatus.RUNNING;
	}

	private void onTransition(BotContext ctx, RaidLogic.Step step, RaidLogic.Inputs in) {
		RaidLogic.Phase from = phase;
		if (step.next() == RaidLogic.Phase.FIGHT) {
			heroAtFightStart = RaidWorld.hero(ctx.player());
			if ("resumed".equals(step.reason())) {
				// raiders came back after the end was counted: that end was premature
				if (lastOutcomeWon) {
					won = Math.max(0, won - 1);
				} else if (lastOutcomeLost) {
					lost = Math.max(0, lost - 1);
				}
				lastOutcomeWon = false;
				lastOutcomeLost = false;
				Log.info("raid: raiders in reach again - the raid was not over, fighting on");
			}
		}
		if (step.next() == RaidLogic.Phase.SETTLE && from == RaidLogic.Phase.DRINK) {
			UseKey.release(ctx.mc()); // raiders near: never drink now
			if (ctx.player().isUsingItem()) {
				ctx.mc().gameMode.releaseUsingItem(ctx.player());
			}
		}
		if (step.event() != null) {
			switch (step.event()) {
				case RAID_DRINK -> { } // logged when the effect appeared (drink())
				case RAID_STARTED -> {
					raidWaves = 0;
					waves.reset();
					if (waves.update(in.raidersNear(), ctx.tick())) {
						raidWaves = 1;
						RaidEvents.log(RaidEvents.Type.RAID_WAVE, "wave=1 raiders=" + in.raidersNear());
					}
					RaidEvents.log(RaidEvents.Type.RAID_STARTED, "raid=" + (won + lost + 1) + " bar=" + in.bar().name().toLowerCase()
							+ " raiders=" + in.raidersNear() + (step.reason() == null ? "" : " reason=" + step.reason()));
					ctx.chat().reply(ctx.bot().tasks().owner(), "Raid " + (won + lost + 1) + " started.");
				}
				case RAID_WON -> {
					won++;
					lastOutcomeWon = true;
					lastOutcomeLost = false;
					RaidEvents.log(RaidEvents.Type.RAID_WON, "raids_won=" + won + " waves=" + raidWaves + " reason=" + step.reason());
				}
				case RAID_LOST -> {
					lost++;
					lastOutcomeLost = true;
					lastOutcomeWon = false;
					RaidEvents.log(RaidEvents.Type.RAID_LOST, "raids_lost=" + lost + " waves=" + raidWaves + " reason=" + step.reason());
					ctx.chat().notifyOwners("Raid lost (" + step.reason().replace('_', ' ') + ").");
				}
				case RAID_TRIGGER_TIMEOUT -> RaidEvents.log(RaidEvents.Type.RAID_TRIGGER_TIMEOUT, "phase=" + from.name().toLowerCase()
						+ " seconds=" + in.phaseTicks() / 20);
				default -> {
				}
			}
		}
		if (step.next() == RaidLogic.Phase.DONE) {
			doneOk = step.event() == null && step.reason() != null && step.reason().startsWith("no ominous bottles");
			doneReason = step.reason() == null ? "done" : step.reason();
		}
		if (step.next() == RaidLogic.Phase.LOOT) {
			lowerShield(ctx);
			emeraldsBefore = count(ctx, Items.EMERALD);
			totemsBefore = count(ctx, Items.TOTEM_OF_UNDYING);
			lootTarget = null;
		}
		if (step.next() == RaidLogic.Phase.DRINK) {
			drinkStarted = false;
			drinkFailed = false;
			drinkEnded = -1;
		}
		if (step.next() == RaidLogic.Phase.ARMED || step.next() == RaidLogic.Phase.FIGHT) {
			releaseKeys(ctx);
		}
		if (step.next() == RaidLogic.Phase.DEPOSIT) {
			depositDone = false;
			RaidConfig cfg = ctx.cfg().raid;
			// keep the bottles (the next raids) and the usual tools/food/totems
			deposit = cfg.chest != null
					? new DepositProcess(RaidTask::keepForRaids, new BlockPos(cfg.chest.x(), cfg.chest.y(), cfg.chest.z()), cfg.chest.dimension())
					: new DepositProcess(RaidTask::keepForRaids);
			RaidEvents.log(RaidEvents.Type.RAID_DEPOSIT, "to=" + (cfg.chest != null ? "raid_chest" : "home"));
		}
		phase(ctx, step.next());
	}

	private TaskStatus finish(boolean ok, String reason) {
		doneOk = ok;
		doneReason = reason;
		phase = RaidLogic.Phase.DONE;
		return end();
	}

	private TaskStatus end() {
		String msg = (doneReason == null ? "done" : doneReason) + " - " + won + " raid(s) won" + (lost > 0 ? ", " + lost + " lost" : "")
				+ ", +" + emeralds + " emeralds, +" + totems + " totems, " + bottlesLeft + " bottle(s) left";
		return doneOk ? TaskStatus.done(msg) : TaskStatus.failed(msg);
	}

	// ------------------------------------------------------------------ travel / spot

	/** Standing on the spot block (feet in its column, at most a jump above it). */
	boolean atSpot(LocalPlayer p) {
		return p.getBlockX() == spot.getX() && p.getBlockZ() == spot.getZ() && p.getY() >= spot.getY() - 0.5
				&& p.getY() < spot.getY() + 1.5;
	}

	private double drift(LocalPlayer p) {
		double dx = p.getX() - (spot.getX() + 0.5);
		double dz = p.getZ() - (spot.getZ() + 0.5);
		return Math.sqrt(dx * dx + dz * dz);
	}

	private TaskStatus travel(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (atSpot(p)) {
			BaritoneBridge.cancelAll();
			bestTravelDist = Double.MAX_VALUE;
			return null;
		}
		double dist = Math.sqrt(p.distanceToSqr(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5));
		if (dist < bestTravelDist - 1.0) {
			bestTravelDist = dist;
			bestTravelTick = ctx.tick();
		} else if (bestTravelDist == Double.MAX_VALUE) {
			bestTravelDist = dist;
			bestTravelTick = ctx.tick();
		} else if (ctx.tick() - bestTravelTick > NO_PROGRESS_TICKS) {
			boolean inZone = FarmProtection.nearAnyZone(ctx);
			return finish(false, (inZone ? "can't reach the raid spot without breaking blocks" : "cannot reach the raid spot")
					+ " (no progress for " + NO_PROGRESS_TICKS / 20 + " s, " + Math.round(dist) + " blocks away)");
		}
		boolean issuedLongAgo = ctx.tick() - travelIssued > TRAVEL_RETRY;
		if (issuedLongAgo && !BaritoneBridge.isGoalActive()) {
			if (travelIssued > 0 && ++travelRetries > MAX_TRAVEL_RETRIES) {
				boolean inZone = FarmProtection.nearAnyZone(ctx);
				return finish(false, inZone ? "can't reach the raid spot without breaking blocks"
						: "cannot reach the raid spot " + spot.toShortString());
			}
			travelIssued = ctx.tick();
			if (!BaritoneBridge.goTo(spot)) {
				return finish(false, "Baritone unavailable");
			}
		}
		return null;
	}

	/**
	 * Stand on the spot: walk back (no breaking: farm zone) when pushed off; stop moving otherwise. While
	 * jumping the small hops are expected.
	 */
	private void holdSpot(BotContext ctx, boolean jumping) {
		LocalPlayer p = ctx.player();
		if (atSpot(p)) {
			if (BaritoneBridge.isPathing()) {
				BaritoneBridge.cancelAll();
			}
			return;
		}
		if (!jumping || p.onGround()) {
			if (ctx.tick() - travelIssued > 20 && !BaritoneBridge.isGoalActive()) {
				travelIssued = ctx.tick();
				BaritoneBridge.goTo(spot);
			}
		}
	}

	// ------------------------------------------------------------------ drink

	private void drink(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (!drinkFailed && RaidWorld.omen(p) == RaidLogic.Omen.NONE && ctx.tick() - phaseStart > DRINK_TIMEOUT + 60) {
			// checked first: whatever happens below (cannot select, use refused, no effect), never stall here
			UseKey.release(ctx.mc());
			if (p.isUsingItem()) {
				ctx.mc().gameMode.releaseUsingItem(p);
			}
			drinkFailed = true;
			return;
		}
		if (RaidWorld.omen(p) != RaidLogic.Omen.NONE) {
			if (!drinkFailed && drinkStarted) {
				var e = p.getEffect(net.minecraft.world.effect.MobEffects.BAD_OMEN);
				int level = e == null ? 0 : e.getAmplifier() + 1;
				RaidEvents.log(RaidEvents.Type.RAID_DRINK, "level=" + level + " bottles_left=" + RaidWorld.bottles(p).size());
				drinkStarted = false;
			}
			UseKey.release(ctx.mc());
			return;
		}
		if (!drinkStarted) {
			int slot = RaidLogic.chooseBottle(RaidWorld.bottles(p), ctx.cfg().raid.preferredLevel);
			if (slot < 0) {
				drinkFailed = true;
				return;
			}
			if (!InventoryUtil.canClick(p) || p.isUsingItem()) {
				return;
			}
			int hb = InventoryUtil.select(ctx.mc(), p, slot);
			if (hb < 0 || !Ids.of(p.getMainHandItem()).equals("minecraft:ominous_bottle")) {
				return; // swapped into the hotbar this tick: drink next tick
			}
			ctx.mc().gameMode.useItem(p, InteractionHand.MAIN_HAND);
			if (p.isUsingItem()) {
				UseKey.hold(ctx.mc());
				drinkStarted = true;
				drinkEnded = -1;
				phaseStart = ctx.tick();
			} else if (ctx.tick() - phaseStart > DRINK_TIMEOUT) {
				drinkFailed = true;
			}
			return;
		}
		if (p.isUsingItem()) {
			if (ctx.tick() - phaseStart > DRINK_TIMEOUT) {
				UseKey.release(ctx.mc());
				ctx.mc().gameMode.releaseUsingItem(p);
				drinkFailed = true;
			}
			return;
		}
		UseKey.release(ctx.mc());
		if (drinkEnded < 0) {
			drinkEnded = ctx.tick();
		} else if (ctx.tick() - drinkEnded > 40) {
			drinkFailed = true; // drunk but no Bad Omen / Raid Omen appeared
		}
	}

	// ------------------------------------------------------------------ fight

	private TaskStatus fight(BotContext ctx, List<LivingEntity> raiders) {
		LocalPlayer p = ctx.player();
		RaidConfig cfg = ctx.cfg().raid;
		double maxDrift = Math.max(MAX_DRIFT, cfg.chaseRadius);
		double d = drift(p);
		if (d > maxDrift + 0.5 || Math.abs(p.getY() - spot.getY()) > 2.5) {
			// knocked off the spot (or past the chase radius): walk back (the farm zone forbids breaking)
			lowerShield(ctx);
			stopEating(ctx);
			if (driftSince < 0) {
				driftSince = ctx.tick();
			}
			if (!walkingBack || ctx.tick() - travelIssued > TRAVEL_RETRY && !BaritoneBridge.isGoalActive()) {
				walkingBack = true;
				travelIssued = ctx.tick();
				BaritoneBridge.goTo(spot);
			}
			if (ctx.tick() - driftSince > WALK_BACK_TIMEOUT) {
				return finish(false, "knocked " + Math.round(d) + " blocks off the raid spot and cannot walk back without breaking blocks");
			}
			return null;
		}
		driftSince = -1;
		totemTick(ctx);

		LivingEntity melee = target(ctx, raiders);
		boolean attackReady = melee != null && aimedId == melee.getId() && ctx.tick() > aimedSince
				&& (p.getAttackStrengthScale(0.5f) >= MIN_ATTACK_STRENGTH || killsNow(ctx, melee, p.getAttackStrengthScale(0.5f)));
		List<RaidCombatLogic.Threat> threats = new ArrayList<>();
		for (LivingEntity e : raiders) {
			boolean ranged = e instanceof Pillager || e instanceof net.minecraft.world.entity.monster.illager.Illusioner
					|| e instanceof net.minecraft.world.entity.monster.Witch;
			boolean charging = e instanceof Pillager pl && pl.isChargingCrossbow();
			double dx = e.getX() - (spot.getX() + 0.5);
			double dz = e.getZ() - (spot.getZ() + 0.5);
			threats.add(new RaidCombatLogic.Threat(e.getId(), ranged, charging, p.hasLineOfSight(e), Math.sqrt(e.distanceToSqr(p)),
					Math.sqrt(dx * dx + dz * dz), melee != null && e.getId() == melee.getId(), RaidWorld.isTarget(e)));
		}
		boolean hasShield = p.getOffhandItem().getItem() == Items.SHIELD && ToolGuard.usable(p.getOffhandItem(), ctx.cfg().toolLimits());
		boolean canEat = p.getFoodData().getFoodLevel() < 20 && foodSlot(ctx) >= 0;
		RaidCombatLogic.Decision dec = RaidCombatLogic.decide(threats, attackReady, p.getHealth(), canEat || eating, hasShield,
				cfg.chaseRadius);
		LivingEntity face = byId(raiders, dec.faceId());
		if (ctx.tick() - lastDecisionLog >= 20 && !raiders.isEmpty()) {
			lastDecisionLog = ctx.tick();
			int inReach = 0;
			for (RaidCombatLogic.Threat th : threats) {
				if (th.attackable() && p.isWithinEntityInteractionRange(byId(raiders, th.id()), 0.0)) {
					inReach++;
				}
			}
			RaidEvents.log(RaidEvents.Type.RAID_FIGHT_DECISION, "action=" + dec.action().name().toLowerCase()
					+ " target=" + (melee == null ? "none" : kindOf(melee).name().toLowerCase() + ":" + melee.getId() + ":hp" + melee.getHealth())
					+ " strength=" + String.format(java.util.Locale.ROOT, "%.2f", p.getAttackStrengthScale(0.5f))
					+ " ready=" + attackReady + " aimed=" + aimedId + "@" + (ctx.tick() - aimedSince) + " in_reach=" + inReach
					+ " raiders=" + raiders.size() + " has_shield=" + hasShield
					+ " shield=" + shieldUp + " reason=" + (lastGate.isEmpty() ? "-" : lastGate));
		}
		LivingEntity preAim = melee == null ? preAimTarget(ctx, raiders) : null;
		if (preAim != null && dec.action() != RaidCombatLogic.Action.CHASE) {
			// an evoker or witch about to enter reach: aimed already, so the first hit lands the tick it is in reach
			stopEating(ctx);
			aimAt(ctx, preAim);
			if (dec.action() == RaidCombatLogic.Action.BLOCK) {
				raiseShield(ctx);
			} else {
				lowerShield(ctx);
			}
			return null;
		}
		if (dec.action() != RaidCombatLogic.Action.EAT) {
			stopEating(ctx);
		}
		if (dec.action() != RaidCombatLogic.Action.CHASE && !walkingBack && d > MAX_DRIFT) {
			walkingBack = true; // back to the spot after a chase
			travelIssued = ctx.tick();
			BaritoneBridge.goTo(spot);
		} else if (walkingBack && d <= 0.8) {
			walkingBack = false;
			BaritoneBridge.cancelAll();
		}
		switch (dec.action()) {
			case ATTACK -> attack(ctx, melee);
			case BLOCK -> {
				if (melee != null) {
					aimAt(ctx, melee); // weapon ready, aimed: the attack follows as soon as it has recharged
				} else if (face != null) {
					faceShooter(ctx, face);
				}
				raiseShield(ctx);
			}
			case EAT -> {
				lowerShield(ctx);
				eat(ctx);
			}
			case CHASE -> {
				lowerShield(ctx);
				if (face != null && (ctx.tick() - chaseIssued > 10 || !BaritoneBridge.isGoalActive())) {
					chaseIssued = ctx.tick();
					walkingBack = false;
					BaritoneBridge.goNear(face.blockPosition(), 1); // inside the zone: no breaking/placing possible
				}
			}
			case IDLE -> {
				lowerShield(ctx);
				if (melee != null) {
					// a raider in reach but the hit is not ready yet (no shield to block with): aim at it NOW,
					// otherwise attackReady (which needs aimedId == melee) can never become true
					aimAt(ctx, melee);
				} else if (face != null) {
					faceShooter(ctx, face);
				} else {
					aimAtKillCell(ctx); // the first strike needs no turn
				}
			}
		}
		return null;
	}

	private long chaseIssued = -1000;
	private long critJumpTick = -1000;
	private int sweepWaited;
	private String lastGate = "";
	private long lastDecisionLog = -1000;
	private boolean eating;

	/**
	 * In melee reach and hittable: any part of its hitbox visible from my eyes (not just eye to eye - a raider
	 * in the hole is often half hidden by a trapdoor or the rim), or standing in the kill cell (the server checks
	 * reach only, so a hit there always lands).
	 */
	private boolean canHit(BotContext ctx, LivingEntity e) {
		LocalPlayer p = ctx.player();
		if (!p.isWithinEntityInteractionRange(e, 0.0)) {
			return false;
		}
		RaidConfig.Pos k = ctx.cfg().raid.killCell;
		if (k != null && k.dimension().equals(ctx.dimension())
				&& e.getBoundingBox().intersects(new AABB(k.x() - 1, k.y(), k.z() - 1, k.x() + 2, k.y() + 3, k.z() + 2))) {
			return true;
		}
		if (p.hasLineOfSight(e)) {
			return true;
		}
		Vec3 eye = p.getEyePosition();
		AABB b = e.getBoundingBox();
		double cx = (b.minX + b.maxX) / 2, cz = (b.minZ + b.maxZ) / 2;
		Vec3[] pts = {new Vec3(cx, b.minY + 0.1, cz), new Vec3(cx, (b.minY + b.maxY) / 2, cz), new Vec3(cx, b.maxY - 0.05, cz),
				new Vec3(b.minX + 0.05, b.maxY - 0.05, b.minZ + 0.05), new Vec3(b.maxX - 0.05, b.maxY - 0.05, b.maxZ - 0.05)};
		for (Vec3 pt : pts) {
			if (p.level().clip(new net.minecraft.world.level.ClipContext(eye, pt, net.minecraft.world.level.ClipContext.Block.COLLIDER,
					net.minecraft.world.level.ClipContext.Fluid.NONE, p)).getType() == net.minecraft.world.phys.HitResult.Type.MISS) {
				return true;
			}
		}
		return false;
	}

	/** Idle in a fight: look at raid.killCell (hopper/hole), else where the last raider was hit. */
	private void aimAtKillCell(BotContext ctx) {
		RaidConfig.Pos k = ctx.cfg().raid.killCell;
		Vec3 at = k != null && k.dimension().equals(ctx.dimension()) ? new Vec3(k.x() + 0.5, k.y() + 1.0, k.z() + 0.5) : lastHitPos;
		if (at != null && at.distanceToSqr(ctx.player().getEyePosition()) <= 36) {
			Look.at(ctx.player(), at);
		}
	}

	/** Evoker or witch within reach + 2 but not yet in reach (nearest), or null. */
	private static LivingEntity preAimTarget(BotContext ctx, List<LivingEntity> raiders) {
		LocalPlayer p = ctx.player();
		LivingEntity best = null;
		for (LivingEntity e : raiders) {
			RaidCombatLogic.Kind k = kindOf(e);
			if ((k == RaidCombatLogic.Kind.EVOKER || k == RaidCombatLogic.Kind.WITCH) && RaidWorld.isTarget(e)
					&& !p.isWithinEntityInteractionRange(e, 0.0) && p.isWithinEntityInteractionRange(e, 2.0)
					&& (best == null || e.distanceToSqr(p) < best.distanceToSqr(p))) {
				best = e;
			}
		}
		return best;
	}

	private static LivingEntity byId(List<LivingEntity> list, int id) {
		for (LivingEntity e : list) {
			if (e.getId() == id) {
				return e;
			}
		}
		return null;
	}

	/** The shield only blocks from the front: face the shooter's eyes (the stare filter still applies to endermen). */
	private static void faceShooter(BotContext ctx, LivingEntity e) {
		Look.at(ctx.player(), new Vec3(e.getX(), e.getEyeY(), e.getZ()));
	}

	/** Weapon into the hand and aim at the target; the first aimed tick is remembered (hit one tick later). */
	private void aimAt(BotContext ctx, LivingEntity t) {
		LocalPlayer p = ctx.player();
		boolean sweep = SweepGuard.wouldSweepBystanders(ctx, t);
		int sweepSword = sweep ? -1 : sweepingSwordSlot(ctx);
		int slot = sweepSword >= 0 ? sweepSword : bestWeapon(ctx, !sweep);
		if (slot >= 0 && p.getInventory().getSelectedSlot() != slot && !p.isUsingItem()) {
			InventoryUtil.select(ctx.mc(), p, slot);
		}
		Look.at(p, new Vec3(t.getX(), t.getY() + t.getBbHeight() * 0.5, t.getZ()));
		if (aimedId != t.getId()) {
			aimedId = t.getId();
			aimedSince = ctx.tick();
		}
	}

	// ------------------------------------------------------------------ eating (between waves)

	private int foodSlot(BotContext ctx) {
		LocalPlayer p = ctx.player();
		List<dev.farmbot.logic.FoodChooser.Candidate> list = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			var food = s.isEmpty() ? null : s.get(net.minecraft.core.component.DataComponents.FOOD);
			if (food != null && !Ids.of(s).equals("minecraft:ominous_bottle")) {
				list.add(new dev.farmbot.logic.FoodChooser.Candidate(i, Ids.of(s), food.nutrition(), food.saturation()));
			}
		}
		var c = dev.farmbot.logic.FoodChooser.choose(list, p.getFoodData().getFoodLevel(), p.getHealth() < RaidCombatLogic.LOW_HEALTH);
		return c == null ? -1 : c.slot();
	}

	/** Eat to full while nothing is in reach and nobody aims at the bot. */
	private void eat(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (eating) {
			if (!p.isUsingItem()) {
				eating = false;
				UseKey.release(ctx.mc());
			}
			return;
		}
		if (p.getFoodData().getFoodLevel() >= 20 || p.isUsingItem() || !InventoryUtil.canClick(p)) {
			return;
		}
		int slot = foodSlot(ctx);
		if (slot < 0) {
			return;
		}
		if (InventoryUtil.select(ctx.mc(), p, slot) < 0 || p.getMainHandItem().get(net.minecraft.core.component.DataComponents.FOOD) == null) {
			return; // swapped into the hotbar: eat next tick
		}
		ctx.mc().gameMode.useItem(p, InteractionHand.MAIN_HAND);
		if (p.isUsingItem()) {
			UseKey.hold(ctx.mc());
			eating = true;
		}
	}

	private void stopEating(BotContext ctx) {
		if (eating) {
			eating = false;
			UseKey.release(ctx.mc());
			if (ctx.player().isUsingItem() && !shieldUp) {
				ctx.mc().gameMode.releaseUsingItem(ctx.player());
			}
		}
	}

	// ------------------------------------------------------------------ totem with a shield

	/** raid.equipTotem with a shield in the offhand: totem in the hotbar, into the offhand at low health. */
	private void totemTick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (!InventoryUtil.canClick(p) || ctx.tick() % 5 != 0) {
			return;
		}
		int totem = InventoryUtil.find(p, s -> s.getItem() == Items.TOTEM_OF_UNDYING);
		int shield = InventoryUtil.find(p, s -> s.getItem() == Items.SHIELD && ToolGuard.usable(s, ctx.cfg().toolLimits()));
		RaidCombatLogic.TotemMove m = RaidCombatLogic.totem(ctx.cfg().raid.equipTotem, p.getHealth(),
				p.getOffhandItem().getItem() == Items.SHIELD, p.getOffhandItem().getItem() == Items.TOTEM_OF_UNDYING,
				totem >= 0 && totem < InventoryUtil.HOTBAR_SIZE, totem >= InventoryUtil.HOTBAR_SIZE, shield >= 0);
		int id = p.inventoryMenu.containerId;
		var gm = ctx.mc().gameMode;
		switch (m) {
			case TO_OFFHAND -> {
				lowerShield(ctx);
				gm.handleContainerInput(id, InventoryUtil.menuSlot(totem), 40, ContainerInput.SWAP, p);
				Log.info("raid: health " + Math.round(p.getHealth()) + " - totem of undying into the offhand");
			}
			case SHIELD_BACK -> gm.handleContainerInput(id, InventoryUtil.menuSlot(shield), 40, ContainerInput.SWAP, p);
			case TO_HOTBAR -> {
				int hb = -1;
				for (int h = InventoryUtil.HOTBAR_SIZE - 1; h >= 0; h--) {
					if (InventoryUtil.get(p, h).isEmpty()) {
						hb = h;
						break;
					}
				}
				if (hb >= 0) {
					gm.handleContainerInput(id, InventoryUtil.menuSlot(totem), hb, ContainerInput.SWAP, p);
				}
			}
			case NONE -> {
			}
		}
	}

	/** Nearest raid target in reach (raiders and vexes only; never villagers, golems, players, named/tamed). */
	/**
	 * Raid target in reach by kill priority (an attacking vex, the evoker, vexes, the witch, illusioner, vindicator,
	 * ravager, pillager), then fewest hits to kill with the selected weapon; raiders and vexes only (never villagers,
	 * golems, players, named/tamed).
	 */
	private LivingEntity target(BotContext ctx, List<LivingEntity> raiders) {
		LocalPlayer p = ctx.player();
		int ws = bestWeapon(ctx, true);
		double dmg = ws < 0 ? 1 : RaidCombatLogic.damage(Ids.of(InventoryUtil.get(p, ws)), sharpness(InventoryUtil.get(p, ws)));
		List<RaidCombatLogic.Target> cands = new ArrayList<>();
		for (LivingEntity e : raiders) {
			boolean vexAttacking = e instanceof net.minecraft.world.entity.monster.Vex v && (v.isCharging() || p.getLastHurtByMob() == v);
			cands.add(new RaidCombatLogic.Target(e.getId(), kindOf(e), e.getHealth(), vexAttacking,
					canHit(ctx, e), RaidWorld.isTarget(e), e.distanceToSqr(p)));
		}
		int id = -1;
		int sweepSlot = sweepingSwordSlot(ctx);
		if (sweepSlot >= 0) {
			double sweepDmg = RaidCombatLogic.damage(Ids.of(InventoryUtil.get(p, sweepSlot)), sharpness(InventoryUtil.get(p, sweepSlot)));
			List<RaidCombatLogic.SweepTarget> st = new ArrayList<>();
			for (int i = 0; i < raiders.size(); i++) {
				LivingEntity e = raiders.get(i);
				st.add(new RaidCombatLogic.SweepTarget(cands.get(i), sweepRaiders(ctx, e), SweepGuard.wouldSweepBystanders(ctx, e)));
			}
			id = RaidCombatLogic.pickSweepTarget(st, sweepDmg, aimedId);
		}
		if (id < 0) {
			id = RaidCombatLogic.pickTarget(cands, dmg, aimedId);
		}
		for (LivingEntity e : raiders) {
			if (e.getId() == id) {
				return e;
			}
		}
		return null;
	}

	private void attack(BotContext ctx, LivingEntity t) {
		LocalPlayer p = ctx.player();
		boolean bystanders = SweepGuard.wouldSweepBystanders(ctx, t);
		int sweepSword = sweepingSwordSlot(ctx);
		int best = bestWeapon(ctx, !bystanders);
		int slot = best;
		boolean useSweep = false;
		if (sweepSword >= 0 && !bystanders) {
			double sweepDmg = RaidCombatLogic.damage(Ids.of(InventoryUtil.get(p, sweepSword)), sharpness(InventoryUtil.get(p, sweepSword)));
			double otherDmg = best < 0 ? 1 : RaidCombatLogic.damage(Ids.of(InventoryUtil.get(p, best)), sharpness(InventoryUtil.get(p, best)));
			if (RaidCombatLogic.preferSweepSword(sweepRaiders(ctx, t) + 1, sweepDmg, otherDmg)) {
				slot = sweepSword;
				useSweep = true;
			}
		}
		if (slot < 0 && bystanders) {
			slot = bestWeapon(ctx, true); // only a sword left: it may only hit with a crit (a crit never sweeps)
		}
		if (slot >= 0 && p.getInventory().getSelectedSlot() != slot) {
			InventoryUtil.select(ctx.mc(), p, slot);
		} else if (slot < 0) {
			bareHands(ctx);
		}
		Look.at(p, new Vec3(t.getX(), t.getY() + t.getBbHeight() * 0.5, t.getZ()));
		if (aimedId != t.getId()) {
			aimedId = t.getId();
			aimedSince = ctx.tick(); // hit one tick after turning at the earliest
			return;
		}
		float strength = p.getAttackStrengthScale(0.5f);
		if (p.isUsingItem() && !shieldUp) {
			return; // eating/drinking: not now
		}
		ItemStack held = p.getMainHandItem();
		boolean swordInHand = ItemRanks.isSword(Ids.of(held));
		boolean critOnly = bystanders && swordInHand; // a sweep would hit a bystander: only a crit may land
		var v = p.getDeltaMovement();
		boolean sweepNow = swordInHand && useSweep;
		if (sweepNow && p.isSprinting()) {
			p.setSprinting(false);
			ctx.mc().options.keySprint.setDown(false);
		}
		// vanilla isSweepAttack uses the movement speed attribute (getSpeed() of the client player may be 0)
		double speed = p.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
		boolean sweepOk = RaidCombatLogic.sweepConditions(swordInHand, strength, p.onGround(), p.isSprinting(), v.x * v.x + v.z * v.z,
				speed, false);
		sweepWaited = sweepNow && strength >= 0.95f && !sweepOk ? sweepWaited + 1 : 0;
		RaidCombatLogic.Gate gate = RaidCombatLogic.strikeGate(ctx.tick() > aimedSince, strength, killsNow(ctx, t, strength),
				swordInHand, sweepNow, sweepRaiders(ctx, t) + 1,
				RaidCombatLogic.ticksToFull(strength, p.getCurrentItemAttackStrengthDelay()), sweepOk, sweepWaited);
		lastGate = gate.reason();
		if (gate.strike() == RaidCombatLogic.Strike.SHIELD) {
			raiseShield(ctx);
			return;
		}
		if (gate.strike() == RaidCombatLogic.Strike.WAIT) {
			return;
		}
		boolean full = strength >= 0.95f;
		if (critOnly && full || !sweepNow && full && !critOnly) {
			// optional critical hit (or required: no sweep near bystanders): jump on the spot, strike while falling
			boolean lowCeiling = !ctx.level().getBlockState(p.blockPosition().above(2)).getCollisionShape(ctx.level(),
					p.blockPosition().above(2)).isEmpty();
			boolean still = atSpot(p) && v.x * v.x + v.z * v.z < 0.0025 && !BaritoneBridge.isPathing();
			boolean jumped = ctx.tick() - critJumpTick <= 12;
			RaidCombatLogic.CritStep step = RaidCombatLogic.crit(ctx.cfg().raid.critHits || critOnly, true, p.onGround(), v.y, lowCeiling,
					still, jumped);
			switch (step) {
				case JUMP -> {
					ctx.mc().options.keyJump.setDown(true); // released next tick (one jump)
					jumpDown = true;
					critJumpTick = ctx.tick();
					lastGate = "crit_jump";
					return;
				}
				case WAIT -> {
					lastGate = "crit_rising";
					return; // rising: strike on the way down
				}
				case NORMAL -> {
					if (critOnly) {
						lastGate = "no_sweep_near_bystander";
						return; // no crit possible now and a sweep would hit a bystander: no swing
					}
				}
				case STRIKE -> {
				}
			}
		} else if (critOnly && strength > 0.9f) {
			lastGate = "no_sweep_near_bystander";
			return;
		}
		strike(ctx, t, held, useSweep);
	}

	/** Expected damage of the held weapon at the current strength kills {@code t} (its health is synced to the client). */
	private static boolean killsNow(BotContext ctx, LivingEntity t, float strength) {
		ItemStack held = ctx.player().getMainHandItem();
		String id = held.isEmpty() ? "" : Ids.of(held);
		double base = RaidCombatLogic.damage(id, 0);
		double bonus = RaidCombatLogic.damage(id, sharpness(held)) - base;
		return RaidCombatLogic.strikeNow(t.getHealth(), RaidCombatLogic.damageAt(base, bonus, strength));
	}

	private void strike(BotContext ctx, LivingEntity t, ItemStack held, boolean sweep) {
		LocalPlayer p = ctx.player();
		if (shieldUp) {
			lowerShield(ctx); // down only for this attack (released before the attack packet), raised again next tick
		}
		if (held.isDamageableItem() && !ToolGuard.usable(held, ctx.cfg().toolLimits())) {
			return; // never hit with a retired tool
		}
		ctx.mc().gameMode.attack(p, t);
		p.swing(InteractionHand.MAIN_HAND, held.getAttackAnimation(), false);
		p.connection.send(ServerboundPunchPacket.INSTANCE);
		ctx.bot().stats().attacks++;
		lastHitPos = t.position();
		var key = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(t.getType());
		Log.event(Events.Type.ATTACKED, (key == null ? "unknown" : key.toString()) + " id=" + t.getId() + " hp=" + Math.round(t.getHealth())
				+ " weapon=" + (held.isEmpty() ? "hand" : Ids.shortId(Ids.of(held))) + " raid=true" + (sweep ? " sweep=true" : ""));
	}

	/** Where the last raider was hit (the kill cell when raid.killCell is not set). */
	private Vec3 lastHitPos;

	/** Best damage per hit (one-tapping: Sharpness, axe vs sword), never a retired tool; -1 = bare hands. */
	private static int bestWeapon(BotContext ctx, boolean allowSwords) {
		List<RaidCombatLogic.Weapon> ws = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			String id = s.isEmpty() ? "" : Ids.of(s);
			if (!s.isEmpty() && (ItemRanks.isSword(id) || ItemRanks.isAxe(id) || id.equals("minecraft:mace"))) {
				ws.add(new RaidCombatLogic.Weapon(i, id, sharpness(s), ToolGuard.usable(s, ctx.cfg().toolLimits()), ItemRanks.isSword(id)));
			}
		}
		return RaidCombatLogic.bestWeapon(ws, allowSwords);
	}

	/** Usable sword with Sweeping Edge (any level), best damage; -1 if none. */
	private static int sweepingSwordSlot(BotContext ctx) {
		int best = -1;
		double bestDmg = -1;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (s.isEmpty() || !ItemRanks.isSword(Ids.of(s)) || !ToolGuard.usable(s, ctx.cfg().toolLimits())
					|| level(s, net.minecraft.world.item.enchantment.Enchantments.SWEEPING_EDGE) <= 0) {
				continue;
			}
			double d = RaidCombatLogic.damage(Ids.of(s), sharpness(s));
			if (d > bestDmg) {
				bestDmg = d;
				best = i;
			}
		}
		return best;
	}

	/** Other raiders a sweep on {@code t} would hit (vanilla area: t's box inflated 1/0.25/1, within 3 blocks of the bot). */
	private static int sweepRaiders(BotContext ctx, LivingEntity t) {
		LocalPlayer p = ctx.player();
		int n = 0;
		for (LivingEntity e : ctx.level().getEntitiesOfClass(LivingEntity.class,
				t.getBoundingBox().inflate(RaidCombatLogic.SWEEP_XZ, RaidCombatLogic.SWEEP_Y, RaidCombatLogic.SWEEP_XZ))) {
			if (e != p && e != t && e.isAlive() && RaidWorld.isTarget(e) && e.distanceToSqr(p) < RaidCombatLogic.SWEEP_PLAYER_DIST_SQ) {
				n++;
			}
		}
		return n;
	}

	static int level(ItemStack s, net.minecraft.resources.ResourceKey<net.minecraft.world.item.enchantment.Enchantment> key) {
		var e = s.get(net.minecraft.core.component.DataComponents.ENCHANTMENTS);
		if (e == null) {
			return 0;
		}
		for (var holder : e.keySet()) {
			if (holder.is(key)) {
				return e.getLevel(holder);
			}
		}
		return 0;
	}

	/** Sharpness level of a stack (0 if none). */
	static int sharpness(ItemStack s) {
		var e = s.get(net.minecraft.core.component.DataComponents.ENCHANTMENTS);
		if (e == null) {
			return 0;
		}
		for (var holder : e.keySet()) {
			if (holder.is(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS)) {
				return e.getLevel(holder);
			}
		}
		return 0;
	}

	static RaidCombatLogic.Kind kindOf(LivingEntity e) {
		if (e instanceof net.minecraft.world.entity.monster.illager.Evoker) {
			return RaidCombatLogic.Kind.EVOKER;
		}
		if (e instanceof net.minecraft.world.entity.monster.Vex) {
			return RaidCombatLogic.Kind.VEX;
		}
		if (e instanceof net.minecraft.world.entity.monster.Witch) {
			return RaidCombatLogic.Kind.WITCH;
		}
		if (e instanceof net.minecraft.world.entity.monster.illager.Illusioner) {
			return RaidCombatLogic.Kind.ILLUSIONER;
		}
		if (e instanceof net.minecraft.world.entity.monster.illager.Vindicator) {
			return RaidCombatLogic.Kind.VINDICATOR;
		}
		if (e instanceof net.minecraft.world.entity.monster.Ravager) {
			return RaidCombatLogic.Kind.RAVAGER;
		}
		if (e instanceof Pillager) {
			return RaidCombatLogic.Kind.PILLAGER;
		}
		return RaidCombatLogic.Kind.OTHER;
	}

	private static void bareHands(BotContext ctx) {
		LocalPlayer p = ctx.player();
		ItemStack held = p.getMainHandItem();
		if (held.isEmpty() || !held.isDamageableItem()) {
			return;
		}
		for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
			ItemStack s = InventoryUtil.get(p, h);
			if (s.isEmpty() || !s.isDamageableItem()) {
				p.getInventory().setSelectedSlot(h);
				return;
			}
		}
	}

	/** Pillagers shooting from a distance (in sight): block with the shield while nothing is in reach. */
	private static boolean shieldNeeded(BotContext ctx, List<LivingEntity> raiders) {
		LocalPlayer p = ctx.player();
		for (LivingEntity e : raiders) {
			if (e instanceof Pillager && e.distanceToSqr(p) <= SHIELD_RADIUS * SHIELD_RADIUS && p.hasLineOfSight(e)) {
				return true;
			}
		}
		return false;
	}

	private void raiseShield(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (shieldUp || p.isUsingItem() || p.getOffhandItem().getItem() != Items.SHIELD
				|| !ToolGuard.usable(p.getOffhandItem(), ctx.cfg().toolLimits())) {
			return;
		}
		ctx.mc().gameMode.useItem(p, InteractionHand.OFF_HAND);
		if (p.isUsingItem()) {
			UseKey.hold(ctx.mc());
			shieldUp = true;
		}
	}

	private void lowerShield(BotContext ctx) {
		if (shieldUp) {
			shieldUp = false;
			UseKey.release(ctx.mc());
			if (ctx.player().isUsingItem()) {
				ctx.mc().gameMode.releaseUsingItem(ctx.player());
			}
		}
	}

	// ------------------------------------------------------------------ loot / deposit

	private boolean lootFinished;

	private boolean lootFinished(BotContext ctx) {
		return lootFinished;
	}

	private void loot(BotContext ctx) {
		LocalPlayer p = ctx.player();
		boolean keepCrossbows = ctx.cfg().raid.keepCrossbows;
		List<ItemEntity> items = ctx.level().getEntitiesOfClass(ItemEntity.class,
				new AABB(spot).inflate(LOOT_RADIUS, 3, LOOT_RADIUS),
				ie -> ie.isAlive() && RaidLogic.wantedLoot(Ids.of(ie.getItem()), keepCrossbows)
						&& FarmProtection.zones().stream().anyMatch(z -> z.contains(spotDim, ie.getBlockX(), ie.getBlockY(), ie.getBlockZ())));
		lootFinished = false;
		if (items.isEmpty() || ctx.tick() - phaseStart > LOOT_TIMEOUT || InventoryUtil.freeSlots(p) == 0) {
			BaritoneBridge.cancelAll();
			int e = count(ctx, Items.EMERALD) - emeraldsBefore;
			int t = count(ctx, Items.TOTEM_OF_UNDYING) - totemsBefore;
			if (e > 0 || t > 0) {
				emeralds += Math.max(0, e);
				totems += Math.max(0, t);
				RaidEvents.log(RaidEvents.Type.RAID_LOOT, "emeralds=" + Math.max(0, e) + " totems=" + Math.max(0, t));
			}
			emeraldsBefore = count(ctx, Items.EMERALD);
			totemsBefore = count(ctx, Items.TOTEM_OF_UNDYING);
			equipTotem(ctx);
			needDeposit = RaidLogic.needDeposit(InventoryUtil.MAIN_SIZE - InventoryUtil.freeSlots(p), InventoryUtil.MAIN_SIZE,
					ctx.cfg().raid.depositAt);
			lootFinished = true;
			return;
		}
		ItemEntity nearest = items.get(0);
		for (ItemEntity ie : items) {
			if (ie.distanceToSqr(p) < nearest.distanceToSqr(p)) {
				nearest = ie;
			}
		}
		if (nearest != lootTarget || ctx.tick() - lootIssued > 40) {
			lootTarget = nearest;
			lootIssued = ctx.tick();
			BaritoneBridge.goNear(nearest.blockPosition(), 0);
		}
	}

	/** raid.equipTotem: a totem into an empty offhand (a shield there stays). */
	private static void equipTotem(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (!ctx.cfg().raid.equipTotem || !p.getOffhandItem().isEmpty() || !InventoryUtil.canClick(p)) {
			return;
		}
		int slot = InventoryUtil.find(p, s -> s.getItem() == Items.TOTEM_OF_UNDYING);
		if (slot >= 0) {
			ctx.mc().gameMode.handleContainerInput(p.inventoryMenu.containerId, InventoryUtil.menuSlot(slot), 40, ContainerInput.SWAP, p);
			Log.info("raid: totem of undying into the offhand");
		}
	}

	private static int count(BotContext ctx, net.minecraft.world.item.Item item) {
		return InventoryUtil.count(ctx.player(), Set.of(item));
	}

	/** Raiders and vexes (the raid's mobs), for other modules. */
	public static boolean isRaider(net.minecraft.world.entity.Entity e) {
		return e instanceof net.minecraft.world.entity.raid.Raider || e instanceof net.minecraft.world.entity.monster.Vex;
	}

	/** Never deposited by the raid farm: ominous bottles (the next raids). */
	static boolean keepForRaids(ItemStack s) {
		return Ids.of(s).equals("minecraft:ominous_bottle");
	}

	private TaskStatus depositTick(BotContext ctx) {
		TaskStatus st = deposit.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return null;
		}
		deposit.abort(ctx);
		deposit = null;
		depositDone = true;
		needDeposit = false;
		if (st.state() == TaskStatus.State.FAILED) {
			return finish(false, "deposit failed: " + st.message());
		}
		ctx.bot().stats().deposits++;
		return null;
	}

	// ------------------------------------------------------------------ SpotHolder (Defend / Flee)

	private boolean holdsSpot(BotContext ctx) {
		return spot != null && phase != RaidLogic.Phase.TRAVEL && phase != RaidLogic.Phase.DEPOSIT && phase != RaidLogic.Phase.DONE
				&& ctx.dimension().equals(spotDim) && drift(ctx.player()) <= ctx.cfg().raid.protectRadius;
	}

	/** While a raid runs Baritone never breaks or places blocks (anywhere, also during survival actions). */
	@Override
	public boolean protectsSpot(BotContext ctx) {
		return true;
	}

	@Override
	public boolean constrainsMovement(BotContext ctx) {
		return holdsSpot(ctx);
	}

	/**
	 * Defend leaves raiders and vexes to this task (it fights them from the spot) and ignores anything it
	 * cannot hit from where it stands; a creeper about to explode is never ignored.
	 */
	@Override
	public boolean defendIgnores(BotContext ctx, LivingEntity e) {
		if (!holdsSpot(ctx)) {
			return false;
		}
		if (e instanceof Creeper c && (c.getSwelling(1.0f) > 0.0f || c.getSwellDir() > 0)) {
			return false;
		}
		LocalPlayer p = ctx.player();
		if (RaidWorld.isTarget(e)) {
			return phase == RaidLogic.Phase.FIGHT; // the task fights raiders only in FIGHT; otherwise Defend does (in place)
		}
		return !(p.isWithinEntityInteractionRange(e, 0.0) && p.hasLineOfSight(e));
	}

	@Override
	public BlockPos approachCell(BotContext ctx, Vec3 target) {
		return null; // never leave the spot to chase anything
	}

	@Override
	public BlockPos evadeCell(BotContext ctx, BlockPos creeper) {
		return retreatCell(ctx, List.of(creeper));
	}

	@Override
	public boolean mayRunAway() {
		return false; // never leave the farm
	}

	/** Low health (e.g. a ravager): a standable cell within 2 blocks of the spot, away from the threats; else stay. */
	@Override
	public BlockPos retreatCell(BotContext ctx, List<BlockPos> threats) {
		if (threats.isEmpty()) {
			return null;
		}
		List<int[]> cells = new ArrayList<>();
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					BlockPos c = spot.offset(dx, dy, dz);
					if (standable(ctx, c)) {
						cells.add(new int[] {c.getX(), c.getY(), c.getZ()});
					}
				}
			}
		}
		BlockPos me = ctx.player().blockPosition();
		int i = SafeRetreat.choose(cells, new int[] {me.getX(), me.getY(), me.getZ()},
				threats.stream().map(t -> new int[] {t.getX(), t.getY(), t.getZ()}).toList(), 4, 1);
		return i < 0 ? null : new BlockPos(cells.get(i)[0], cells.get(i)[1], cells.get(i)[2]);
	}

	private static boolean standable(BotContext ctx, BlockPos c) {
		var level = ctx.level();
		return level.getBlockState(c.below()).isFaceSturdy(level, c.below(), Direction.UP)
				&& level.getBlockState(c).getCollisionShape(level, c).isEmpty()
				&& level.getBlockState(c.above()).getCollisionShape(level, c.above()).isEmpty()
				&& level.getFluidState(c).isEmpty() && level.getFluidState(c.below()).isEmpty();
	}
}
