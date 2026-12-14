package dev.farmbot.task;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.HomeZone;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.ToolGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Breaks cobwebs found by a direct scan of the loaded world around the bot (Baritone's cache does not
 * necessarily index cobwebs): walk next to each, hold shears (drop: cobweb) or else a sword (drop:
 * string), both only while above their durability threshold, break it and pick up the drop. The scan is
 * spread over ticks, skips the home zone and webs that proved unreachable or unbreakable.
 */
final class WebBreaker {
	enum Result { RUNNING, NONE_LEFT, NO_TOOL }

	private enum Phase { SCAN, NEXT, APPROACH, AIM, BREAK, PICKUP }

	static final int SCAN_H = 24;
	static final int SCAN_V = 12;
	/** Columns (x, z) per tick; each column reads 2 * SCAN_V + 1 blocks. */
	private static final int COLUMNS_PER_TICK = 160;
	private static final int APPROACH_TIMEOUT = 20 * 30;
	private static final int BREAK_TIMEOUT = 20 * 10;
	private static final int SELECT_TIMEOUT = 40;

	private final List<BlockPos> webs = new ArrayList<>();
	private final List<BlockPos> scanFound = new ArrayList<>();
	/** Unreachable / unbreakable webs: never chosen again during this task. */
	private final Set<BlockPos> skipped = new HashSet<>();
	private Phase phase = Phase.SCAN;
	private long phaseStart;
	private long aimedTick = -1;
	private boolean goalIssued;
	private BlockPos web;
	private Direction face = Direction.UP;
	private BlockPos scanCenter;
	private int scanColumn;
	private boolean lastScanFound;

	/** Starts a new (incremental) scan. */
	void rescan(BotContext ctx) {
		scanCenter = ctx.player().blockPosition();
		scanColumn = 0;
		scanFound.clear();
		phase(ctx, Phase.SCAN);
	}

	/** True once a scan finished; {@link #lastScanFound} tells whether it found any web. */
	boolean scanDone() {
		return phase != Phase.SCAN;
	}

	boolean found() {
		return lastScanFound;
	}

	int known() {
		return webs.size() + (web == null ? 0 : 1);
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		goalIssued = false;
		aimedTick = -1;
	}

	/** Continues a scan; returns true when it finished. */
	private boolean scanStep(BotContext ctx) {
		int side = 2 * SCAN_H + 1;
		int total = side * side;
		Home h = ctx.cfg().home;
		var m = new BlockPos.MutableBlockPos();
		for (int n = 0; n < COLUMNS_PER_TICK && scanColumn < total; n++, scanColumn++) {
			int x = scanCenter.getX() - SCAN_H + scanColumn % side;
			int z = scanCenter.getZ() - SCAN_H + scanColumn / side;
			if (!ctx.level().hasChunk(x >> 4, z >> 4)) {
				continue; // once per column
			}
			for (int y = scanCenter.getY() - SCAN_V; y <= scanCenter.getY() + SCAN_V; y++) {
				m.set(x, y, z);
				if (ctx.level().getBlockState(m).getBlock() != Blocks.COBWEB || skipped.contains(m)) {
					continue;
				}
				if (h != null && ctx.inHomeDimension() && HomeZone.contains(h.x(), h.y(), h.z(), ctx.cfg().depositRadius, x, y, z)) {
					continue; // never break inside the home zone (the home guard would stop the task)
				}
				scanFound.add(m.immutable());
			}
		}
		if (scanColumn < total) {
			return false;
		}
		BlockPos me = ctx.player().blockPosition();
		scanFound.sort(Comparator.comparingDouble(p -> p.distSqr(me)));
		webs.clear();
		webs.addAll(scanFound);
		lastScanFound = !webs.isEmpty();
		return true;
	}

	/**
	 * Background scan while exploring: advances the current scan by one tick's budget and returns true
	 * when it finished (then {@link #found()} tells whether webs are waiting).
	 */
	boolean scanTick(BotContext ctx) {
		if (phase != Phase.SCAN) {
			return true;
		}
		if (scanCenter == null) {
			rescan(ctx);
		}
		if (scanStep(ctx)) {
			phase(ctx, Phase.NEXT);
			return true;
		}
		return false;
	}

	/** Shears first, else the best usable sword; never a retired tool. */
	static int toolSlot(BotContext ctx) {
		ToolPolicy.Limits limits = ctx.cfg().toolLimits();
		int sword = -1;
		int swordScore = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (s.isEmpty() || !ToolGuard.usable(s, limits)) {
				continue;
			}
			String id = Ids.of(s);
			if (id.equals("minecraft:shears")) {
				return i;
			}
			if (ItemRanks.isSword(id) && ItemRanks.weaponScore(id) > swordScore) {
				sword = i;
				swordScore = ItemRanks.weaponScore(id);
			}
		}
		return sword;
	}

	private boolean heldToolOk(BotContext ctx) {
		ItemStack held = ctx.player().getMainHandItem();
		String id = Ids.of(held);
		return (id.equals("minecraft:shears") || ItemRanks.isSword(id)) && ToolGuard.usable(held, ctx.cfg().toolLimits());
	}

	private void skip(BotContext ctx, String why) {
		Log.info("webs: skipping cobweb at " + web.toShortString() + " (" + why + ")");
		skipped.add(web);
		phase(ctx, Phase.NEXT);
	}

	Result tick(BotContext ctx) {
		var p = ctx.player();
		switch (phase) {
			case SCAN -> {
				if (scanCenter == null) {
					rescan(ctx);
				}
				if (scanStep(ctx)) {
					phase(ctx, Phase.NEXT);
				}
			}
			case NEXT -> {
				web = null;
				while (!webs.isEmpty()) {
					BlockPos c = webs.remove(0);
					if (!skipped.contains(c) && ctx.level().getBlockState(c).getBlock() == Blocks.COBWEB) {
						web = c;
						break;
					}
				}
				if (web == null) {
					return Result.NONE_LEFT;
				}
				phase(ctx, Phase.APPROACH);
			}
			case APPROACH -> {
				if (ctx.level().getBlockState(web).getBlock() != Blocks.COBWEB) {
					phase(ctx, Phase.NEXT);
				} else if (p.isWithinBlockInteractionRange(web, -0.5)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.AIM);
				} else if (!goalIssued) {
					goalIssued = BaritoneBridge.goAdjacent(web);
				} else if (ctx.tick() - phaseStart > APPROACH_TIMEOUT || ctx.tick() - phaseStart > 60 && !BaritoneBridge.isGoalActive()) {
					skip(ctx, "unreachable");
				}
			}
			case AIM -> {
				int slot = toolSlot(ctx);
				if (slot < 0) {
					return Result.NO_TOOL;
				}
				if (InventoryUtil.select(ctx.mc(), p, slot) < 0 || !heldToolOk(ctx)) {
					if (ctx.tick() - phaseStart > SELECT_TIMEOUT) {
						skip(ctx, "could not get shears/sword into the hand");
					}
					return Result.RUNNING;
				}
				Vec3 c = Vec3.atCenterOf(web);
				face = Direction.getApproximateNearest(p.getEyePosition().subtract(c));
				Look.at(p, c);
				if (aimedTick < 0) {
					aimedTick = ctx.tick(); // break on a later tick, after the rotation reached the server
				} else if (ctx.tick() > aimedTick) {
					ctx.mc().gameMode.startDestroyBlock(web, face);
					phase(ctx, Phase.BREAK);
				}
			}
			case BREAK -> {
				if (ctx.level().getBlockState(web).getBlock() != Blocks.COBWEB) {
					phase(ctx, Phase.PICKUP);
				} else if (!heldToolOk(ctx)) {
					ctx.mc().gameMode.stopDestroyBlock();
					phase(ctx, Phase.AIM); // tool worn out or swapped: pick another one
				} else if (ctx.tick() - phaseStart > BREAK_TIMEOUT || !p.isWithinBlockInteractionRange(web, 0.0)) {
					ctx.mc().gameMode.stopDestroyBlock();
					skip(ctx, "did not break");
				} else {
					Look.at(p, Vec3.atCenterOf(web));
					ctx.mc().gameMode.continueDestroyBlock(web, face);
				}
			}
			case PICKUP -> {
				var items = ctx.level().getEntities(p, new AABB(web).inflate(3), e -> e instanceof ItemEntity ie && e.isAlive()
						&& (Ids.of(ie.getItem()).equals("minecraft:cobweb") || Ids.of(ie.getItem()).equals("minecraft:string")));
				if (items.isEmpty() || ctx.tick() - phaseStart > 120) {
					phase(ctx, Phase.NEXT);
				} else if (!goalIssued || ctx.tick() % 20 == 0) {
					goalIssued = BaritoneBridge.goNear(items.get(0).blockPosition(), 0);
				}
			}
		}
		return Result.RUNNING;
	}

	/** After a suspension: re-path to the current web with a fresh timer. */
	void resume(BotContext ctx) {
		if (web != null && phase != Phase.NEXT && phase != Phase.SCAN) {
			phase(ctx, Phase.APPROACH);
		} else if (phase == Phase.SCAN) {
			phaseStart = ctx.tick();
		}
	}

	void stop(BotContext ctx) {
		if (phase == Phase.BREAK && ctx.mc().gameMode != null) {
			ctx.mc().gameMode.stopDestroyBlock();
		}
	}
}
