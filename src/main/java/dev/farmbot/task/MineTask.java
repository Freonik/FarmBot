package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.MiningTarget;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mines blocks with Baritone until {@code count} drop items were picked up. Also used by "wood"
 * (logs, with sapling replanting). Progress is measured by inventory gains of the drop items, so it
 * survives suspension, deposits and Baritone restarts.
 */
public final class MineTask extends WorkTask {
	private static final int GRACE_TICKS = 60;
	private static final int INACTIVE_LIMIT = 80;
	private static final int STUMP_SCAN_RADIUS = 5;
	private static final int MAX_STUMPS = 64;

	private final MiningTarget target;
	private final boolean wood;
	private final List<Block> blocks = new ArrayList<>();
	private final Set<Item> drops = new LinkedHashSet<>();
	private int collected;
	private int lastCount;
	private long lastProgressTick;
	private long issuedTick;
	private int inactiveTicks;
	private boolean needReissue;
	private long plantCooldownUntil;
	private int planted;
	/** Positions where a tree trunk stood on dirt -> log id (for the matching sapling). */
	private final Map<BlockPos, String> stumps = new LinkedHashMap<>();

	public MineTask(BotCommand command, MiningTarget target, boolean wood) {
		super(command);
		this.target = target;
		this.wood = wood;
	}

	@Override
	public boolean gathers() {
		return true;
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		for (String id : target.blockIds()) {
			Ids.block(id).ifPresent(b -> {
				if (!blocks.contains(b)) {
					blocks.add(b);
				}
			});
		}
		if (blocks.isEmpty()) {
			return TaskStatus.failed("unknown block '" + target.displayName() + "'");
		}
		if (!target.dropItemIds().isEmpty()) {
			for (String id : target.dropItemIds()) {
				Ids.item(id).ifPresent(drops::add);
			}
		}
		if (drops.isEmpty()) {
			for (Block b : blocks) {
				Item item = b.asItem();
				if (item != null && item != Items.AIR) {
					drops.add(item);
				}
			}
		}
		if (drops.isEmpty()) {
			return TaskStatus.failed("'" + target.displayName() + "' has no item to collect");
		}
		TaskStatus tool = checkTools(ctx);
		if (tool != null) {
			return tool;
		}
		lastCount = InventoryUtil.count(ctx.player(), drops);
		lastProgressTick = ctx.tick();
		return issue(ctx) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
	}

	private boolean issue(BotContext ctx) {
		issuedTick = ctx.tick();
		inactiveTicks = 0;
		needReissue = false;
		return BaritoneBridge.mine(blocks);
	}

	private TaskStatus checkTools(BotContext ctx) {
		int need = target.requiredPickTier();
		if (need <= 0) {
			return null;
		}
		int have = InventoryUtil.bestUsablePickaxeTier(ctx.player(), ctx.cfg().minToolDurability);
		if (have < need) {
			return TaskStatus.failed(have == 0
					? "no usable pickaxe left (need " + tierName(need) + " or better)"
					: "need a " + tierName(need) + " pickaxe or better (best usable: " + tierName(have) + ")");
		}
		return null;
	}

	static String tierName(int tier) {
		return switch (tier) {
			case ItemRanks.TIER_WOOD -> "wooden";
			case ItemRanks.TIER_STONE -> "stone";
			case ItemRanks.TIER_IRON -> "iron";
			case ItemRanks.TIER_DIAMOND -> "diamond";
			default -> "any";
		};
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		int now = InventoryUtil.count(ctx.player(), drops);
		if (now > lastCount) {
			collected += now - lastCount;
			lastProgressTick = ctx.tick();
		}
		lastCount = now;
		if (collected >= command.count()) {
			return TaskStatus.done("collected=" + collected);
		}
		if (ctx.tick() % 20 == 0) {
			TaskStatus tool = checkTools(ctx);
			if (tool != null) {
				return tool;
			}
		}
		if (InventoryUtil.freeSlots(ctx.player()) == 0) {
			if (!ctx.cfg().autoDeposit || ctx.cfg().home == null || !ctx.inHomeDimension()) {
				return TaskStatus.failed("inventory full" + (ctx.cfg().home == null ? " and no home set" : ""));
			}
			// AutoDepositModule takes over on this tick; keep waiting.
		}
		if (wood) {
			replant(ctx);
		}
		if (needReissue && ctx.tick() >= plantCooldownUntil) {
			if (!issue(ctx)) {
				return TaskStatus.failed("Baritone is not available");
			}
		}
		if (!needReissue && ctx.tick() - issuedTick > GRACE_TICKS) {
			if (BaritoneBridge.isMining()) {
				inactiveTicks = 0;
			} else if (++inactiveTicks > INACTIVE_LIMIT) {
				return TaskStatus.failed("Baritone stopped mining (no more " + target.displayName()
						+ " found nearby?) collected=" + collected);
			}
		}
		if (ctx.tick() - lastProgressTick > ctx.cfg().taskStallSeconds * 20L) {
			return TaskStatus.failed("no progress for " + ctx.cfg().taskStallSeconds + "s, collected=" + collected);
		}
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ replanting

	private BlockPos pendingSoil;
	private long pendingSince;

	private void replant(BotContext ctx) {
		if (pendingSoil != null) {
			if (ctx.tick() > pendingSince) {
				finishPlant(ctx);
			} else {
				Look.at(ctx.player(), plantHit(pendingSoil));
			}
			return;
		}
		if (InventoryUtil.find(ctx.player(), s -> s.is(ItemTags.SAPLINGS)) < 0) {
			stumps.clear();
			return;
		}
		if (ctx.tick() % 10 == 0) {
			scanStumps(ctx);
		}
		if (ctx.tick() < plantCooldownUntil || ctx.player().containerMenu != ctx.player().inventoryMenu) {
			return;
		}
		var it = stumps.entrySet().iterator();
		while (it.hasNext()) {
			var e = it.next();
			BlockPos pos = e.getKey();
			BlockState state = ctx.level().getBlockState(pos);
			if (state.is(BlockTags.LOGS)) {
				continue; // still standing
			}
			BlockPos soil = pos.below();
			if (!state.isAir() || !ctx.level().getBlockState(soil).is(BlockTags.DIRT)) {
				it.remove();
				continue;
			}
			if (!ctx.player().isWithinBlockInteractionRange(soil, -0.5)) {
				continue;
			}
			it.remove();
			plant(ctx, soil, e.getValue());
			return;
		}
	}

	private void scanStumps(BotContext ctx) {
		BlockPos me = ctx.player().blockPosition();
		int r = STUMP_SCAN_RADIUS;
		for (BlockPos p : BlockPos.betweenClosed(me.offset(-r, -2, -r), me.offset(r, 2, r))) {
			if (stumps.size() >= MAX_STUMPS) {
				return;
			}
			BlockState s = ctx.level().getBlockState(p);
			if (s.is(BlockTags.LOGS)
					&& ctx.level().getBlockState(p.below()).is(BlockTags.DIRT)
					&& !stumps.containsKey(p)) {
				stumps.put(p.immutable(), Ids.of(s.getBlock()));
			}
		}
	}

	/** Prepares planting: stop Baritone, put the sapling in hand and turn; the click follows next tick. */
	private void plant(BotContext ctx, BlockPos soil, String logId) {
		String wanted = logId.endsWith("mangrove_log") ? "minecraft:mangrove_propagule" : logId.replace("_log", "_sapling");
		int slot = InventoryUtil.find(ctx.player(), s -> Ids.of(s).equals(wanted));
		if (slot < 0) {
			slot = InventoryUtil.find(ctx.player(), s -> s.is(ItemTags.SAPLINGS));
		}
		if (slot < 0) {
			return;
		}
		BaritoneBridge.cancelAll();
		needReissue = true;
		plantCooldownUntil = ctx.tick() + 10;
		if (InventoryUtil.select(ctx.mc(), ctx.player(), slot) < 0) {
			return;
		}
		Look.at(ctx.player(), plantHit(soil));
		pendingSoil = soil;
		pendingSince = ctx.tick();
	}

	private static Vec3 plantHit(BlockPos soil) {
		return new Vec3(soil.getX() + 0.5, soil.getY() + 1.0, soil.getZ() + 0.5);
	}

	/** Second half of planting, one tick after turning (the rotation has reached the server). */
	private void finishPlant(BotContext ctx) {
		BlockPos soil = pendingSoil;
		pendingSoil = null;
		ItemStack held = ctx.player().getMainHandItem();
		if (!held.is(ItemTags.SAPLINGS) || !ctx.level().getBlockState(soil.above()).isAir()
				|| !ctx.player().isWithinBlockInteractionRange(soil, 0.0)) {
			return;
		}
		Vec3 hit = plantHit(soil);
		Look.at(ctx.player(), hit);
		var result = ctx.mc().gameMode.useItemOn(ctx.player(), InteractionHand.MAIN_HAND,
				new BlockHitResult(hit, Direction.UP, soil, false));
		if (result.consumesAction()) {
			planted++;
		}
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		pendingSoil = null;
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		lastProgressTick = ctx.tick();
		issue(ctx);
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	public String progress() {
		String what = drops.isEmpty() ? target.displayName() : Ids.shortId(Ids.of(drops.iterator().next()));
		return collected + "/" + command.count() + " " + what + (planted > 0 ? ", replanted " + planted : "");
	}
}
