package dev.farmbot.task;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.logic.DepositPolicy;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.Look;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Walks home, finds chests/barrels within {@code depositRadius} of home and shift-clicks every item
 * that {@link DepositPolicy} does not keep. A small state machine; one instance per deposit run.
 */
public final class DepositProcess {
	private enum Phase { GO_HOME, SCAN, WALK, OPEN, TRANSFER, CLOSE, FINISHED }

	private static final int WALK_TIMEOUT = 20 * 60;
	private static final int OPEN_TIMEOUT = 40;
	private static final int CLICKS_PER_TICK = 3;
	private static final int MAX_CHESTS = 32;

	private Phase phase = Phase.GO_HOME;
	private final List<BlockPos> chests = new ArrayList<>();
	private final Set<BlockPos> done = new HashSet<>();
	private BlockPos chest;
	private long phaseStart;
	private int deposited;
	private int chestsUsed;
	private String failure;
	private boolean goalIssued;

	public int deposited() {
		return deposited;
	}

	public int chestsUsed() {
		return chestsUsed;
	}

	public String describe() {
		return phase.name().toLowerCase() + (chest == null ? "" : " " + chest.toShortString()) + ", moved " + deposited;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		goalIssued = false;
	}

	/** Must be called when the process is interrupted (e.g. a mob appears); it restarts cleanly later. */
	public void interrupt(BotContext ctx) {
		BaritoneBridge.cancelAll();
		closeIfOpen(ctx);
		if (phase != Phase.FINISHED) {
			phase(ctx, Phase.GO_HOME);
		}
	}

	public void abort(BotContext ctx) {
		BaritoneBridge.cancelAll();
		closeIfOpen(ctx);
		phase = Phase.FINISHED;
	}

	private static void closeIfOpen(BotContext ctx) {
		if (ctx.player().containerMenu != ctx.player().inventoryMenu) {
			ctx.player().closeContainer();
		}
	}

	/** @return RUNNING, DONE or FAILED */
	public TaskStatus tick(BotContext ctx) {
		Home home = ctx.cfg().home;
		if (home == null) {
			return TaskStatus.failed("no home set (use sethome)");
		}
		if (!ctx.inHomeDimension()) {
			return TaskStatus.failed("home is in " + home.dimension() + ", I am in " + ctx.dimension());
		}
		BlockPos homePos = new BlockPos(home.x(), home.y(), home.z());
		switch (phase) {
			case GO_HOME -> {
				if (ctx.player().blockPosition().closerThan(homePos, Math.max(4, ctx.cfg().depositRadius - 2))) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.SCAN);
				} else if (!goalIssued) {
					goalIssued = BaritoneBridge.goNear(homePos, 2);
					if (!goalIssued) {
						return TaskStatus.failed("Baritone unavailable");
					}
				} else if (ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().blockPosition().closerThan(homePos, ctx.cfg().depositRadius + 2.0)) {
						phase(ctx, Phase.SCAN);
					} else {
						return TaskStatus.failed("cannot reach home");
					}
				}
				return TaskStatus.RUNNING;
			}
			case SCAN -> {
				scan(ctx, homePos);
				if (chests.isEmpty()) {
					return TaskStatus.failed("no usable chest or barrel within " + ctx.cfg().depositRadius + " blocks of home");
				}
				chest = chests.remove(0);
				phase(ctx, Phase.WALK);
				return TaskStatus.RUNNING;
			}
			case WALK -> {
				if (!isContainer(ctx, chest)) {
					return next(ctx);
				}
				if (ctx.player().isWithinBlockInteractionRange(chest, -0.5)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.OPEN);
					return TaskStatus.RUNNING;
				}
				if (!goalIssued) {
					goalIssued = BaritoneBridge.goAdjacent(chest);
				} else if (ctx.tick() - phaseStart > WALK_TIMEOUT
						|| ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().isWithinBlockInteractionRange(chest, 0.0)) {
						phase(ctx, Phase.OPEN);
						return TaskStatus.RUNNING;
					}
					return next(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case OPEN -> {
				if (isChestMenu(ctx)) {
					phase(ctx, Phase.TRANSFER);
					return TaskStatus.RUNNING;
				}
				if (!goalIssued) {
					goalIssued = true; // here: "use" has been sent
					Vec3 center = Vec3.atCenterOf(chest);
					Look.at(ctx.player(), center);
					Direction face = Direction.getApproximateNearest(ctx.player().getEyePosition().subtract(center));
					Vec3 hit = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
					ctx.mc().gameMode.useItemOn(ctx.player(), InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, chest, false));
				} else if (ctx.tick() - phaseStart > OPEN_TIMEOUT) {
					return next(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case TRANSFER -> {
				if (!isChestMenu(ctx)) {
					// closed by someone else (or the server); try the chest again later
					return next(ctx);
				}
				AbstractContainerMenu menu = ctx.player().containerMenu;
				int clicks = 0;
				boolean chestFull = false;
				for (Slot slot : menu.slots) {
					if (clicks >= CLICKS_PER_TICK) {
						return TaskStatus.RUNNING;
					}
					if (!(slot.container instanceof Inventory) || !slot.hasItem()) {
						continue;
					}
					ItemStack stack = slot.getItem();
					if (keep(ctx, stack)) {
						continue;
					}
					int before = stack.getCount();
					ctx.mc().gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, ctx.player());
					clicks++;
					ItemStack after = slot.getItem();
					int moved = before - (after.isEmpty() ? 0 : after.getCount());
					deposited += Math.max(0, moved);
					if (!after.isEmpty() && moved <= 0) {
						chestFull = true;
						break;
					}
				}
				if (clicks > 0 && !chestFull) {
					return TaskStatus.RUNNING; // check again next tick
				}
				chestsUsed++;
				phase(ctx, Phase.CLOSE);
				return TaskStatus.RUNNING;
			}
			case CLOSE -> {
				closeIfOpen(ctx);
				done.add(chest);
				if (!hasDepositable(ctx)) {
					phase = Phase.FINISHED;
					return TaskStatus.done("deposited " + deposited + " items into " + chestsUsed + " container(s)");
				}
				return next(ctx);
			}
			case FINISHED -> {
				return TaskStatus.done("deposited " + deposited + " items");
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus next(BotContext ctx) {
		closeIfOpen(ctx);
		if (chest != null) {
			done.add(chest);
		}
		if (chests.isEmpty()) {
			phase = Phase.FINISHED;
			if (deposited > 0) {
				return TaskStatus.done("deposited " + deposited + " items (containers full, some items kept)");
			}
			return TaskStatus.failed("all containers near home are full or unreachable");
		}
		chest = chests.remove(0);
		phase(ctx, Phase.WALK);
		return TaskStatus.RUNNING;
	}

	private void scan(BotContext ctx, BlockPos home) {
		chests.clear();
		int r = ctx.cfg().depositRadius;
		int ry = Math.max(3, r / 2);
		for (BlockPos p : BlockPos.betweenClosed(home.offset(-r, -ry, -r), home.offset(r, ry, r))) {
			if (isContainer(ctx, p) && !done.contains(p)) {
				chests.add(p.immutable());
				if (chests.size() >= MAX_CHESTS) {
					break;
				}
			}
		}
		BlockPos me = ctx.player().blockPosition();
		chests.sort(Comparator.comparingDouble(p -> p.distSqr(me)));
	}

	private static boolean isContainer(BotContext ctx, BlockPos p) {
		Block b = ctx.level().getBlockState(p).getBlock();
		return b instanceof ChestBlock || b instanceof BarrelBlock;
	}

	private static boolean isChestMenu(BotContext ctx) {
		return ctx.player().containerMenu instanceof ChestMenu;
	}

	private static boolean keep(BotContext ctx, ItemStack stack) {
		return DepositPolicy.keep(Ids.of(stack), stack.has(DataComponents.FOOD), ctx.cfg().keepItems);
	}

	private static boolean hasDepositable(BotContext ctx) {
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < 36; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && !keep(ctx, s)) {
				return true;
			}
		}
		return false;
	}
}
