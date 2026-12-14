package dev.farmbot.craft;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Takes crafting materials out of the chests/barrels within {@code depositRadius} of home (the same
 * containers the deposit uses). For each opened container the {@link Decider} sees the inventory and
 * the container's contents and says exactly how many of which item to take; amounts smaller than a
 * stack are taken item by item (right clicks), so valuables (iron, diamonds) are never taken in bulk.
 * Stops when the decider says the inventory is enough, or after the last container.
 */
final class WithdrawProcess {
	interface Decider {
		/** Item id -> amount to take from this container. */
		Map<String, Integer> take(Map<String, Integer> inventory, Map<String, Integer> container);

		boolean enough(Map<String, Integer> inventory);
	}

	private enum Phase { GO_HOME, SCAN, WALK, AIM, OPEN, TAKE, SETTLE, FINISHED }

	private static final int WALK_TIMEOUT = 20 * 60;
	private static final int OPEN_TIMEOUT = 40;
	private static final int TAKE_TIMEOUT = 200;
	private static final int SETTLE = 4;
	private static final int CLICKS_PER_TICK = 8;
	private static final int MAX_CHESTS = 32;

	private final Decider decider;
	private Phase phase = Phase.GO_HOME;
	private final List<BlockPos> chests = new ArrayList<>();
	private final Set<BlockPos> done = new HashSet<>();
	private BlockPos chest;
	private long phaseStart;
	private boolean actionDone;
	private long lastClick;
	private int taken;
	/** Remaining amounts to take from the open container. */
	private final Map<String, Integer> todo = new LinkedHashMap<>();
	/** Chest slot whose stack is on the cursor (exact take in progress), or -1. */
	private int cursorFrom = -1;
	private int cursorPlace;

	WithdrawProcess(Decider decider) {
		this.decider = decider;
	}

	int taken() {
		return taken;
	}

	String describe() {
		return "withdraw " + phase.name().toLowerCase() + (chest == null ? "" : " " + chest.toShortString()) + ", took " + taken;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		actionDone = false;
	}

	/** Survival took over: close the container (the server returns a cursor stack) and walk again later. */
	void interrupt(BotContext ctx) {
		BaritoneBridge.cancelAll();
		returnCursor(ctx);
		closeIfOpen(ctx);
		cursorFrom = -1;
		if (phase != Phase.FINISHED) {
			phase(ctx, chest == null ? Phase.GO_HOME : Phase.WALK);
		}
	}

	void abort(BotContext ctx) {
		BaritoneBridge.cancelAll();
		returnCursor(ctx);
		closeIfOpen(ctx);
		phase = Phase.FINISHED;
	}

	/**
	 * During an exact take the rest of the chest stack is on the cursor: put it back into its (still empty)
	 * chest slot before closing, or closing would move all of it (e.g. 60 diamonds) into the inventory or
	 * drop it at home when the inventory is full.
	 */
	private void returnCursor(BotContext ctx) {
		var menu = ctx.player().containerMenu;
		if (cursorFrom < 0 || !(menu instanceof ChestMenu) || menu.getCarried().isEmpty() || ctx.mc().gameMode == null) {
			return;
		}
		if (cursorFrom < menu.slots.size() && !menu.getSlot(cursorFrom).hasItem()) {
			ctx.mc().gameMode.handleContainerInput(menu.containerId, cursorFrom, 0, ContainerInput.PICKUP, ctx.player());
		} else {
			// the slot got filled meanwhile: any empty chest slot
			for (Slot sl : menu.slots) {
				if (sl.container != ctx.player().getInventory() && !sl.hasItem()) {
					ctx.mc().gameMode.handleContainerInput(menu.containerId, sl.index, 0, ContainerInput.PICKUP, ctx.player());
					break;
				}
			}
		}
		cursorFrom = -1;
	}

	private static void closeIfOpen(BotContext ctx) {
		if (ctx.player().containerMenu != ctx.player().inventoryMenu) {
			ctx.player().closeContainer();
		}
	}

	/** RUNNING while busy; DONE when finished (enough or no container left); FAILED on errors. */
	TaskStatus tick(BotContext ctx) {
		Home home = ctx.cfg().home;
		if (home == null || !ctx.inHomeDimension()) {
			return TaskStatus.failed("no home in this dimension to take materials from");
		}
		BlockPos homePos = new BlockPos(home.x(), home.y(), home.z());
		switch (phase) {
			case GO_HOME -> {
				if (ctx.player().blockPosition().closerThan(homePos, Math.max(4, ctx.cfg().depositRadius - 2))) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.SCAN);
				} else if (!actionDone) {
					actionDone = BaritoneBridge.goNear(homePos, 2);
					if (!actionDone) {
						return TaskStatus.failed("Baritone unavailable");
					}
				} else if (ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().blockPosition().closerThan(homePos, ctx.cfg().depositRadius + 2.0)) {
						phase(ctx, Phase.SCAN);
					} else {
						return TaskStatus.failed("cannot reach home");
					}
				}
			}
			case SCAN -> {
				scan(ctx, homePos);
				return next(ctx);
			}
			case WALK -> {
				if (!isContainer(ctx, chest)) {
					return next(ctx);
				}
				if (ctx.player().isWithinBlockInteractionRange(chest, -0.5)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.AIM);
				} else if (!actionDone) {
					actionDone = BaritoneBridge.goAdjacent(chest);
				} else if (ctx.tick() - phaseStart > WALK_TIMEOUT || ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().isWithinBlockInteractionRange(chest, 0.0)) {
						phase(ctx, Phase.AIM);
					} else {
						return next(ctx);
					}
				}
			}
			case AIM -> {
				Look.at(ctx.player(), Vec3.atCenterOf(chest)); // the click follows next tick, after the rotation
				if (ctx.tick() > phaseStart) {
					phase(ctx, Phase.OPEN);
				}
			}
			case OPEN -> {
				if (ctx.player().containerMenu instanceof ChestMenu menu) {
					todo.clear();
					Map<String, Integer> want = decider.take(CraftTask.inventory(ctx), contents(ctx, menu));
					want.forEach((k, v) -> {
						if (v > 0) {
							todo.put(k, v);
						}
					});
					cursorFrom = -1;
					lastClick = ctx.tick();
					phase(ctx, Phase.TAKE);
				} else if (!actionDone) {
					if (!InventoryUtil.canClick(ctx.player())) {
						return TaskStatus.RUNNING;
					}
					actionDone = true;
					Vec3 center = Vec3.atCenterOf(chest);
					Direction face = Direction.getApproximateNearest(ctx.player().getEyePosition().subtract(center));
					Vec3 hit = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
					ctx.mc().gameMode.useItemOn(ctx.player(), InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, chest, false));
				} else if (ctx.tick() - phaseStart > OPEN_TIMEOUT) {
					return next(ctx);
				}
			}
			case TAKE -> {
				if (!(ctx.player().containerMenu instanceof ChestMenu menu)) {
					phase = Phase.FINISHED;
					return TaskStatus.failed("the container was closed by someone else - taking materials interrupted");
				}
				if (ctx.tick() - phaseStart > TAKE_TIMEOUT) {
					Log.warn("craft: giving up on container " + chest.toShortString() + " (timeout)");
					return settle(ctx);
				}
				if (cursorFrom < 0 && ctx.tick() - lastClick < SETTLE) {
					return TaskStatus.RUNNING;
				}
				for (int c = 0; c < CLICKS_PER_TICK; c++) {
					Boolean more = takeClick(ctx, menu);
					if (more == null) {
						return settle(ctx);
					}
					lastClick = ctx.tick();
					if (!more) {
						break; // a whole-stack move: let the server answer before counting again
					}
				}
			}
			case SETTLE -> {
				if (ctx.tick() - phaseStart >= SETTLE) {
					closeIfOpen(ctx);
					done.add(chest);
					if (decider.enough(CraftTask.inventory(ctx))) {
						phase = Phase.FINISHED;
						return TaskStatus.done("took " + taken + " items");
					}
					return next(ctx);
				}
			}
			case FINISHED -> {
				return TaskStatus.done("took " + taken + " items");
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus settle(BotContext ctx) {
		phase(ctx, Phase.SETTLE);
		return TaskStatus.RUNNING;
	}

	/**
	 * One click. Returns true to continue clicking this tick, false to wait for the server, null when
	 * nothing is left to take from this container.
	 */
	private Boolean takeClick(BotContext ctx, AbstractContainerMenu menu) {
		ItemStack carried = menu.getCarried();
		if (cursorFrom >= 0) {
			if (carried.isEmpty()) {
				cursorFrom = -1; // the server disagreed: start over from the real state
				return false;
			}
			String id = Ids.of(carried);
			if (cursorPlace > 0) {
				int to = placeTarget(ctx, menu, carried);
				if (to < 0) {
					cursorPlace = 0; // inventory full: put the rest back
				} else {
					ctx.mc().gameMode.handleContainerInput(menu.containerId, to, 1, ContainerInput.PICKUP, ctx.player());
					cursorPlace--;
					taken++;
					todo.merge(id, -1, Integer::sum);
					return true;
				}
			}
			int back = !menu.getSlot(cursorFrom).hasItem() ? cursorFrom : -1;
			if (back < 0) {
				return null; // cannot return the rest: closing the container gives it to the player
			}
			ctx.mc().gameMode.handleContainerInput(menu.containerId, back, 0, ContainerInput.PICKUP, ctx.player());
			cursorFrom = -1;
			return false;
		}
		if (!carried.isEmpty()) {
			return null;
		}
		todo.values().removeIf(v -> v <= 0);
		if (todo.isEmpty()) {
			return null;
		}
		for (Slot s : menu.slots) {
			if (s.container == ctx.player().getInventory() || !s.hasItem()) {
				continue;
			}
			ItemStack st = s.getItem();
			String id = Ids.of(st);
			Integer need = todo.get(id);
			if (need == null || need <= 0 || st.isDamageableItem()) {
				continue;
			}
			if (st.getCount() <= need) {
				if (InventoryUtil.freeSlots(ctx.player()) == 0 && placeTarget(ctx, menu, st) < 0) {
					return null;
				}
				ctx.mc().gameMode.handleContainerInput(menu.containerId, s.index, 0, ContainerInput.QUICK_MOVE, ctx.player());
				todo.merge(id, -st.getCount(), Integer::sum);
				taken += st.getCount();
				return false;
			}
			// fewer than the stack: pick it up and place exactly 'need' items one by one
			cursorFrom = s.index;
			cursorPlace = need;
			ctx.mc().gameMode.handleContainerInput(menu.containerId, s.index, 0, ContainerInput.PICKUP, ctx.player());
			return true;
		}
		return null; // nothing (more) of what we want in here
	}

	/** Player slot that can take one more of {@code stack}: a matching non-full stack, else an empty slot. */
	private static int placeTarget(BotContext ctx, AbstractContainerMenu menu, ItemStack stack) {
		int empty = -1;
		for (Slot s : menu.slots) {
			if (s.container != ctx.player().getInventory() || s.getContainerSlot() >= InventoryUtil.MAIN_SIZE) {
				continue;
			}
			ItemStack in = s.getItem();
			if (in.isEmpty()) {
				if (empty < 0) {
					empty = s.index;
				}
			} else if (ItemStack.isSameItemSameComponents(in, stack) && in.getCount() < in.getMaxStackSize()) {
				return s.index;
			}
		}
		return empty;
	}

	private static Map<String, Integer> contents(BotContext ctx, AbstractContainerMenu menu) {
		Map<String, Integer> m = new LinkedHashMap<>();
		for (Slot s : menu.slots) {
			if (s.container != ctx.player().getInventory() && s.hasItem() && !s.getItem().isDamageableItem()) {
				m.merge(Ids.of(s.getItem()), s.getItem().getCount(), Integer::sum);
			}
		}
		return m;
	}

	private TaskStatus next(BotContext ctx) {
		closeIfOpen(ctx);
		if (chest != null) {
			done.add(chest);
		}
		chest = null;
		while (!chests.isEmpty()) {
			BlockPos c = chests.remove(0);
			if (!done.contains(c)) {
				chest = c;
				phase(ctx, Phase.WALK);
				return TaskStatus.RUNNING;
			}
		}
		phase = Phase.FINISHED;
		return TaskStatus.done("took " + taken + " items");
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
}
