package dev.farmbot.task;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.DepositPolicy;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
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
import net.minecraft.world.item.Item;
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
 * that {@link DepositPolicy} does not keep (plus one stack of Baritone throwaway blocks). One instance
 * per deposit run.
 *
 * <p>Progress is measured from the real inventory after the server had time to answer, so rejected
 * clicks are not counted. A container closed by anyone but FarmBot (a human pressing Esc, the server)
 * interrupts the whole deposit.
 */
public final class DepositProcess {
	private enum Phase { GO_HOME, SCAN, WALK, AIM, OPEN, TRANSFER, SETTLE, FINISHED }

	private static final int WALK_TIMEOUT = 20 * 60;
	private static final int OPEN_TIMEOUT = 40;
	/** Max ticks spent with one container open. */
	private static final int TRANSFER_TIMEOUT = 200;
	/** Ticks to wait after clicks so the server's slot updates arrive before we look again. */
	private static final int CLICK_SETTLE = 4;
	private static final int CLICKS_PER_BATCH = 3;
	private static final int MAX_CHESTS = 32;
	/** Give up on a container after this many batches that moved nothing. */
	private static final int MAX_FUTILE_BATCHES = 3;

	private Phase phase = Phase.GO_HOME;
	private boolean started;
	private final List<BlockPos> chests = new ArrayList<>();
	private final Set<BlockPos> done = new HashSet<>();
	private BlockPos chest;
	private long phaseStart;
	private long lastClick;
	private int deposited;
	private int chestsUsed;
	private boolean actionDone;
	private int countAtOpen;
	private int futileBatches;
	private Set<Integer> keepSlots = Set.of();
	/** Items this run must not deposit in addition to the normal policy (the smelt deposit hook keeps its inputs). */
	private final java.util.function.Predicate<ItemStack> alsoKeep;

	public DepositProcess() {
		this(s -> false);
	}

	public DepositProcess(java.util.function.Predicate<ItemStack> alsoKeep) {
		this(alsoKeep, null);
	}

	/**
	 * A single fixed container instead of the home chests (e.g. the mob farm's chest): the bot walks next to
	 * it and fills only that container (both halves of a double chest).
	 *
	 * @param label used in messages, e.g. "the mob chest"
	 */
	public record Target(BlockPos pos, String dimension, String label) {
	}

	/** Null = the chests/barrels within {@code depositRadius} of home. */
	private final Target target;

	/** One given container in a dimension (raid chest); {@code null} chest = home. */
	public DepositProcess(java.util.function.Predicate<ItemStack> alsoKeep, BlockPos fixedChest, String fixedDimension) {
		this(alsoKeep, fixedChest == null ? null : new Target(fixedChest.immutable(), fixedDimension, "the chest"));
	}

	public DepositProcess(java.util.function.Predicate<ItemStack> alsoKeep, Target target) {
		this.alsoKeep = alsoKeep;
		this.target = target;
	}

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
		actionDone = false;
	}

	/** Interrupted by a higher priority action; restarts from "go home" when control returns. */
	public void interrupt(BotContext ctx) {
		BaritoneBridge.cancelAll();
		closeIfOpen(ctx);
		if (phase != Phase.FINISHED) {
			started = false;
			chest = null;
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
		BlockPos homePos;
		double arrive;
		double fallback;
		if (target != null) {
			if (!target.dimension().equals(ctx.dimension())) {
				return TaskStatus.failed(target.label() + " is in " + target.dimension() + ", I am in " + ctx.dimension());
			}
			homePos = target.pos();
			arrive = 4;
			fallback = 6;
		} else {
			Home home = ctx.cfg().home;
			if (home == null) {
				return TaskStatus.failed("no home set (use sethome)");
			}
			if (!ctx.inHomeDimension()) {
				return TaskStatus.failed("home is in " + home.dimension() + ", I am in " + ctx.dimension());
			}
			homePos = new BlockPos(home.x(), home.y(), home.z());
			arrive = Math.max(4, ctx.cfg().depositRadius - 2);
			fallback = ctx.cfg().depositRadius + 2.0;
		}
		if (!started) {
			started = true;
			phase(ctx, Phase.GO_HOME);
		}
		switch (phase) {
			case GO_HOME -> {
				if (ctx.player().blockPosition().closerThan(homePos, arrive)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.SCAN);
				} else if (!actionDone) {
					actionDone = BaritoneBridge.goNear(homePos, 2);
					if (!actionDone) {
						return TaskStatus.failed("Baritone unavailable");
					}
				} else if (ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().blockPosition().closerThan(homePos, fallback)) {
						phase(ctx, Phase.SCAN);
					} else {
						return TaskStatus.failed(target != null ? "cannot reach " + target.label() : "cannot reach home");
					}
				}
				return TaskStatus.RUNNING;
			}
			case SCAN -> {
				scan(ctx, homePos);
				if (chests.isEmpty()) {
					return TaskStatus.failed(target != null ? "no chest or barrel at " + target.label() + " " + homePos.toShortString()
							: "no usable chest or barrel within " + ctx.cfg().depositRadius + " blocks of home");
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
					phase(ctx, Phase.AIM);
					return TaskStatus.RUNNING;
				}
				if (!actionDone) {
					actionDone = BaritoneBridge.goAdjacent(chest);
				} else if (ctx.tick() - phaseStart > WALK_TIMEOUT
						|| ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().isWithinBlockInteractionRange(chest, 0.0)) {
						phase(ctx, Phase.AIM);
						return TaskStatus.RUNNING;
					}
					return next(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case AIM -> {
				// Turn first; the click is sent next tick, after the new rotation reached the server.
				Look.at(ctx.player(), Vec3.atCenterOf(chest));
				if (ctx.tick() > phaseStart) {
					phase(ctx, Phase.OPEN);
				}
				return TaskStatus.RUNNING;
			}
			case OPEN -> {
				if (isChestMenu(ctx)) {
					keepSlots = chooseKeepSlots(ctx);
					countAtOpen = depositableCount(ctx);
					countAtOpenLastBatch = -1;
					futileBatches = 0;
					lastClick = ctx.tick();
					phase(ctx, Phase.TRANSFER);
					return TaskStatus.RUNNING;
				}
				if (!actionDone) {
					actionDone = true;
					Vec3 center = Vec3.atCenterOf(chest);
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
					phase = Phase.FINISHED;
					return TaskStatus.failed("the container was closed by someone else - deposit interrupted");
				}
				if (ctx.tick() - phaseStart > TRANSFER_TIMEOUT) {
					Log.warn("deposit: giving up on container at " + chest.toShortString() + " (timeout)");
					return finishChest(ctx);
				}
				if (ctx.tick() - lastClick < CLICK_SETTLE) {
					return TaskStatus.RUNNING;
				}
				int before = depositableCount(ctx);
				int clicks = clickBatch(ctx);
				if (clicks == 0) {
					return finishChest(ctx); // nothing left to move, or the container is full
				}
				lastClick = ctx.tick();
				// a batch whose effect the server undid shows up as no change after the settle delay
				if (before == countAtOpenLastBatch) {
					futileBatches++;
				} else {
					futileBatches = 0;
				}
				countAtOpenLastBatch = before;
				if (futileBatches >= MAX_FUTILE_BATCHES) {
					Log.warn("deposit: server rejected item moves into " + chest.toShortString());
					return finishChest(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case SETTLE -> {
				if (ctx.tick() - phaseStart >= CLICK_SETTLE) {
					closeIfOpen(ctx);
					done.add(chest);
					int moved = Math.max(0, countAtOpen - depositableCount(ctx));
					deposited += moved;
					if (moved > 0) {
						chestsUsed++;
					}
					if (depositableCount(ctx) == 0) {
						phase = Phase.FINISHED;
						return TaskStatus.done("deposited " + deposited + " items into " + chestsUsed + " container(s)");
					}
					return next(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case FINISHED -> {
				return TaskStatus.done("deposited " + deposited + " items");
			}
		}
		return TaskStatus.RUNNING;
	}

	private int countAtOpenLastBatch = -1;

	private TaskStatus finishChest(BotContext ctx) {
		countAtOpenLastBatch = -1;
		phase(ctx, Phase.SETTLE);
		return TaskStatus.RUNNING;
	}

	/** Shift-clicks up to {@link #CLICKS_PER_BATCH} depositable stacks; returns the number of clicks. */
	private int clickBatch(BotContext ctx) {
		AbstractContainerMenu menu = ctx.player().containerMenu;
		if (!menu.getCarried().isEmpty()) {
			return 0;
		}
		int clicks = 0;
		for (Slot slot : menu.slots) {
			if (clicks >= CLICKS_PER_BATCH) {
				break;
			}
			if (!(slot.container instanceof Inventory) || !slot.hasItem() || keepSlots.contains(slot.getContainerSlot())) {
				continue;
			}
			ItemStack stack = slot.getItem();
			if (keep(ctx, stack) || alsoKeep.test(stack)) {
				continue;
			}
			int before = stack.getCount();
			ctx.mc().gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, ctx.player());
			clicks++;
			ItemStack after = slot.getItem();
			if (!after.isEmpty() && after.getCount() >= before) {
				return 0; // nothing moved: the container is full
			}
		}
		return clicks;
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
			return TaskStatus.failed(target != null ? target.label() + " is full or unreachable"
					: "all containers near home are full or unreachable");
		}
		chest = chests.remove(0);
		phase(ctx, Phase.WALK);
		return TaskStatus.RUNNING;
	}

	private void scan(BotContext ctx, BlockPos home) {
		chests.clear();
		if (target != null) {
			if (isContainer(ctx, home) && !done.contains(home)) {
				chests.add(home.immutable());
			}
			return;
		}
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

	/** Chests (incl. trapped and copper chests - all ChestBlock subclasses) and barrels. */
	private static boolean isContainer(BotContext ctx, BlockPos p) {
		Block b = ctx.level().getBlockState(p).getBlock();
		return b instanceof ChestBlock || b instanceof BarrelBlock;
	}

	private static boolean isChestMenu(BotContext ctx) {
		return ctx.player().containerMenu instanceof ChestMenu;
	}

	private static boolean keep(BotContext ctx, ItemStack stack) {
		if (dev.farmbot.util.Shulkers.isEmptyShulker(stack)) {
			return true; // empty boxes stay with the bot for stashing; full ones go into the chest
		}
		return DepositPolicy.keep(Ids.of(stack), stack.has(DataComponents.FOOD), ctx.cfg().keepItems);
	}

	/**
	 * Inventory slots (0-35) kept back: one stack of Baritone throwaway blocks (so it can still pillar)
	 * and one stack of each replanting seed (wheat/beetroot seeds, carrot, potato).
	 */
	private static Set<Integer> chooseKeepSlots(BotContext ctx) {
		Set<String> throwaway = new HashSet<>();
		for (Item i : BaritoneBridge.throwawayItems()) {
			throwaway.add(Ids.of(i));
		}
		List<java.util.Collection<String>> groups = new ArrayList<>();
		if (!throwaway.isEmpty()) {
			groups.add(throwaway);
		}
		for (String seed : dev.farmbot.logic.CropRules.seeds()) {
			groups.add(List.of(seed));
		}
		List<DepositPolicy.Stack> stacks = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty()) {
				stacks.add(new DepositPolicy.Stack(i, Ids.of(s), s.getCount()));
			}
		}
		return DepositPolicy.keepOneStackPerGroup(stacks, groups);
	}

	/** Items that would be deposited, counted from the (server-synced) player inventory. */
	private int depositableCount(BotContext ctx) {
		Inventory inv = ctx.player().getInventory();
		int n = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && !keepSlots.contains(i) && !keep(ctx, s) && !alsoKeep.test(s)) {
				n += s.getCount();
			}
		}
		return n;
	}

	/** True if there is anything left that a deposit would move (used before starting one). */
	public static boolean hasDepositable(BotContext ctx) {
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && !keep(ctx, s)) {
				return true;
			}
		}
		return false;
	}
}
