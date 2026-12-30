package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.Shulkers;
import dev.farmbot.util.ToolGuard;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * One shulker round trip from the bot's own inventory: place a shulker box next to the bot (on the floor,
 * lid up), open it, move items in ({@link Mode#FILL}) or out ({@link Mode#TAKE}), close it, break it and
 * pick it up again. Driven by {@link #tick}; never leaves the box behind unless it cannot be broken or
 * picked up (then it says where it is). Client thread only.
 */
public final class ShulkerSession {
	public enum Mode { FILL, TAKE }

	public enum Result { RUNNING, DONE, FAILED }

	private enum Phase { SELECT, PLACE_AIM, PLACE, OPEN_AIM, OPEN, TRANSFER, CLOSE, BREAK_AIM, BREAK, COLLECT }

	private static final int STEP_TIMEOUT = 20 * 5;
	private static final int BREAK_TIMEOUT = 20 * 12;
	private static final int COLLECT_TIMEOUT = 20 * 20;
	private static final int CLICK_SETTLE = 2;

	private final Mode mode;
	/** FILL: inventory stacks to put in. TAKE: box stacks to take out. */
	private final Predicate<ItemStack> wanted;
	/** TAKE: stacks to take at most. */
	private final int takeLimit;

	private Phase phase = Phase.SELECT;
	private long phaseStart = -1;
	private boolean actionDone;
	private BlockPos spot;
	/** Set once the place click was sent; the block state decides whether it is really there. */
	private BlockPos placed;
	private int shulkersBefore;
	private Direction breakFace = Direction.UP;
	private long lastClick;
	private int moved;
	private String message = "";

	public ShulkerSession(Mode mode, Predicate<ItemStack> wanted, int takeLimit) {
		this.mode = mode;
		this.wanted = wanted;
		this.takeLimit = takeLimit;
	}

	private int probeIndex = -1;

	/**
	 * TAKE from a box whose contents the client cannot see (servers that strip the contents from
	 * shulker items): the n-th such box in the inventory is placed and opened to look inside.
	 */
	public ShulkerSession probe(int n) {
		this.probeIndex = n;
		return this;
	}

	/** Stacks moved (in for FILL, out for TAKE). */
	public int moved() {
		return moved;
	}

	public String message() {
		return message;
	}

	/** A placed box that is still in the world (for a warning when the task is stopped midway), or null. */
	public BlockPos leftBehind(BotContext ctx) {
		return placed != null && isShulkerBlock(ctx, placed) ? placed : null;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		actionDone = false;
	}

	private Result fail(BotContext ctx, String why) {
		closeMenu(ctx);
		message = why;
		BlockPos left = leftBehind(ctx);
		if (left != null) {
			message += " - the shulker box is still at " + left.toShortString();
		}
		Log.warn("shulker: " + message);
		return Result.FAILED;
	}

	public Result tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (phaseStart < 0) {
			phaseStart = ctx.tick();
		}
		long inPhase = ctx.tick() - phaseStart;
		switch (phase) {
			case SELECT -> {
				int slot = probeIndex >= 0 ? Shulkers.unseen(p, probeIndex)
						: mode == Mode.FILL ? Shulkers.forFill(p) : Shulkers.holding(p, wanted);
				if (slot < 0) {
					return fail(ctx, mode == Mode.FILL ? "no shulker box with free room" : "no shulker box holds what I need");
				}
				if (spot == null || !freeSpot(ctx, spot)) {
					spot = chooseSpot(ctx);
					if (spot == null) {
						return fail(ctx, "no free spot to place a shulker box here");
					}
				}
				if (!InventoryUtil.canClick(p)) {
					return inPhase > STEP_TIMEOUT ? fail(ctx, "inventory busy") : Result.RUNNING;
				}
				int hb = InventoryUtil.select(ctx.mc(), p, slot);
				ItemStack inHand = p.getMainHandItem();
				// the box in hand must be a right one (forFill/holding choose by contents)
				boolean right = hb >= 0 && Shulkers.isShulker(inHand) && inHand.getCount() == 1
						&& (probeIndex >= 0 ? Shulkers.used(inHand) == 0
								: mode == Mode.FILL ? Shulkers.used(inHand) < Shulkers.SLOTS : Shulkers.contains(inHand, wanted));
				if (right) {
					shulkersBefore = Shulkers.count(p);
					phase(ctx, Phase.PLACE_AIM);
				} else if (inPhase > STEP_TIMEOUT) {
					return fail(ctx, "could not take a shulker box into the hand");
				}
			}
			case PLACE_AIM -> {
				Look.at(p, Vec3.atBottomCenterOf(spot)); // top face of the floor block; place next tick
				if (inPhase > 0) {
					phase(ctx, Phase.PLACE);
				}
			}
			case PLACE -> {
				if (isShulkerBlock(ctx, spot)) {
					placed = spot;
					phase(ctx, Phase.OPEN_AIM);
				} else if (!actionDone) {
					if (!Shulkers.isShulker(p.getMainHandItem()) || !freeSpot(ctx, spot)) {
						phase(ctx, Phase.SELECT);
						return Result.RUNNING;
					}
					actionDone = true;
					placed = spot; // remembered from the click on; the block state decides everything later
					ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND,
							new BlockHitResult(Vec3.atBottomCenterOf(spot), Direction.UP, spot.below(), false));
				} else if (inPhase > STEP_TIMEOUT) {
					placed = null;
					return fail(ctx, "placing the shulker box at " + spot.toShortString() + " failed");
				}
			}
			case OPEN_AIM -> {
				Look.at(p, Vec3.atCenterOf(placed));
				if (inPhase > 0) {
					phase(ctx, Phase.OPEN);
				}
			}
			case OPEN -> {
				if (p.containerMenu instanceof ShulkerBoxMenu) {
					lastClick = ctx.tick();
					phase(ctx, Phase.TRANSFER);
				} else if (!actionDone && inPhase >= 2) { // the box must exist on the server before it opens
					if (!InventoryUtil.canClick(p)) {
						return Result.RUNNING;
					}
					actionDone = true;
					Vec3 hit = Vec3.atCenterOf(placed).add(0, 0.5, 0);
					ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, placed, false));
				} else if (actionDone && inPhase > STEP_TIMEOUT) {
					message = "the shulker box did not open";
					phase(ctx, Phase.BREAK_AIM); // still pick it up again
				} else if (actionDone && inPhase % 40 == 0) {
					actionDone = false; // retry the click
				}
			}
			case TRANSFER -> {
				if (!(p.containerMenu instanceof ShulkerBoxMenu menu)) {
					phase(ctx, Phase.BREAK_AIM); // closed by something else (damage, a survival action)
					return Result.RUNNING;
				}
				if (ctx.tick() - lastClick < CLICK_SETTLE || !menu.getCarried().isEmpty()) {
					return Result.RUNNING;
				}
				if (!transferOne(ctx, menu) || inPhase > 20 * 20) {
					phase(ctx, Phase.CLOSE);
				}
			}
			case CLOSE -> {
				closeMenu(ctx);
				phase(ctx, Phase.BREAK_AIM);
			}
			case BREAK_AIM -> {
				if (!isShulkerBlock(ctx, placed)) {
					phase(ctx, Phase.COLLECT);
					return Result.RUNNING;
				}
				if (!selectBreakSlot(ctx)) {
					return inPhase > STEP_TIMEOUT ? fail(ctx, "no free hand slot to break the shulker box") : Result.RUNNING;
				}
				Vec3 c = Vec3.atCenterOf(placed);
				breakFace = Direction.getApproximateNearest(p.getEyePosition().subtract(c));
				Look.at(p, c);
				if (!actionDone) {
					actionDone = true; // break next tick, after the rotation reached the server
				} else {
					ctx.mc().gameMode.startDestroyBlock(placed, breakFace);
					phase(ctx, Phase.BREAK);
				}
			}
			case BREAK -> {
				if (!isShulkerBlock(ctx, placed)) {
					phase(ctx, Phase.COLLECT);
				} else if (inPhase > BREAK_TIMEOUT || !p.isWithinBlockInteractionRange(placed, 0.0)) {
					ctx.mc().gameMode.stopDestroyBlock();
					return fail(ctx, "could not break the shulker box");
				} else {
					Look.at(p, Vec3.atCenterOf(placed));
					ctx.mc().gameMode.continueDestroyBlock(placed, breakFace);
				}
			}
			case COLLECT -> {
				if (Shulkers.count(p) >= shulkersBefore) {
					BaritoneBridge.cancelAll();
					placed = null;
					message = (mode == Mode.FILL ? "stashed " : "took ") + moved + " stack" + (moved == 1 ? "" : "s")
							+ (mode == Mode.FILL ? " into a shulker box" : " out of a shulker box");
					Log.info("shulker: " + message);
					return Result.DONE;
				}
				if (inPhase > COLLECT_TIMEOUT) {
					BaritoneBridge.cancelAll();
					BlockPos at = placed;
					placed = null;
					return fail(ctx, "the shulker box dropped at " + at.toShortString() + " was not picked up");
				}
				var items = ctx.level().getEntities(p, new AABB(placed).inflate(4),
						e -> e instanceof ItemEntity ie && e.isAlive() && Shulkers.isShulker(ie.getItem()));
				if (!items.isEmpty() && (!actionDone || inPhase % 20 == 0)) {
					Entity it = items.get(0);
					actionDone = BaritoneBridge.goNear(it.blockPosition(), 0);
				}
			}
		}
		return Result.RUNNING;
	}

	/** One quick-move click; false when there is nothing more to move (or no room). */
	private boolean transferOne(BotContext ctx, ShulkerBoxMenu menu) {
		LocalPlayer p = ctx.player();
		if (mode == Mode.TAKE && (moved >= takeLimit || InventoryUtil.freeSlots(p) <= 1)) {
			return false; // always keep one slot free: the box itself has to fit back in when it is picked up
		}
		for (Slot slot : menu.slots) {
			boolean playerSlot = slot.container instanceof Inventory;
			if (!slot.hasItem() || playerSlot != (mode == Mode.FILL)) {
				continue;
			}
			ItemStack s = slot.getItem();
			if (!wanted.test(s) || Shulkers.isShulker(s)) {
				continue;
			}
			if (playerSlot && slot.getContainerSlot() == p.getInventory().getSelectedSlot() && s.isDamageableItem()) {
				continue; // never the tool in hand
			}
			int before = s.getCount();
			ctx.mc().gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, p);
			lastClick = ctx.tick();
			ItemStack after = slot.getItem();
			if ((after.isEmpty() ? 0 : after.getCount()) >= before) {
				return false; // no room on the other side
			}
			moved++;
			return true;
		}
		return false;
	}

	private static void closeMenu(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (p != null && p.containerMenu != p.inventoryMenu) {
			p.closeContainer();
		}
	}

	private static boolean isShulkerBlock(BotContext ctx, BlockPos pos) {
		return pos != null && ctx.level().getBlockState(pos).getBlock() instanceof ShulkerBoxBlock;
	}

	/** Best usable pickaxe, else a hotbar slot without a damageable item. */
	private static boolean selectBreakSlot(BotContext ctx) {
		LocalPlayer p = ctx.player();
		int best = -1;
		int bestTier = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			int t = ItemRanks.isPickaxe(Ids.of(s)) && ToolGuard.usable(s, ctx.cfg().toolLimits()) ? ItemRanks.pickaxeTier(Ids.of(s)) : 0;
			if (t > bestTier) {
				best = i;
				bestTier = t;
			}
		}
		if (best >= 0) {
			return InventoryUtil.select(ctx.mc(), p, best) >= 0;
		}
		for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
			ItemStack s = InventoryUtil.get(p, h);
			if (s.isEmpty() || !s.isDamageableItem()) {
				p.getInventory().setSelectedSlot(h);
				return true;
			}
		}
		return false;
	}

	private static BlockPos chooseSpot(BotContext ctx) {
		BlockPos me = ctx.player().blockPosition();
		BlockPos best = null;
		double bestScore = Double.MAX_VALUE;
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -2; dx <= 2; dx++) {
				for (int dz = -2; dz <= 2; dz++) {
					BlockPos q = me.offset(dx, dy, dz);
					if (freeSpot(ctx, q)) {
						double score = q.distSqr(me) + Math.abs(dy) * 2;
						if (score < bestScore) {
							bestScore = score;
							best = q.immutable();
						}
					}
				}
			}
		}
		return best;
	}

	/** Air with air above (the lid opens upward), a plain full block below, nobody in it, in reach, no farm zone near. */
	static boolean freeSpot(BotContext ctx, BlockPos q) {
		var level = ctx.level();
		LocalPlayer p = ctx.player();
		if (!level.getBlockState(q).isAir() || !level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()) {
			return false;
		}
		BlockState below = level.getBlockState(q.below());
		if (!below.isFaceSturdy(level, q.below(), Direction.UP) || !below.isCollisionShapeFullBlock(level, q.below())
				|| below.getBlock() instanceof BaseEntityBlock || below.getMenuProvider(level, q.below()) != null) {
			return false;
		}
		// a real floor around it, not a ledge: the box drops where it stood when broken and must not fall off
		int floor = 0;
		for (int ox = -1; ox <= 1; ox++) {
			for (int oz = -1; oz <= 1; oz++) {
				BlockPos f = q.below().offset(ox, 0, oz);
				if (level.getBlockState(f).isFaceSturdy(level, f, Direction.UP)) {
					floor++;
				}
			}
		}
		if (floor < 8) {
			return false;
		}
		if (dev.farmbot.protect.FarmProtection.nearAny(dev.farmbot.protect.FarmProtection.zones(), ctx.dimension(),
				q.getX() + 0.5, q.getY(), q.getZ() + 0.5)) {
			return false;
		}
		AABB box = new AABB(q).expandTowards(0, 0.5, 0);
		if (p.getBoundingBox().intersects(box) || !level.getEntitiesOfClass(LivingEntity.class, box).isEmpty()) {
			return false;
		}
		return p.isWithinBlockInteractionRange(q, -0.5) && p.isWithinBlockInteractionRange(q.below(), -0.5);
	}
}
