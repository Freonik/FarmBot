package dev.farmbot.task;

import dev.farmbot.core.BotContext;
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
import java.util.List;

/**
 * Breaks cobwebs found by a direct scan of the loaded world around the bot (Baritone's cache does not
 * necessarily index cobwebs): walk next to each, hold shears (drop: cobweb) or else a sword (drop:
 * string), both only while above their durability threshold, break it and pick up the drop.
 */
final class WebBreaker {
	enum Result { RUNNING, NONE_LEFT, NO_TOOL }

	private enum Phase { NEXT, APPROACH, AIM, BREAK, PICKUP }

	static final int SCAN_H = 24;
	static final int SCAN_V = 12;
	private static final int APPROACH_TIMEOUT = 20 * 30;
	private static final int BREAK_TIMEOUT = 20 * 10;

	private final List<BlockPos> webs = new ArrayList<>();
	private Phase phase = Phase.NEXT;
	private long phaseStart;
	private boolean goalIssued;
	private BlockPos web;
	private Direction face = Direction.UP;

	/** Direct, bounded scan (49 x 25 x 49 blocks) of the loaded world for cobwebs. */
	static List<BlockPos> scan(BotContext ctx) {
		List<BlockPos> out = new ArrayList<>();
		BlockPos me = ctx.player().blockPosition();
		for (BlockPos p : BlockPos.betweenClosed(me.offset(-SCAN_H, -SCAN_V, -SCAN_H), me.offset(SCAN_H, SCAN_V, SCAN_H))) {
			if (ctx.level().hasChunk(p.getX() >> 4, p.getZ() >> 4) && ctx.level().getBlockState(p).getBlock() == Blocks.COBWEB) {
				out.add(p.immutable());
			}
		}
		out.sort(Comparator.comparingDouble(p -> p.distSqr(me)));
		return out;
	}

	boolean start(BotContext ctx) {
		webs.clear();
		webs.addAll(scan(ctx));
		phase = Phase.NEXT;
		return !webs.isEmpty();
	}

	int known() {
		return webs.size() + (web == null ? 0 : 1);
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		goalIssued = false;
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

	Result tick(BotContext ctx) {
		var p = ctx.player();
		switch (phase) {
			case NEXT -> {
				web = null;
				while (!webs.isEmpty()) {
					BlockPos c = webs.remove(0);
					if (ctx.level().getBlockState(c).getBlock() == Blocks.COBWEB) {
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
					phase(ctx, Phase.NEXT); // unreachable
				}
			}
			case AIM -> {
				int slot = toolSlot(ctx);
				if (slot < 0) {
					return Result.NO_TOOL;
				}
				if (InventoryUtil.select(ctx.mc(), p, slot) < 0) {
					return Result.RUNNING;
				}
				Vec3 c = Vec3.atCenterOf(web);
				face = Direction.getApproximateNearest(p.getEyePosition().subtract(c));
				Look.at(p, c);
				if (ctx.tick() > phaseStart) {
					ctx.mc().gameMode.startDestroyBlock(web, face);
					phase(ctx, Phase.BREAK);
				}
			}
			case BREAK -> {
				if (ctx.level().getBlockState(web).getBlock() != Blocks.COBWEB) {
					phase(ctx, Phase.PICKUP);
				} else if (ctx.tick() - phaseStart > BREAK_TIMEOUT || !p.isWithinBlockInteractionRange(web, 0.0)) {
					ctx.mc().gameMode.stopDestroyBlock();
					phase(ctx, Phase.NEXT);
				} else {
					Look.at(p, Vec3.atCenterOf(web));
					ctx.mc().gameMode.continueDestroyBlock(web, face);
				}
			}
			case PICKUP -> {
				var items = ctx.level().getEntities(p, new AABB(web).inflate(3), e -> e instanceof ItemEntity && e.isAlive());
				if (items.isEmpty() || ctx.tick() - phaseStart > 120) {
					phase(ctx, Phase.NEXT);
				} else if (!goalIssued || ctx.tick() % 20 == 0) {
					goalIssued = BaritoneBridge.goNear(items.get(0).blockPosition(), 0);
				}
			}
		}
		return Result.RUNNING;
	}

	void stop(BotContext ctx) {
		if (phase == Phase.BREAK && ctx.mc().gameMode != null) {
			ctx.mc().gameMode.stopDestroyBlock();
		}
		if (phase == Phase.BREAK || phase == Phase.AIM) {
			phase = Phase.APPROACH;
			goalIssued = false;
		}
	}
}
