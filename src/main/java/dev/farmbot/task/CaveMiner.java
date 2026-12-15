package dev.farmbot.task;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.CavePlanner;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.HomeZone;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.OreTable;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.ToolGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Cave mode for ore mining: finds underground air in the ore's Y band (best Y +- 16) within
 * {@code caveSearchRadius} of the start (loaded chunks only, spread over ticks), clusters it into cave
 * regions ({@link CavePlanner}), walks to the nearest unvisited region and breaks ores there that are
 * exposed (a face touches air or water). Never touches ores next to lava or inside the home zone.
 */
final class CaveMiner {
	enum Result { RUNNING, EXHAUSTED, TIMEOUT }

	private enum Phase { SCAN, CHOOSE, GOTO, SEARCH, APPROACH, AIM, BREAK, PICKUP }

	private static final int READS_PER_TICK = 6000;
	private static final int STEP = 2;
	private static final int SEARCH_RADIUS = 8;
	private static final int GOTO_TIMEOUT = 20 * 60;
	private static final int BREAK_TIMEOUT = 20 * 20;
	private static final int PICKUP_TICKS = 40;
	/** Ticks to wait for the drop entity to appear after the ore broke. */
	private static final int PICKUP_WAIT = 15;
	private boolean pickupRetried;

	private final Set<Block> targets;
	private final OreTable.Layer layer;
	private final int bestY;
	private final int requiredTier;
	private Phase phase = Phase.SCAN;
	private long phaseStart;
	private long started = -1;
	private boolean goalIssued;
	// scan state
	private BlockPos scanOrigin;
	private int[] band;
	private long cursor;
	private final List<int[]> samples = new ArrayList<>();
	private List<CavePlanner.Region> regions = List.of();
	private final Set<Long> visited = new HashSet<>();
	private boolean rescanned;
	private CavePlanner.Region region;
	private final List<BlockPos> ores = new ArrayList<>();
	private BlockPos ore;
	private Direction face = Direction.UP;
	private int found;
	private final Set<BlockPos> reported = new HashSet<>();
	private int broken;

	CaveMiner(Set<Block> targets, OreTable.Layer layer, int bestY, int requiredTier) {
		this.targets = targets;
		this.layer = layer;
		this.bestY = bestY;
		this.requiredTier = requiredTier;
	}

	boolean anyRegion() {
		return !regions.isEmpty();
	}

	boolean scanned() {
		return phase != Phase.SCAN;
	}

	String describe() {
		return "caves: " + visited.size() + " region(s) visited of " + regions.size() + ", " + found + " exposed ore(s) found, "
				+ broken + " mined" + (region == null ? "" : ", current region at Y " + region.y());
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		goalIssued = false;
		aimedTick = -1;
	}

	private long aimedTick = -1;

	/** Called after an interruption (suspend/resume): re-path from the current state. */
	void resume(BotContext ctx) {
		if (phase == Phase.GOTO || phase == Phase.APPROACH || phase == Phase.AIM || phase == Phase.BREAK || phase == Phase.PICKUP) {
			phase(ctx, region == null ? Phase.CHOOSE : Phase.SEARCH);
		}
	}

	Result tick(BotContext ctx) {
		if (started < 0) {
			started = ctx.tick();
		}
		if (ctx.tick() - started > ctx.cfg().caveExploreSeconds * 20L) {
			return Result.TIMEOUT;
		}
		var p = ctx.player();
		switch (phase) {
			case SCAN -> {
				if (scanStep(ctx)) {
					regions = CavePlanner.cluster(samples);
					samples.clear();
					Log.info("caves: " + regions.size() + " cave region(s) in Y " + band[0] + ".." + band[1]
							+ " within " + ctx.cfg().caveSearchRadius + " blocks");
					phase(ctx, Phase.CHOOSE);
				}
			}
			case CHOOSE -> {
				BlockPos me = p.blockPosition();
				region = CavePlanner.choose(regions, visited, me.getX(), me.getY(), me.getZ(), bestY);
				if (region == null) {
					if (!rescanned) {
						rescanned = true; // the bot moved: chunks further away may be loaded now
						cursor = 0;
						scanOrigin = null;
						phase(ctx, Phase.SCAN);
						return Result.RUNNING;
					}
					return Result.EXHAUSTED;
				}
				Log.event(Events.Type.CAVE_REGION, "y=" + region.y() + " size=" + region.samples() + " at=" + region.x() + ","
						+ region.y() + "," + region.z());
				phase(ctx, Phase.GOTO);
			}
			case GOTO -> {
				BlockPos c = new BlockPos(region.x(), region.y(), region.z());
				if (p.blockPosition().closerThan(c, 6)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.SEARCH);
				} else if (!goalIssued) {
					goalIssued = BaritoneBridge.goNear(c, 2);
				} else if (ctx.tick() - phaseStart > GOTO_TIMEOUT || ctx.tick() - phaseStart > 60 && !BaritoneBridge.isGoalActive()) {
					if (!p.blockPosition().closerThan(c, 10)) {
						visited.add(region.key()); // unreachable
						phase(ctx, Phase.CHOOSE);
					} else {
						phase(ctx, Phase.SEARCH);
					}
				}
			}
			case SEARCH -> {
				findExposed(ctx);
				if (ores.isEmpty()) {
					visited.add(region.key());
					region = null;
					phase(ctx, Phase.CHOOSE);
				} else {
					ore = ores.remove(0);
					phase(ctx, Phase.APPROACH);
				}
			}
			case APPROACH -> {
				if (!targets.contains(ctx.level().getBlockState(ore).getBlock())) {
					phase(ctx, Phase.SEARCH);
				} else if (p.isWithinBlockInteractionRange(ore, -0.5)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.AIM);
				} else if (!goalIssued) {
					goalIssued = BaritoneBridge.goAdjacent(ore);
				} else if (ctx.tick() - phaseStart > GOTO_TIMEOUT || ctx.tick() - phaseStart > 60 && !BaritoneBridge.isGoalActive()) {
					phase(ctx, Phase.SEARCH);
				}
			}
			case AIM -> {
				if (!selectPickaxe(ctx)) {
					return Result.EXHAUSTED; // MineTask's tool check reports the missing pickaxe
				}
				Vec3 c = Vec3.atCenterOf(ore);
				face = Direction.getApproximateNearest(p.getEyePosition().subtract(c));
				Look.at(p, c);
				if (aimedTick < 0) {
					aimedTick = ctx.tick(); // break on a later tick, after the rotation reached the server
				} else if (ctx.tick() > aimedTick) {
					ctx.mc().gameMode.startDestroyBlock(ore, face);
					phase(ctx, Phase.BREAK);
				}
			}
			case BREAK -> {
				BlockState s = ctx.level().getBlockState(ore);
				if (!targets.contains(s.getBlock())) {
					broken++;
					phase(ctx, Phase.PICKUP);
				} else if (ctx.tick() - phaseStart > BREAK_TIMEOUT || !p.isWithinBlockInteractionRange(ore, 0.0)) {
					ctx.mc().gameMode.stopDestroyBlock();
					phase(ctx, Phase.SEARCH);
				} else {
					Look.at(p, Vec3.atCenterOf(ore));
					ctx.mc().gameMode.continueDestroyBlock(ore, face);
				}
			}
			case PICKUP -> {
				AABB box = new AABB(ore).inflate(3);
				var items = ctx.level().getEntities(p, box, e -> e instanceof ItemEntity && e.isAlive());
				long age = ctx.tick() - phaseStart;
				if (items.isEmpty() && age < PICKUP_WAIT) {
					// the drop entity reaches the client a few ticks after the block broke: wait for it
				} else if (items.isEmpty()) {
					pickupRetried = false;
					phase(ctx, Phase.SEARCH);
				} else if (age > PICKUP_TICKS * 3) {
					if (!pickupRetried) {
						pickupRetried = true; // one more try (e.g. the drop bounced away)
						phaseStart = ctx.tick();
						goalIssued = false;
					} else {
						pickupRetried = false;
						phase(ctx, Phase.SEARCH);
					}
				} else if (!goalIssued || ctx.tick() % 20 == 0) {
					goalIssued = BaritoneBridge.goNear(items.get(0).blockPosition(), 0);
				}
			}
		}
		return Result.RUNNING;
	}

	/** Samples every STEP-th block of the band; returns true when the scan finished. */
	private boolean scanStep(BotContext ctx) {
		if (scanOrigin == null) {
			scanOrigin = ctx.player().blockPosition();
			band = CavePlanner.band(layer, bestY);
			cursor = 0;
			samples.clear();
		}
		int r = ctx.cfg().caveSearchRadius;
		int side = 2 * r / STEP + 1;
		int height = (band[1] - band[0]) / STEP + 1;
		long total = (long) side * side * height;
		var m = new BlockPos.MutableBlockPos();
		int reads = 0;
		while (cursor < total && reads < READS_PER_TICK) {
			long i = cursor++;
			int x = scanOrigin.getX() - r + (int) (i % side) * STEP;
			int z = scanOrigin.getZ() - r + (int) ((i / side) % side) * STEP;
			int y = band[0] + (int) (i / ((long) side * side)) * STEP;
			m.set(x, y, z);
			reads++;
			if (!ctx.level().hasChunk(x >> 4, z >> 4)) {
				continue; // unloaded chunks read as air on the client
			}
			if (y >= ctx.level().getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1) {
				continue; // open to the sky: not a cave
			}
			BlockState s = ctx.level().getBlockState(m);
			if (s.isAir()) {
				samples.add(new int[] {x, y, z});
			}
		}
		return cursor >= total;
	}

	private void findExposed(BotContext ctx) {
		ores.clear();
		BlockPos me = ctx.player().blockPosition();
		Home h = ctx.cfg().home;
		var m = new BlockPos.MutableBlockPos();
		for (BlockPos p : BlockPos.betweenClosed(me.offset(-SEARCH_RADIUS, -SEARCH_RADIUS, -SEARCH_RADIUS),
				me.offset(SEARCH_RADIUS, SEARCH_RADIUS, SEARCH_RADIUS))) {
			if (!targets.contains(ctx.level().getBlockState(p).getBlock())) {
				continue;
			}
			if (h != null && ctx.inHomeDimension() && HomeZone.contains(h.x(), h.y(), h.z(), ctx.cfg().depositRadius, p.getX(), p.getY(), p.getZ())) {
				continue;
			}
			boolean exposed = false;
			boolean lava = false;
			for (Direction d : Direction.values()) {
				m.setWithOffset(p, d);
				BlockState n = ctx.level().getBlockState(m);
				if (n.getBlock() == Blocks.LAVA) {
					lava = true;
				}
				if (n.isAir() || n.getBlock() == Blocks.WATER) {
					exposed = true;
				}
			}
			if (exposed && !lava) {
				BlockPos pos = p.immutable();
				ores.add(pos);
				if (!reported.add(pos)) {
					continue;
				}
				found++;
				Log.event(Events.Type.ORE_FOUND, layer.ore() + " exposed=true at " + pos.getX() + "," + pos.getY() + "," + pos.getZ());
			}
		}
		ores.sort(Comparator.comparingDouble(o -> o.distSqr(me)));
	}

	/** Skip Silk Touch pickaxes (set by xp ore mining). */
	boolean excludeSilkTouch;

	/** Best usable pickaxe of the required tier into the hand (per-tool durability rule). */
	private boolean selectPickaxe(BotContext ctx) {
		int best = -1;
		int bestTier = Math.max(1, requiredTier) - 1;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			int tier = s.isEmpty() ? 0 : ItemRanks.pickaxeTier(Ids.of(s));
			if (tier > bestTier && ToolGuard.usable(s, ctx.cfg().toolLimits()) && !(excludeSilkTouch && ToolGuard.hasSilkTouch(s))) {
				best = i;
				bestTier = tier;
			}
		}
		return best >= 0 && InventoryUtil.select(ctx.mc(), ctx.player(), best) >= 0;
	}

	void stop(BotContext ctx) {
		if (phase == Phase.BREAK && ctx.mc().gameMode != null) {
			ctx.mc().gameMode.stopDestroyBlock();
		}
		BaritoneBridge.cancelAll();
	}
}
