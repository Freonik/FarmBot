package dev.farmbot.breeze;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;
import dev.farmbot.task.DepositProcess;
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
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@code breeze [rods]}: walk to the saved breeze spawner spot, fight breezes from safe ground only,
 * collect breeze rods (and trial keys), then deposit at home. Survival modules (flee, defend, eat,
 * auto deposit) pre-empt this task as usual; while it is suspended it holds no keys and no Baritone goal.
 */
public final class BreezeTask extends WorkTask implements dev.farmbot.task.SpotHolder {
	private enum Phase { TRAVEL, SCAN, FARM, FINISH_DEPOSIT, FINISH_HOME, END }

	static final String ROD = "minecraft:breeze_rod";
	static final Set<String> KEYS = Set.of("minecraft:trial_key", "minecraft:ominous_trial_key");

	private static final int SPAWNER_RADIUS = 24;
	private static final int SCAN_XZ = 16;
	private static final int SCAN_Y = 5;
	private static final int CELLS_PER_TICK = 96;
	private static final int MAX_SAFE_CELLS = 4096;
	private static final double FIGHT_RADIUS = 16;
	private static final double LOOT_RADIUS = 12;
	private static final double APPROACH_CELL_DIST = 2.5;
	private static final int STAND_MIN = 3;
	private static final int STAND_MAX = 9;
	/** Keep this far from spawners that spawn other mobs (vanilla activation range is 14). */
	private static final int OTHER_SPAWNER_AVOID = 15;
	private static final int ARRIVE_DIST = 4;
	private static final int REPATH = 10;
	private static final int TRAVEL_RETRY_TICKS = 40;
	private static final int MAX_TRAVEL_RETRIES = 5;
	private static final float MIN_ATTACK_STRENGTH = 0.95f;
	private static final int LOOT_TIMEOUT = 200;
	private static final int LOOT_IGNORE = 1200;
	private static final int COOLDOWN_REPORT = 20 * 60 * 5;
	private static final int FAR_REPORT = 20 * 60;

	private final BreezeSession session;
	private Phase phase = Phase.TRAVEL;
	private TaskStatus endStatus;

	// travel
	private BlockPos spot;
	private long issuedTick;
	private int retries;
	private long travelDeadline;
	private long lastFarReport;

	// safe-cell scan
	private final List<BlockPos> safeCells = new ArrayList<>();
	private int scanIndex;
	private int scanTotal;

	// spawners: position -> tracked state
	private final Map<BlockPos, Tracked> spawners = new HashMap<>();
	private SpawnerStates.Situation situation = SpawnerStates.Situation.NO_SPAWNERS;
	private long lastSpawnerScan = -1000;
	private long inactiveSince = -1;
	/** Last tick a living breeze was within engagement range (start of the run counts as one). */
	private long lastBreezeNear;
	private boolean waitingCooldown;
	private long lastCooldownReport = -1_000_000;

	// fighting
	private int targetId = -1;
	private long aimSince;
	private long lastAimTick = -10;
	private boolean shieldUp;
	private BlockPos goalCell;
	private long lastPath = -1000;
	private final Map<Integer, Entity> hit = new HashMap<>();
	private long lastEdgeCheck = -100;
	private boolean nearEdge;
	private boolean edgeReported;
	private boolean lowReported;
	private long lowSince = -1;
	private float lowStartHp;
	private long offGroundSince = -1;
	private static final int LOW_HEALTH_GIVE_UP = 20 * 90;
	private static final int OFF_GROUND_RECOVER = 40;
	private String mode = "";

	// loot
	private int lootId = -1;
	private long lootSince;
	private final Map<Integer, Long> lootIgnored = new HashMap<>();

	// inventory counting
	private int lastRods = -1;
	private int lastKeys = -1;
	private long lastProgress;

	// finish
	private DepositProcess deposit;
	private String finishMessage = "";
	private boolean finishOk;
	private long finishIssued;
	private int finishRetries;

	private record Tracked(SpawnerStates.Phase phase, SpawnerStates.Mob mob, String mobId, long since, boolean sawStart, boolean ominous) {
	}

	BreezeTask(BreezeSession session) {
		// BREEZE with the command line; restarts after death are BreezeCommands' job (DeathHandler skips BREEZE)
		super(new BotCommand(BotCommand.Type.BREEZE, "breeze " + session.target, session.target));
		this.session = session;
	}

	@Override
	public String name() {
		return "breeze " + session.target;
	}

	@Override
	public boolean gathers() {
		return true; // a full inventory triggers the normal auto deposit
	}

	// ------------------------------------------------------------------ start checks

	/** Null if the bot may start; otherwise the reason it refuses. */
	static String refusal(BotContext ctx, BreezeSession session) {
		BreezeConfig cfg = ctx.cfg().breeze;
		if (cfg.spot == null) {
			return "no breeze spot set - stand at the trial chamber's breeze spawners and use setbreeze";
		}
		if (!cfg.spot.dimension().equals(ctx.dimension())) {
			return "the breeze spot is in " + cfg.spot.dimension() + " but I am in " + ctx.dimension();
		}
		if (session.deaths > cfg.maxDeaths) {
			return "died " + session.deaths + " time(s), maxDeaths is " + cfg.maxDeaths;
		}
		LocalPlayer p = ctx.player();
		EngagementPolicy.Verdict g = EngagementPolicy.gear(hasChestplate(p), p.getArmorValue(), cfg.minArmor, weaponSlot(ctx, null) >= 0);
		if (g != EngagementPolicy.Verdict.ENGAGE) {
			return g.reason + " (I need a chestplate, at least " + cfg.minArmor + " armor points - I have "
					+ p.getArmorValue() + " - and a usable sword, axe or mace)";
		}
		if (!(p.getHealth() >= cfg.minHealthToEngage)) {
			return "health " + Math.round(p.getHealth()) + " is below minHealthToEngage " + cfg.minHealthToEngage + " - heal first";
		}
		if (InventoryUtil.freeSlots(p) == 0) {
			return "my inventory is full - deposit first";
		}
		return null;
	}

	static boolean hasChestplate(LocalPlayer p) {
		ItemStack chest = p.getItemBySlot(EquipmentSlot.CHEST);
		return !chest.isEmpty() && ItemRanks.armorSlot(Ids.of(chest)) == ItemRanks.ArmorSlot.CHEST;
	}

	/** Best usable melee weapon slot (0-35), -1 if none. {@code target} null: swords always allowed. */
	static int weaponSlot(BotContext ctx, Entity target) {
		List<ToolPolicy.Tool> tools = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && s.isDamageableItem()) {
				tools.add(ToolGuard.describe(i, s));
			}
		}
		boolean swords = target == null || !SweepGuard.wouldSweepBystanders(ctx, target);
		return BreezeTargeting.chooseWeapon(tools, ctx.cfg().toolLimits(), swords);
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		String no = refusal(ctx, session);
		if (no != null) {
			BreezeEvents.log(BreezeEvents.Type.BREEZE_REFUSED, "reason=" + no.replace(' ', '_'));
			LocalPlayer me = ctx.player();
			if (no.startsWith(EngagementPolicy.Verdict.NO_WEAPON.reason) && EngagementPolicy.gear(hasChestplate(me), me.getArmorValue(),
					ctx.cfg().breeze.minArmor, false) == EngagementPolicy.Verdict.NO_WEAPON) {
				// only the weapon is missing: craft.autoReplace may craft a sword (at least stone) and restart
				return TaskStatus.failedNoTool("refusing: " + no, "sword", ItemRanks.TIER_STONE);
			}
			return TaskStatus.failed("refusing: " + no);
		}
		BreezeConfig.Spot s = ctx.cfg().breeze.spot;
		spot = new BlockPos(s.x(), s.y(), s.z());
		lastProgress = ctx.tick();
		lastBreezeNear = ctx.tick();
		countInventory(ctx);
		BreezeEvents.log(BreezeEvents.Type.BREEZE_STARTED, "target=" + session.target + " spot=" + s.x() + "," + s.y() + "," + s.z()
				+ " deaths=" + session.deaths);
		double dist = distToSpot(ctx);
		if (dist <= ARRIVE_DIST) {
			arrive(ctx);
			return TaskStatus.RUNNING;
		}
		long eta = BreezeTargeting.etaSeconds(dist);
		travelDeadline = ctx.tick() + Math.max(ctx.cfg().taskStallSeconds, eta * 3 + 120) * 20L;
		BreezeEvents.log(BreezeEvents.Type.BREEZE_TRAVEL, "distance=" + Math.round(dist) + " eta_s=" + eta);
		if (dist > 32) {
			ctx.chat().reply(session.reply, "Breeze spot " + s.describe() + " is " + Math.round(dist) + " blocks away, ETA ~"
					+ formatDuration(eta) + " (walking).");
		}
		lastFarReport = ctx.tick();
		return issueTravel(ctx) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
	}

	private boolean issueTravel(BotContext ctx) {
		issuedTick = ctx.tick();
		return BaritoneBridge.goNear(spot, 2);
	}

	private double distToSpot(BotContext ctx) {
		return Math.sqrt(ctx.player().position().distanceToSqr(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5));
	}

	private void arrive(BotContext ctx) {
		BaritoneBridge.cancelAll();
		phase = Phase.SCAN;
		scanIndex = 0;
		scanTotal = (2 * SCAN_XZ + 1) * (2 * SCAN_XZ + 1) * (2 * SCAN_Y + 1);
		safeCells.clear();
		if (session.arrivedTick < 0) {
			session.arrivedTick = ctx.tick();
		}
		lastProgress = ctx.tick();
		BreezeEvents.log(BreezeEvents.Type.BREEZE_ARRIVED, "pos=" + ctx.player().blockPosition().toShortString());
	}

	// ------------------------------------------------------------------ tick

	@Override
	public TaskStatus tick(BotContext ctx) {
		if (phase == Phase.END) {
			return endStatus;
		}
		if (ctx.tick() % 5 == 0) {
			countInventory(ctx);
		}
		trackKills(ctx);
		if (session.rods >= session.target && phase.ordinal() < Phase.FINISH_DEPOSIT.ordinal()) {
			beginFinish(ctx, true, "collected " + session.rods + " breeze rods");
		}
		return switch (phase) {
			case TRAVEL -> travel(ctx);
			case SCAN -> scan(ctx);
			case FARM -> farm(ctx);
			case FINISH_DEPOSIT -> finishDeposit(ctx);
			case FINISH_HOME -> finishHome(ctx);
			case END -> endStatus;
		};
	}

	private TaskStatus travel(BotContext ctx) {
		double dist = distToSpot(ctx);
		if (dist <= ARRIVE_DIST) {
			arrive(ctx);
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() > travelDeadline) {
			return TaskStatus.failed("timed out walking to the breeze spot (" + Math.round(dist) + " blocks left)");
		}
		if (ctx.tick() - issuedTick > TRAVEL_RETRY_TICKS && !BaritoneBridge.isGoalActive()) {
			if (++retries > MAX_TRAVEL_RETRIES) {
				return TaskStatus.failed("cannot find a path to the breeze spot (" + Math.round(dist) + " blocks away)");
			}
			issueTravel(ctx);
		}
		if (dist > 64 && ctx.tick() - lastFarReport >= FAR_REPORT) {
			lastFarReport = ctx.tick();
			ctx.chat().reply(session.reply, "Breeze: " + Math.round(dist) + " blocks to the spot, ETA ~"
					+ formatDuration(BreezeTargeting.etaSeconds(dist)) + ".");
		}
		mode = "travelling (" + Math.round(dist) + " blocks)";
		return TaskStatus.RUNNING;
	}

	/** Finds safe standing cells around the spot, a bounded number per tick. */
	private TaskStatus scan(BotContext ctx) {
		mode = "checking the area for safe ground";
		DropEdge.Grid g = BreezeWorld.grid(ctx.level());
		int side = 2 * SCAN_XZ + 1;
		int layer = side * side;
		for (int n = 0; n < CELLS_PER_TICK && scanIndex < scanTotal; n++, scanIndex++) {
			int y = scanIndex / layer - SCAN_Y;
			int rem = scanIndex % layer;
			int x = rem / side - SCAN_XZ;
			int z = rem % side - SCAN_XZ;
			int wx = spot.getX() + x;
			int wy = spot.getY() + y;
			int wz = spot.getZ() + z;
			if (safeCells.size() < MAX_SAFE_CELLS && DropEdge.safeCell(g, wx, wy, wz)) {
				safeCells.add(new BlockPos(wx, wy, wz));
			}
		}
		if (scanIndex < scanTotal) {
			return TaskStatus.RUNNING;
		}
		updateSpawners(ctx, true);
		Log.info("breeze: " + safeCells.size() + " safe cells, " + spawners.size() + " trial spawner(s) near " + spot.toShortString());
		if (safeCells.isEmpty()) {
			beginFinish(ctx, false, "no safe ground near the spot (every place is within 2 blocks of a drop of 4+ blocks)");
			return TaskStatus.RUNNING;
		}
		phase = Phase.FARM;
		lastProgress = ctx.tick();
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ farming

	private TaskStatus farm(BotContext ctx) {
		BreezeConfig cfg = ctx.cfg().breeze;
		LocalPlayer p = ctx.player();
		long limit = cfg.timeLimitMinutes * 1200L;
		long elapsed = ctx.tick() - session.arrivedTick;
		if (ctx.tick() - lastSpawnerScan >= 20) {
			updateSpawners(ctx, false);
		}
		boolean onGround = p.onGround();
		if (onGround && ctx.tick() - lastEdgeCheck >= 4) {
			lastEdgeCheck = ctx.tick();
			BlockPos feet = BlockPos.containing(p.getX(), p.getY() + 0.01, p.getZ());
			nearEdge = DropEdge.nearDrop(BreezeWorld.grid(ctx.level()), feet.getX(), feet.getY(), feet.getZ());
		}
		EngagementPolicy.Verdict v = EngagementPolicy.decide(new EngagementPolicy.Input(p.getHealth(), cfg.minHealthToEngage,
				p.getArmorValue(), cfg.minArmor, hasChestplate(p), weaponSlot(ctx, null) >= 0, nearEdge, onGround,
				session.deaths, cfg.maxDeaths, elapsed >= limit));
		if (v.endsRun()) {
			lowerShield(ctx);
			if (v == EngagementPolicy.Verdict.TIME_UP) {
				beginFinish(ctx, true, "time limit of " + cfg.timeLimitMinutes + " min reached");
			} else {
				BreezeEvents.log(BreezeEvents.Type.BREEZE_REFUSED, "reason=" + v.name());
				noWeaponEnd = v == EngagementPolicy.Verdict.NO_WEAPON;
				beginFinish(ctx, false, "stopped fighting: " + v.reason);
			}
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() - lastProgress > ctx.cfg().taskStallSeconds * 20L && !waitingCooldown) {
			beginFinish(ctx, false, "no progress for " + ctx.cfg().taskStallSeconds + " s");
			return TaskStatus.RUNNING;
		}
		// the "not regenerating" timer follows health itself (an edge/airborne verdict may come first)
		boolean lowHp = !(p.getHealth() >= cfg.minHealthToEngage);
		if (!lowHp) {
			lowReported = false;
			lowSince = -1;
		} else if (lowSince < 0) {
			lowSince = ctx.tick();
			lowStartHp = p.getHealth();
		} else if (ctx.tick() - lowSince > LOW_HEALTH_GIVE_UP && p.getHealth() <= lowStartHp) {
			beginFinish(ctx, false, "health stays at " + Math.round(p.getHealth()) + ", below minHealthToEngage "
					+ cfg.minHealthToEngage + " (not regenerating - feed me)");
			return TaskStatus.RUNNING;
		}
		if (onGround) {
			offGroundSince = -1;
		} else if (offGroundSince < 0) {
			offGroundSince = ctx.tick();
		}
		if (v != EngagementPolicy.Verdict.NEAR_EDGE && onGround) {
			edgeReported = false;
		}

		List<Breeze> breezes = breezesNear(ctx);
		if (!breezes.isEmpty()) {
			lastBreezeNear = ctx.tick(); // breezes here: fight them, whatever the spawners show
		}
		switch (v) {
			case LOW_HEALTH -> {
				retreat(ctx, breezes);
				return TaskStatus.RUNNING;
			}
			case NOT_ON_GROUND -> {
				// knocked back or jumping: no new actions until we land; if this lasts (water, ladder,
				// scaffolding) walk back to safe ground without fighting
				mode = "not on solid ground";
				if (ctx.tick() - offGroundSince > OFF_GROUND_RECOVER) {
					lowerShield(ctx);
					BlockPos cell = nearestSafeCell(p.position(), 64, null);
					if (cell != null) {
						pathTo(ctx, cell);
					}
				}
				return TaskStatus.RUNNING;
			}
			case NEAR_EDGE -> {
				leaveEdge(ctx);
				return TaskStatus.RUNNING;
			}
			default -> {
			}
		}

		Breeze target = pickTarget(ctx, breezes);
		if (target != null) {
			waitingCooldown = false;
			fight(ctx, target);
			return TaskStatus.RUNNING;
		}
		targetId = -1;
		lowerShield(ctx);
		if (loot(ctx)) {
			return TaskStatus.RUNNING;
		}
		TaskStatus st = handleSituation(ctx, cfg, limit - elapsed);
		if (st != null) {
			return st;
		}
		stand(ctx);
		return TaskStatus.RUNNING;
	}

	/** Spawner situation when no breeze is around and nothing to pick up; null = keep farming. */
	private TaskStatus handleSituation(BotContext ctx, BreezeConfig cfg, long ticksLeft) {
		long quiet = ctx.tick() - lastBreezeNear;
		if (situation != SpawnerStates.Situation.INACTIVE) {
			inactiveSince = -1;
		} else if (inactiveSince < 0) {
			inactiveSince = ctx.tick();
		}
		switch (situation) {
			case NO_SPAWNERS -> {
				if (distToSpot(ctx) <= 16 && EngagementPolicy.endForSpawners(situation, quiet, 0)) {
					beginFinish(ctx, false, "no trial spawner within " + SPAWNER_RADIUS + " blocks of the breeze spot"
							+ " and no breeze for " + quiet / 20 + " s");
				}
				return null;
			}
			case ONLY_OTHER_MOBS -> {
				if (EngagementPolicy.endForSpawners(situation, quiet, 0)) {
					beginFinish(ctx, false, "the trial spawners near the spot spawn " + otherMobs() + ", not breezes"
							+ ", and no breeze for " + quiet / 20 + " s");
				}
				return null;
			}
			case INACTIVE -> {
				if (EngagementPolicy.endForSpawners(situation, quiet, ctx.tick() - inactiveSince)) {
					beginFinish(ctx, false, "spawners inactive: no spawner is active and no breeze for " + quiet / 20
							+ " s (peaceful difficulty or mob spawning off?)");
				}
				return null;
			}
			case COOLDOWN -> {
				SpawnerStates.Estimate est = cooldownEstimate(ctx);
				EngagementPolicy.CooldownAction a = EngagementPolicy.onCooldown(cfg.waitForCooldown, est, ticksLeft);
				if (a == EngagementPolicy.CooldownAction.LEAVE) {
					BreezeEvents.log(BreezeEvents.Type.BREEZE_COOLDOWN, "remaining=" + est.describe().replace(' ', '_') + " action=leave");
					beginFinish(ctx, true, "all breeze spawners are on cooldown (" + est.describe() + " left"
							+ (cfg.waitForCooldown ? ", more than my time limit allows" : "; waitForCooldown is off") + ")");
					return null;
				}
				if (!waitingCooldown || ctx.tick() - lastCooldownReport >= COOLDOWN_REPORT) {
					waitingCooldown = true;
					lastCooldownReport = ctx.tick();
					BreezeEvents.log(BreezeEvents.Type.BREEZE_COOLDOWN, "remaining=" + est.describe().replace(' ', '_') + " action=wait");
					ctx.chat().reply(session.reply, "Breeze spawners on cooldown (" + est.describe() + " left), waiting. "
							+ session.summary() + ".");
				}
				lastProgress = ctx.tick();
				return null;
			}
			default -> {
				inactiveSince = -1;
				if (situation == SpawnerStates.Situation.ENGAGE || situation == SpawnerStates.Situation.REWARD) {
					waitingCooldown = false;
				}
				return null;
			}
		}
	}

	private SpawnerStates.Estimate cooldownEstimate(BotContext ctx) {
		List<SpawnerStates.Estimate> all = new ArrayList<>();
		for (Tracked t : spawners.values()) {
			if (t.phase() == SpawnerStates.Phase.COOLDOWN && t.mob() != SpawnerStates.Mob.OTHER) {
				all.add(SpawnerStates.remaining(ctx.tick(), t.since(), t.sawStart(), SpawnerStates.VANILLA_COOLDOWN_TICKS));
			}
		}
		return SpawnerStates.soonest(all);
	}

	private String otherMobs() {
		Set<String> ids = new java.util.TreeSet<>();
		for (Tracked t : spawners.values()) {
			if (t.mob() == SpawnerStates.Mob.OTHER) {
				ids.add(Ids.shortId(t.mobId()));
			}
		}
		return String.join(", ", ids);
	}

	private void updateSpawners(BotContext ctx, boolean first) {
		lastSpawnerScan = ctx.tick();
		List<BreezeWorld.SpawnerInfo> seen = BreezeWorld.spawners(ctx.level(), spot, SPAWNER_RADIUS);
		List<SpawnerStates.Entry> entries = new ArrayList<>();
		for (BreezeWorld.SpawnerInfo s : seen) {
			SpawnerStates.Phase ph = s.phase();
			SpawnerStates.Mob mob = SpawnerStates.mob(s.mobId());
			Tracked old = spawners.get(s.pos());
			Tracked now;
			if (old == null) {
				now = new Tracked(ph, mob, s.mobId(), ctx.tick(), false, s.ominous());
				BreezeEvents.log(BreezeEvents.Type.BREEZE_SPAWNER, "pos=" + s.pos().toShortString().replace(" ", "")
						+ " state=" + s.phaseName() + " mob=" + (s.mobId().isEmpty() ? "unknown" : s.mobId()) + " ominous=" + s.ominous());
			} else {
				SpawnerStates.Mob merged = SpawnerStates.merge(old.mob(), mob);
				String id = mob == SpawnerStates.Mob.UNKNOWN ? old.mobId() : s.mobId();
				boolean changed = old.phase() != ph;
				now = changed ? new Tracked(ph, merged, id, ctx.tick(), true, s.ominous())
						: new Tracked(ph, merged, id, old.since(), old.sawStart(), s.ominous());
				if (changed) {
					BreezeEvents.log(BreezeEvents.Type.BREEZE_SPAWNER, "pos=" + s.pos().toShortString().replace(" ", "")
							+ " state=" + s.phaseName() + " mob=" + (id.isEmpty() ? "unknown" : id));
				}
			}
			spawners.put(s.pos(), now);
			entries.add(new SpawnerStates.Entry(now.phase(), now.mob()));
		}
		situation = SpawnerStates.assess(entries);
		if (first && !seen.isEmpty()) {
			long breeze = spawners.values().stream().filter(t -> t.mob() == SpawnerStates.Mob.BREEZE).count();
			long other = spawners.values().stream().filter(t -> t.mob() == SpawnerStates.Mob.OTHER).count();
			ctx.chat().reply(session.reply, "At the breeze spot: " + seen.size() + " trial spawner(s) (" + breeze + " breeze, "
					+ other + " other, " + (seen.size() - breeze - other) + " unknown), " + safeCells.size() + " safe places to stand.");
		}
	}

	private List<Breeze> breezesNear(BotContext ctx) {
		LocalPlayer p = ctx.player();
		double maxFromSpot = SPAWNER_RADIUS + 8;
		List<Breeze> out = new ArrayList<>();
		for (Entity e : ctx.level().getEntities(p, p.getBoundingBox().inflate(FIGHT_RADIUS), x -> x instanceof Breeze && x.isAlive())) {
			if (e.distanceToSqr(p) <= FIGHT_RADIUS * FIGHT_RADIUS
					&& e.distanceToSqr(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5) <= maxFromSpot * maxFromSpot) {
				out.add((Breeze) e);
			}
		}
		return out;
	}

	private Breeze pickTarget(BotContext ctx, List<Breeze> breezes) {
		List<BreezeTargeting.Candidate> cands = new ArrayList<>(breezes.size());
		for (Breeze b : breezes) {
			cands.add(new BreezeTargeting.Candidate(b.getId(), true, b.isAlive(), b.onGround(), b.distanceToSqr(ctx.player())));
		}
		int id = BreezeTargeting.select(cands, FIGHT_RADIUS);
		for (Breeze b : breezes) {
			if (b.getId() == id) {
				if (id != targetId) {
					targetId = id;
					BreezeEvents.log(BreezeEvents.Type.BREEZE_ENGAGE, "id=" + id + " hp=" + Math.round(b.getHealth())
							+ " dist=" + Math.round(Math.sqrt(b.distanceToSqr(ctx.player()))));
				}
				return b;
			}
		}
		return null;
	}

	private void fight(BotContext ctx, Breeze t) {
		LocalPlayer p = ctx.player();
		int slot = weaponSlot(ctx, t);
		if (slot >= 0 && p.getInventory().getSelectedSlot() != slot) {
			InventoryUtil.select(ctx.mc(), p, slot); // switching resets the attack cooldown: done early
		}
		ItemStack held = p.getMainHandItem();
		boolean weaponOk = slot >= 0 && p.getInventory().getSelectedSlot() == slot && ToolGuard.usable(held, ctx.cfg().toolLimits());
		boolean inReach = p.isWithinEntityInteractionRange(t, 0.0) && p.hasLineOfSight(t);
		double dist = Math.sqrt(t.distanceToSqr(p));

		if (inReach) {
			if (BaritoneBridge.isPathing()) {
				BaritoneBridge.cancelAll();
				goalCell = null;
			}
			aim(ctx, t);
			boolean ready = p.getAttackStrengthScale(0.5f) >= MIN_ATTACK_STRENGTH;
			boolean aimed = ctx.tick() > aimSince; // rotation reaches the server with the next movement packet
			if (!weaponOk) {
				mode = "no usable weapon in hand";
				raiseShield(ctx);
				return;
			}
			if (ready && shieldUp) {
				lowerShield(ctx); // attack next tick: never swing while the shield is raised
				mode = "lowering shield";
				return;
			}
			if (ready && aimed) {
				attack(ctx, t, held);
			} else if (!ready) {
				raiseShield(ctx);
				mode = "blocking, waiting for full attack strength";
			}
			return;
		}
		lastAimTick = -10; // must re-aim (and wait a tick) after walking
		if (t.onGround()) {
			BlockPos cell = nearestSafeCell(t.position(), APPROACH_CELL_DIST, null);
			if (cell != null) {
				mode = "approaching landed breeze (" + Math.round(dist) + " blocks)";
				pathTo(ctx, cell);
			} else {
				mode = "breeze is not reachable from safe ground";
				holdPosition(ctx);
			}
		} else {
			mode = "waiting for the breeze to land (" + Math.round(dist) + " blocks)";
			if (!BaritoneBridge.isPathing()) {
				aim(ctx, t);
			}
		}
		// Block wind charges only while the breeze is charging or firing one: blocking slows walking to a crawl.
		if (dist <= FIGHT_RADIUS && charging(t) && p.hasLineOfSight(t)) {
			raiseShield(ctx);
		} else {
			lowerShield(ctx);
		}
	}

	/** The breeze is inhaling for, or shooting, a wind charge (synced pose). */
	static boolean charging(Breeze b) {
		Pose pose = b.getPose();
		return pose == Pose.INHALING || pose == Pose.SHOOTING;
	}

	private void aim(BotContext ctx, Entity t) {
		Look.at(ctx.player(), new Vec3(t.getX(), t.getY() + t.getBbHeight() * 0.5, t.getZ()));
		if (lastAimTick != ctx.tick() - 1 && lastAimTick != ctx.tick()) {
			aimSince = ctx.tick();
		}
		lastAimTick = ctx.tick();
	}

	private void attack(BotContext ctx, Breeze t, ItemStack weapon) {
		LocalPlayer p = ctx.player();
		mode = "fighting breeze";
		ctx.mc().gameMode.attack(p, t);
		p.swing(InteractionHand.MAIN_HAND, weapon.getAttackAnimation(), false);
		p.connection.send(ServerboundPunchPacket.INSTANCE);
		ctx.bot().stats().attacks++;
		hit.put(t.getId(), t);
		lastProgress = ctx.tick();
		Log.event(Events.Type.ATTACKED, "minecraft:breeze id=" + t.getId() + " hp=" + Math.round(t.getHealth())
				+ " weapon=" + (weapon.isEmpty() ? "hand" : Ids.shortId(Ids.of(weapon))));
	}

	private void trackKills(BotContext ctx) {
		if (hit.isEmpty()) {
			return;
		}
		var it = hit.entrySet().iterator();
		while (it.hasNext()) {
			Entity e = it.next().getValue();
			if (e instanceof Breeze b && (b.isDeadOrDying() || b.getHealth() <= 0)) {
				session.kills++;
				lastProgress = ctx.tick();
				BreezeEvents.log(BreezeEvents.Type.BREEZE_KILLED, "id=" + b.getId() + " kills=" + session.kills);
				it.remove();
			} else if (e.isRemoved() || e.distanceToSqr(ctx.player()) > 48 * 48) {
				it.remove();
			}
		}
	}

	private void retreat(BotContext ctx, List<Breeze> breezes) {
		lowerShield(ctx);
		targetId = -1;
		if (!lowReported) {
			lowReported = true;
			BreezeEvents.log(BreezeEvents.Type.BREEZE_RETREAT, "hp=" + Math.round(ctx.player().getHealth()));
			ctx.chat().reply(session.reply, "Breeze: health " + Math.round(ctx.player().getHealth()) + " below "
					+ ctx.cfg().breeze.minHealthToEngage + ", backing off until healed.");
		}
		mode = "backing off to heal";
		if (breezes.isEmpty()) {
			holdPosition(ctx);
			return;
		}
		if (ctx.tick() - lastPath >= 40) {
			// back off only onto safe ground (knockback near a ledge can kill); no safe cell farther away: stay
			BlockPos cell = retreatCell(ctx, breezes.stream().map(Entity::blockPosition).toList());
			if (cell != null) {
				pathTo(ctx, cell);
			} else {
				lastPath = ctx.tick();
				holdPosition(ctx);
				raiseShield(ctx);
			}
		}
	}

	/**
	 * For a retreat in the breeze area (this task's own and FleeModule's): the safe cell within 16 blocks
	 * of the bot farthest from the nearest threat (at least 2 blocks better than here), re-checked now;
	 * null = stay where it is.
	 */
	@Override
	public BlockPos retreatCell(BotContext ctx, List<BlockPos> threats) {
		if (threats.isEmpty() || safeCells.isEmpty()) {
			return null;
		}
		BlockPos me = ctx.player().blockPosition();
		List<int[]> cells = new ArrayList<>(safeCells.size());
		for (BlockPos c : safeCells) {
			cells.add(new int[] {c.getX(), c.getY(), c.getZ()});
		}
		List<int[]> th = threats.stream().map(t -> new int[] {t.getX(), t.getY(), t.getZ()}).toList();
		for (int attempt = 0; attempt < 8; attempt++) {
			int i = SafeRetreat.choose(cells, new int[] {me.getX(), me.getY(), me.getZ()}, th, 16, 2);
			if (i < 0) {
				return null;
			}
			int[] c = cells.get(i);
			if (DropEdge.safeCell(BreezeWorld.grid(ctx.level()), c[0], c[1], c[2])) {
				return new BlockPos(c[0], c[1], c[2]);
			}
			safeCells.remove(new BlockPos(c[0], c[1], c[2]));
			cells.remove(i);
		}
		return null;
	}

	private void leaveEdge(BotContext ctx) {
		lowerShield(ctx);
		targetId = -1;
		if (!edgeReported) {
			edgeReported = true;
			BreezeEvents.log(BreezeEvents.Type.BREEZE_EDGE, "pos=" + ctx.player().blockPosition().toShortString().replace(" ", ""));
		}
		mode = "moving away from a drop";
		BlockPos cell = nearestSafeCell(ctx.player().position(), 12, null);
		if (cell == null) {
			cell = nearestSafeCell(ctx.player().position(), 64, null);
		}
		if (cell != null) {
			pathTo(ctx, cell);
		}
	}

	/** Picks up breeze rods and trial keys from safe ground. True while doing so. */
	private boolean loot(BotContext ctx) {
		LocalPlayer p = ctx.player();
		lootIgnored.values().removeIf(until -> until < ctx.tick());
		ItemEntity best = null;
		double bestD = Double.MAX_VALUE;
		double maxFromSpot = SPAWNER_RADIUS + 4;
		for (Entity e : ctx.level().getEntities(p, p.getBoundingBox().inflate(LOOT_RADIUS),
				x -> x instanceof ItemEntity ie && x.isAlive() && wanted(Ids.of(ie.getItem())))) {
			if (lootIgnored.containsKey(e.getId())
					|| e.distanceToSqr(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5) > maxFromSpot * maxFromSpot) {
				continue;
			}
			double d = e.distanceToSqr(p);
			if (d < bestD) {
				bestD = d;
				best = (ItemEntity) e;
			}
		}
		if (best == null) {
			lootId = -1;
			return false;
		}
		if (best.getId() != lootId) {
			lootId = best.getId();
			lootSince = ctx.tick();
		} else if (ctx.tick() - lootSince > LOOT_TIMEOUT) {
			lootIgnored.put(lootId, ctx.tick() + LOOT_IGNORE);
			Log.info("breeze: cannot reach " + Ids.of(best.getItem()) + " id=" + lootId + ", ignoring it for a while");
			lootId = -1;
			return false;
		}
		BlockPos cell = nearestSafeCell(best.position(), 1.5, null);
		if (cell == null) {
			lootIgnored.put(best.getId(), ctx.tick() + LOOT_IGNORE);
			Log.info("breeze: " + Ids.of(best.getItem()) + " lies where it is not safe to stand, leaving it");
			lootId = -1;
			return false;
		}
		mode = "picking up " + Ids.shortId(Ids.of(best.getItem()));
		pathTo(ctx, cell);
		return true;
	}

	static boolean wanted(String id) {
		return ROD.equals(id) || KEYS.contains(id);
	}

	/** Stands on safe ground within activation range of a breeze (or unknown) spawner. */
	private void stand(BotContext ctx) {
		BlockPos sp = nearestRelevantSpawner(ctx);
		BlockPos cell = null;
		if (sp != null) {
			cell = standCell(ctx, sp);
		}
		if (cell == null) {
			cell = nearestSafeCell(Vec3.atBottomCenterOf(spot), 64, null);
		}
		if (cell == null) {
			holdPosition(ctx);
			return;
		}
		Vec3 c = Vec3.atBottomCenterOf(cell);
		if (ctx.player().position().distanceToSqr(c) <= 1.0) {
			mode = waitingCooldown ? "waiting for the spawner cooldown" : "waiting for breezes";
			holdPosition(ctx);
			return;
		}
		mode = "moving into spawner range";
		pathTo(ctx, cell);
	}

	private BlockPos nearestRelevantSpawner(BotContext ctx) {
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		boolean bestFightable = false;
		for (Map.Entry<BlockPos, Tracked> e : spawners.entrySet()) {
			Tracked t = e.getValue();
			if (t.mob() == SpawnerStates.Mob.OTHER) {
				continue;
			}
			boolean f = t.phase().fightable();
			double d = Vec3.atCenterOf(e.getKey()).distanceToSqr(ctx.player().position());
			if (best == null || f && !bestFightable || f == bestFightable && d < bestD) {
				best = e.getKey();
				bestD = d;
				bestFightable = f;
			}
		}
		return best;
	}

	/** Nearest safe cell (to the bot) 3-9 blocks horizontally from the spawner, away from other-mob spawners. */
	private BlockPos standCell(BotContext ctx, BlockPos spawner) {
		Vec3 me = ctx.player().position();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		for (BlockPos c : safeCells) {
			double dx = c.getX() - spawner.getX();
			double dz = c.getZ() - spawner.getZ();
			double h2 = dx * dx + dz * dz;
			if (h2 < STAND_MIN * STAND_MIN || h2 > STAND_MAX * STAND_MAX || Math.abs(c.getY() - spawner.getY()) > 4
					|| nearOtherSpawner(c)) {
				continue;
			}
			double d = Vec3.atBottomCenterOf(c).distanceToSqr(me);
			if (d < bestD) {
				bestD = d;
				best = c;
			}
		}
		return best;
	}

	private boolean nearOtherSpawner(BlockPos c) {
		for (Map.Entry<BlockPos, Tracked> e : spawners.entrySet()) {
			if (e.getValue().mob() == SpawnerStates.Mob.OTHER && e.getKey().distSqr(c) <= OTHER_SPAWNER_AVOID * OTHER_SPAWNER_AVOID) {
				return true;
			}
		}
		return false;
	}

	/** Nearest known safe cell within {@code maxDist} of {@code near} (still safe right now), or null. */
	private BlockPos nearestSafeCell(Vec3 near, double maxDist, BlockPos exclude) {
		BlockPos best = null;
		double bestD = maxDist * maxDist;
		for (BlockPos c : safeCells) {
			if (c.equals(exclude)) {
				continue;
			}
			double d = Vec3.atBottomCenterOf(c).distanceToSqr(near);
			if (d <= bestD) {
				bestD = d;
				best = c;
			}
		}
		return best;
	}

	// ------------------------------------------------------------------ for DefendModule (integration)

	/** Breezes are fought by this task only; DefendModule leaves them alone while it runs. */
	public static boolean isBreeze(Entity e) {
		return e instanceof Breeze;
	}

	@Override
	public boolean defendIgnores(BotContext ctx, net.minecraft.world.entity.LivingEntity e) {
		return isBreeze(e); // the task fights breezes itself (from safe ground only)
	}

	@Override
	public BlockPos approachCell(BotContext ctx, Vec3 target) {
		return safeCellNear(ctx, target, 2.5);
	}

	@Override
	public BlockPos evadeCell(BotContext ctx, BlockPos creeper) {
		return safeCellAwayFrom(ctx, creeper, 6);
	}

	@Override
	public boolean mayRunAway() {
		return true; // an explosion is worse than a ledge
	}

	/** Distance from the spot within which the defence may only walk to this task's safe cells. */
	private static final double DEFEND_CONSTRAINT_RADIUS = SPAWNER_RADIUS + SCAN_XZ;

	/**
	 * True while the bot is in the breeze area (ledges, knockback): other modules may then only walk to
	 * {@link #safeCellNear} / {@link #safeCellAwayFrom} cells, or stay where they are.
	 */
	@Override
	public boolean constrainsMovement(BotContext ctx) {
		// only once the area is scanned and the bot farms it: while travelling, scanning or finishing the
		// safe-cell list is empty or partial and other modules must move normally (creepers, zombies)
		return phase == Phase.FARM && !safeCells.isEmpty() && spot != null && distToSpot(ctx) <= DEFEND_CONSTRAINT_RADIUS;
	}

	/** A safe cell (re-checked now) within {@code maxDist} of {@code near}; null if none is known. */
	public BlockPos safeCellNear(BotContext ctx, Vec3 near, double maxDist) {
		for (int i = 0; i < 8; i++) {
			BlockPos c = nearestSafeCell(near, maxDist, null);
			if (c == null) {
				return null;
			}
			if (DropEdge.safeCell(BreezeWorld.grid(ctx.level()), c.getX(), c.getY(), c.getZ())) {
				return c;
			}
			safeCells.remove(c);
		}
		return null;
	}

	/** The safe cell within 10 blocks of the bot farthest from {@code from} (at least {@code minDist}); or null. */
	public BlockPos safeCellAwayFrom(BotContext ctx, BlockPos from, double minDist) {
		Vec3 me = ctx.player().position();
		BlockPos best = null;
		double bestD = minDist * minDist;
		for (BlockPos c : safeCells) {
			if (Vec3.atBottomCenterOf(c).distanceToSqr(me) > 100) {
				continue;
			}
			double d = c.distSqr(from);
			if (d >= bestD && DropEdge.safeCell(BreezeWorld.grid(ctx.level()), c.getX(), c.getY(), c.getZ())) {
				bestD = d;
				best = c;
			}
		}
		return best;
	}

	private void pathTo(BotContext ctx, BlockPos cell) {
		if (cell.equals(goalCell) && (BaritoneBridge.isPathing() || BaritoneBridge.isGoalActive()) && ctx.tick() - lastPath < 100) {
			return;
		}
		if (ctx.tick() - lastPath < REPATH) {
			return;
		}
		// the world may have changed since the scan: re-check the cell before walking there
		if (!DropEdge.safeCell(BreezeWorld.grid(ctx.level()), cell.getX(), cell.getY(), cell.getZ())) {
			safeCells.remove(cell);
			return;
		}
		lastPath = ctx.tick();
		goalCell = cell;
		BaritoneBridge.goTo(cell);
	}

	private void holdPosition(BotContext ctx) {
		if (goalCell != null || BaritoneBridge.isPathing()) {
			BaritoneBridge.cancelAll();
			goalCell = null;
		}
	}

	// ------------------------------------------------------------------ shield

	private void raiseShield(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (shieldUp || p.getOffhandItem().getItem() != Items.SHIELD || !ToolGuard.usable(p.getOffhandItem(), ctx.cfg().toolLimits())
				|| p.isUsingItem()) {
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

	// ------------------------------------------------------------------ inventory

	private void countInventory(BotContext ctx) {
		LocalPlayer p = ctx.player();
		int rods = 0;
		int keys = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			String id = s.isEmpty() ? "" : Ids.of(s);
			if (ROD.equals(id)) {
				rods += s.getCount();
			} else if (KEYS.contains(id)) {
				keys += s.getCount();
			}
		}
		ItemStack off = InventoryUtil.get(p, InventoryUtil.OFFHAND_INDEX);
		if (!off.isEmpty() && ROD.equals(Ids.of(off))) {
			rods += off.getCount();
		}
		if (lastRods >= 0 && rods > lastRods) {
			session.rods += rods - lastRods;
			lastProgress = ctx.tick();
			BreezeEvents.log(BreezeEvents.Type.BREEZE_LOOT, "item=breeze_rod count=" + (rods - lastRods) + " total=" + session.rods);
		}
		if (lastKeys >= 0 && keys > lastKeys) {
			session.keys += keys - lastKeys;
			lastProgress = ctx.tick();
			BreezeEvents.log(BreezeEvents.Type.BREEZE_LOOT, "item=trial_key count=" + (keys - lastKeys) + " total=" + session.keys);
		}
		// decreases (auto deposit) only move the baseline
		lastRods = rods;
		lastKeys = keys;
	}

	// ------------------------------------------------------------------ finish

	private void beginFinish(BotContext ctx, boolean ok, String why) {
		if (phase.ordinal() >= Phase.FINISH_DEPOSIT.ordinal()) {
			return;
		}
		lowerShield(ctx);
		BaritoneBridge.cancelAll();
		goalCell = null;
		finishOk = ok;
		finishMessage = why + " - " + session.summary();
		BreezeEvents.log(BreezeEvents.Type.BREEZE_DONE, "ok=" + ok + " rods=" + session.rods + " keys=" + session.keys
				+ " kills=" + session.kills + " deaths=" + session.deaths + " reason=" + why.replace(' ', '_'));
		Home h = ctx.cfg().home;
		boolean homeHere = h != null && ctx.inHomeDimension();
		if (homeHere) {
			ctx.chat().reply(session.reply, "Breeze: " + why + ". Going home"
					+ (ctx.cfg().breeze.depositAtEnd ? " to deposit." : "."));
			phase = Phase.FINISH_HOME;
			finishIssued = ctx.tick();
			BaritoneBridge.goNear(new BlockPos(h.x(), h.y(), h.z()), 1);
		} else {
			end(ok, finishMessage + (h == null ? " (no home set)" : " (home is in another dimension)"));
		}
		mode = "finishing";
	}

	/** The run ended only because no usable weapon is left (craft.autoReplace may craft one). */
	private boolean noWeaponEnd;

	private void end(boolean ok, String msg) {
		phase = Phase.END;
		endStatus = ok ? TaskStatus.done(msg)
				: noWeaponEnd ? TaskStatus.failedNoTool(msg, "sword", ItemRanks.TIER_STONE) : TaskStatus.failed(msg);
	}

	private TaskStatus finishDeposit(BotContext ctx) {
		TaskStatus st = deposit.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			mode = "deposit: " + deposit.describe();
			return TaskStatus.RUNNING;
		}
		if (st.state() == TaskStatus.State.DONE) {
			Log.event(Events.Type.DEPOSITED, "items=" + deposit.deposited() + " containers=" + deposit.chestsUsed());
			ctx.bot().stats().deposits++;
			end(finishOk, finishMessage + "; deposited " + deposit.deposited() + " items");
		} else {
			end(finishOk, finishMessage + "; deposit failed: " + st.message());
		}
		deposit.abort(ctx);
		return endStatus;
	}

	private TaskStatus finishHome(BotContext ctx) {
		Home h = ctx.cfg().home;
		if (h == null || !ctx.inHomeDimension()) {
			end(finishOk, finishMessage);
			return endStatus;
		}
		BlockPos home = new BlockPos(h.x(), h.y(), h.z());
		if (ctx.player().position().distanceToSqr(Vec3.atBottomCenterOf(home)) <= 2.5 * 2.5) {
			BaritoneBridge.cancelAll();
			if (ctx.cfg().breeze.depositAtEnd && DepositProcess.hasDepositable(ctx)) {
				deposit = new DepositProcess(); // walks the last steps itself, then fills the chests
				phase = Phase.FINISH_DEPOSIT;
				mode = "depositing";
				return TaskStatus.RUNNING;
			}
			end(finishOk, finishMessage + "; I am home");
			return endStatus;
		}
		if (ctx.tick() - finishIssued > TRAVEL_RETRY_TICKS && !BaritoneBridge.isGoalActive()) {
			if (++finishRetries > MAX_TRAVEL_RETRIES) {
				end(finishOk, finishMessage + "; cannot find a path home");
				return endStatus;
			}
			finishIssued = ctx.tick();
			BaritoneBridge.goNear(home, 1);
		}
		mode = "going home";
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ suspend / resume / stop

	@Override
	protected void onSuspend(BotContext ctx) {
		lowerShield(ctx);
		BaritoneBridge.cancelAll();
		goalCell = null;
		lastAimTick = -10;
		if (deposit != null) {
			deposit.interrupt(ctx);
		}
	}

	@Override
	protected void onResume(BotContext ctx) {
		lastPath = -1000;
		lastEdgeCheck = -100;
		switch (phase) {
			case TRAVEL -> issueTravel(ctx);
			case SCAN, FARM -> {
				if (distToSpot(ctx) > 32) {
					// flee or an auto deposit took us away: walk back
					phase = Phase.TRAVEL;
					retries = 0;
					travelDeadline = ctx.tick() + Math.max(ctx.cfg().taskStallSeconds,
							BreezeTargeting.etaSeconds(distToSpot(ctx)) * 3 + 120) * 20L;
					issueTravel(ctx);
				}
			}
			case FINISH_HOME -> {
				Home h = ctx.cfg().home;
				if (h != null) {
					finishIssued = ctx.tick();
					BaritoneBridge.goNear(new BlockPos(h.x(), h.y(), h.z()), 1);
				}
			}
			default -> {
			}
		}
	}

	@Override
	public void stop(BotContext ctx) {
		lowerShield(ctx);
		BaritoneBridge.cancelAll();
		if (deposit != null) {
			deposit.abort(ctx);
		}
		LocalPlayer p = ctx.player();
		if (p.isDeadOrDying() || p.getHealth() <= 0) {
			// a run that was already finishing (going home / depositing / ended) is not restarted
			boolean finishing = phase.ordinal() >= Phase.FINISH_DEPOSIT.ordinal();
			BreezeCommands.onDied(ctx, session, p.blockPosition(), !finishing);
		} else if (endStatus != null && endStatus.noTool()) {
			BreezeCommands.rememberForReplacement(session); // auto-replace re-runs with the same counters
		}
	}

	@Override
	public String progress() {
		return session.rods + "/" + session.target + " rods, " + session.kills + " kills"
				+ (session.deaths > 0 ? ", " + session.deaths + " deaths" : "") + " - " + mode;
	}

	static String formatDuration(long seconds) {
		if (seconds < 90) {
			return seconds + " s";
		}
		return String.format(Locale.ROOT, "%d min", (seconds + 30) / 60);
	}
}
