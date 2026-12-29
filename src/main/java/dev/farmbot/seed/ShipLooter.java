package dev.farmbot.seed;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * On an End City ship: knock the elytra out of its item frame, pick it up, then empty the ship's chests
 * into the inventory. Driven by {@link #tick}. Client thread only.
 */
final class ShipLooter {
	enum Result { RUNNING, DONE, FAILED }

	private enum Phase { FIND_FRAME, GO_FRAME, HIT_FRAME, PICKUP, NEXT_CHEST, GO_CHEST, OPEN_CHEST, TAKE, CLOSE, STASH, HEAD_GO, HEAD_SUPPORT, HEAD_BREAK, HEAD_PICKUP }

	private static final int STEP_TIMEOUT = 20 * 60;

	private final AABB area;
	private Phase phase = Phase.FIND_FRAME;
	private long phaseStart = -1;
	private long lastIssue;
	private long lastClick;
	private boolean clicked;
	private ItemFrame frame;
	private int elytraBefore;
	private boolean gotElytra;
	private final List<BlockPos> chests = new ArrayList<>();
	private boolean chestsListed;
	private BlockPos chest;
	private int stacks;
	private boolean inventoryFull;
	private String message = "";
	private BlockPos head;
	private boolean gotHead;
	private boolean headTried;
	private BlockPos headPos;
	private int headBreaks;
	private int resumes;
	private int stashRounds;
	private dev.farmbot.task.ShulkerSession stash;
	private Phase afterStash = Phase.NEXT_CHEST;

	/** Full inventory: pack loot into an empty shulker box, then go on with {@code then}. */
	private boolean startStash(BotContext ctx, Phase then) {
		LocalPlayer p = ctx.player();
		if (!ctx.cfg().useShulkers || stashRounds >= 6 || dev.farmbot.util.Shulkers.forFill(p) < 0
				|| !dev.farmbot.util.Shulkers.hasTripStashable(ctx)) {
			return false;
		}
		stashRounds++;
		afterStash = then;
		stash = new dev.farmbot.task.ShulkerSession(dev.farmbot.task.ShulkerSession.Mode.FILL,
				st -> dev.farmbot.util.Shulkers.tripStashable(ctx, st), 0);
		BaritoneBridge.cancelAll();
		phase(ctx, Phase.STASH);
		return true;
	}
	private int headsBefore;

	ShipLooter(EndCitySeed.City city) {
		this.area = new AABB(city.minX(), city.minY(), city.minZ(), city.maxX() + 1, city.maxY() + 1, city.maxZ() + 1).inflate(3);
	}

	/** After a pause (a fight, eating): the current step's timers start again. */
	void resume(BotContext ctx) {
		// the pause does not count, but repeated pauses must not keep a step alive for ever
		resumes++;
		if (resumes <= 20) {
			phaseStart = ctx.tick();
		}
		lastIssue = 0;
	}

	String message() {
		return message;
	}

	int stacks() {
		return stacks;
	}

	boolean gotElytra() {
		return gotElytra;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		clicked = false;
		lastIssue = 0;
	}

	Result tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (phaseStart < 0) {
			phaseStart = ctx.tick();
		}
		long inPhase = ctx.tick() - phaseStart;
		switch (phase) {
			case FIND_FRAME -> {
				if (InventoryUtil.freeSlots(p) == 0 && startStash(ctx, Phase.FIND_FRAME)) {
					Log.info("ship: inventory full - making room for the elytra first");
					return Result.RUNNING;
				}
				List<ItemFrame> frames = ctx.level().getEntitiesOfClass(ItemFrame.class, area, f -> f.isAlive() && f.getItem().is(Items.ELYTRA));
				if (!frames.isEmpty()) {
					frame = frames.get(0);
					phase(ctx, Phase.GO_FRAME);
				} else if (!droppedElytra(ctx).isEmpty()) {
					elytraBefore = InventoryUtil.count(p, Set.of(Items.ELYTRA));
					phase(ctx, Phase.PICKUP);
				} else if (inPhase > 20 * 30 && !ctx.level().getEntitiesOfClass(ItemFrame.class, area, f -> f.isAlive()).isEmpty()
						|| inPhase > 20 * 60) {
					message = "no elytra on this ship (already taken?)";
					phase(ctx, Phase.NEXT_CHEST);
				}
			}
			case GO_FRAME -> {
				if (!frame.isAlive() || !frame.getItem().is(Items.ELYTRA)) {
					phase(ctx, Phase.FIND_FRAME);
					return Result.RUNNING;
				}
				if (p.isWithinEntityInteractionRange(frame, -0.3) && p.hasLineOfSight(frame)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.HIT_FRAME);
				} else if (inPhase > STEP_TIMEOUT) {
					return fail("could not get to the elytra item frame at " + frame.blockPosition().toShortString());
				} else if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 20) {
					BaritoneBridge.goNear(frame.blockPosition(), 1);
					lastIssue = ctx.tick();
				}
			}
			case HIT_FRAME -> {
				Look.at(p, frame.position());
				if (!frame.isAlive() || !frame.getItem().is(Items.ELYTRA)) {
					elytraBefore = InventoryUtil.count(p, Set.of(Items.ELYTRA));
					phase(ctx, Phase.PICKUP);
				} else if (inPhase >= 2 && (!clicked || inPhase % 20 == 0)) {
					clicked = true;
					elytraBefore = InventoryUtil.count(p, Set.of(Items.ELYTRA));
					ctx.mc().gameMode.attack(p, frame);
					p.swing(InteractionHand.MAIN_HAND, p.getMainHandItem().getAttackAnimation(), false);
				} else if (inPhase > 20 * 10) {
					phase(ctx, Phase.GO_FRAME);
				}
			}
			case PICKUP -> {
				if (InventoryUtil.count(p, Set.of(Items.ELYTRA)) > elytraBefore) {
					gotElytra = true;
					BaritoneBridge.cancelAll();
					Log.info("ship: got the elytra");
					phase(ctx, Phase.NEXT_CHEST);
				} else if (inPhase > 20 * 30) {
					return fail("the elytra dropped but I could not pick it up");
				} else {
					List<ItemEntity> items = droppedElytra(ctx);
					if (!items.isEmpty() && (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 5)) {
						BaritoneBridge.goNear(items.get(0).blockPosition(), 0);
						lastIssue = ctx.tick();
					}
				}
			}
			case NEXT_CHEST -> {
				if (!chestsListed) {
					listChests(ctx);
					chestsListed = true;
				}
				if ((chests.isEmpty() || inventoryFull) && head == null && !headTried) {
					headTried = true;
					head = findHead(ctx);
					Log.info("ship: dragon head " + (head == null ? "not found" : "at " + head.toShortString()) + ", free slots " + InventoryUtil.freeSlots(p));
					if (head != null && InventoryUtil.freeSlots(p) > 0) {
						headPos = head;
						phase(ctx, Phase.HEAD_GO);
						return Result.RUNNING;
					}
					head = null;
				}
				if (chests.isEmpty() || inventoryFull) {
					BaritoneBridge.cancelAll();
					message = (gotElytra ? "Got the elytra" : (message.isEmpty() ? "No elytra" : message))
							+ ", looted " + stacks + " stack" + (stacks == 1 ? "" : "s") + " from the ship's chests"
							+ (gotHead ? " + the dragon head" : "")
							+ (inventoryFull ? " (inventory full - some loot left" + (dev.farmbot.util.Shulkers.forFill(ctx.player()) < 0
									? ", no empty shulker box left)" : ")") : "");
					return Result.DONE;
				}
				chest = chests.remove(0);
				phase(ctx, Phase.GO_CHEST);
			}
			case GO_CHEST -> {
				if (!(ctx.level().getBlockState(chest).getBlock() instanceof ChestBlock)) {
					phase(ctx, Phase.NEXT_CHEST);
				} else if (p.isWithinBlockInteractionRange(chest, -0.5) && !BaritoneBridge.isPathing()) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.OPEN_CHEST);
				} else if (inPhase > STEP_TIMEOUT) {
					Log.warn("ship: could not reach the chest at " + chest.toShortString());
					phase(ctx, Phase.NEXT_CHEST);
				} else if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 20) {
					BaritoneBridge.goAdjacent(chest);
					lastIssue = ctx.tick();
				}
			}
			case OPEN_CHEST -> {
				if (p.containerMenu instanceof ChestMenu) {
					lastClick = ctx.tick();
					phase(ctx, Phase.TAKE);
				} else if (!clicked || inPhase % 40 == 0) {
					clicked = true;
					Look.at(p, Vec3.atCenterOf(chest));
					ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND,
							new BlockHitResult(Vec3.atCenterOf(chest).add(0, 0.5, 0), Direction.UP, chest, false));
				} else if (inPhase > 20 * 8) {
					Log.warn("ship: the chest at " + chest.toShortString() + " did not open");
					phase(ctx, Phase.NEXT_CHEST);
				}
			}
			case TAKE -> {
				if (!(p.containerMenu instanceof ChestMenu menu)) {
					phase(ctx, Phase.NEXT_CHEST);
					return Result.RUNNING;
				}
				if (ctx.tick() - lastClick < 2 || !menu.getCarried().isEmpty()) {
					return Result.RUNNING;
				}
				Slot next = null;
				for (Slot s : menu.slots) {
					if (s.index < menu.getRowCount() * 9 && s.hasItem()) {
						next = s;
						break;
					}
				}
				if (next == null) {
					phase(ctx, Phase.CLOSE);
					return Result.RUNNING;
				}
				int before = next.getItem().getCount();
				ctx.mc().gameMode.handleContainerInput(menu.containerId, next.index, 0, ContainerInput.QUICK_MOVE, p);
				lastClick = ctx.tick();
				int after = next.hasItem() ? next.getItem().getCount() : 0;
				if (after >= before) {
					p.closeContainer();
					if (startStash(ctx, Phase.NEXT_CHEST)) {
						// inventory full: pack the loot into a shulker box, then come back to this chest
						chests.add(0, chest);
						return Result.RUNNING;
					}
					inventoryFull = true;
					phase(ctx, Phase.NEXT_CHEST);
				} else {
					stacks++;
				}
			}
			case STASH -> {
				var r = stash.tick(ctx);
				if (r == dev.farmbot.task.ShulkerSession.Result.RUNNING) {
					return Result.RUNNING;
				}
				if (r == dev.farmbot.task.ShulkerSession.Result.FAILED || stash.moved() == 0) {
					Log.warn("ship: could not make room (" + stash.message() + ")");
					inventoryFull = true;
					chests.clear();
					stashRounds = 6; // no more tries
					afterStash = afterStash == Phase.FIND_FRAME ? Phase.FIND_FRAME : Phase.NEXT_CHEST;
				}
				stash = null;
				phase(ctx, afterStash);
			}
			case HEAD_GO -> {
				// carefully along the deck to the bow (Baritone: no parkour, no falls over the void)
				if (!isHead(ctx, head)) {
					phase(ctx, Phase.HEAD_PICKUP);
				} else if (p.isWithinBlockInteractionRange(head, -0.5) && p.onGround() && !BaritoneBridge.isPathing()) {
					BaritoneBridge.cancelAll();
					headsBefore = InventoryUtil.count(p, Set.of(Items.DRAGON_HEAD));
					Log.info("ship: at the dragon head (I am at " + p.blockPosition().toShortString() + ")");
					phase(ctx, Phase.HEAD_SUPPORT);
				} else if (inPhase > STEP_TIMEOUT) {
					Log.warn("ship: could not reach the dragon head at " + head.toShortString());
					head = null;
					phase(ctx, Phase.NEXT_CHEST);
				} else if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 20) {
					BaritoneBridge.goAdjacent(head);
					lastIssue = ctx.tick();
				}
			}
			case HEAD_SUPPORT -> {
				// the head sits on the bow over open air: a small 3x3 platform under it first, or its drop falls off the ship
				BlockPos next = null;
				for (int ox = -1; ox <= 1 && next == null; ox++) {
					for (int oz = -1; oz <= 1 && next == null; oz++) {
						BlockPos c = head.below().offset(ox, 0, oz);
						if (ctx.level().getBlockState(c).isAir() && !p.getBoundingBox().intersects(new AABB(c))
								&& p.isWithinBlockInteractionRange(c, -0.3) && supportFace(ctx, c) != null) {
							next = c;
						}
					}
				}
				if (next == null || inPhase > 20 * 8) {
					phase(ctx, Phase.HEAD_BREAK);
				} else if (inPhase % 4 == 1) {
					int slot = InventoryUtil.find(p, st -> BaritoneBridge.throwawayItems().contains(st.getItem()));
					if (slot < 0) {
						phase(ctx, Phase.HEAD_BREAK);
					} else if (InventoryUtil.select(ctx.mc(), p, slot) >= 0) {
						BlockHitResult hit = supportFace(ctx, next);
						Look.at(p, hit.getLocation());
						ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND, hit);
					}
				}
			}
			case HEAD_BREAK -> {
				if (!isHead(ctx, head)) {
					ctx.mc().gameMode.stopDestroyBlock();
					Log.info("ship: dragon head broken");
					phase(ctx, Phase.HEAD_PICKUP);
					headBreaks++;
				} else if (inPhase > 20 * 6) {
					ctx.mc().gameMode.stopDestroyBlock();
					Log.warn("ship: could not break the dragon head");
					head = null;
					phase(ctx, Phase.NEXT_CHEST);
				} else {
					Look.at(p, Vec3.atCenterOf(head));
					Direction face = Direction.getApproximateNearest(p.getEyePosition().subtract(Vec3.atCenterOf(head)));
					if (inPhase == 1) {
						ctx.mc().gameMode.startDestroyBlock(head, face);
					} else if (inPhase > 1) {
						ctx.mc().gameMode.continueDestroyBlock(head, face);
					}
				}
			}
			case HEAD_PICKUP -> {
				if (isHead(ctx, headPos) && headBreaks < 4) {
					Log.info("ship: the server put the dragon head back - breaking it again");
					head = headPos;
					phase(ctx, Phase.HEAD_GO);
					return Result.RUNNING;
				}
				if (InventoryUtil.count(p, Set.of(Items.DRAGON_HEAD)) > headsBefore) {
					gotHead = true;
					BaritoneBridge.cancelAll();
					Log.info("ship: got the dragon head");
					head = null;
					phase(ctx, Phase.NEXT_CHEST);
				} else if (inPhase > 20 * 20) {
					Log.warn("ship: the dragon head dropped but was not picked up (fell off the ship?)");
					BaritoneBridge.cancelAll();
					head = null;
					phase(ctx, Phase.NEXT_CHEST);
				} else {
					List<ItemEntity> items = ctx.level().getEntitiesOfClass(ItemEntity.class, new AABB(headPos).inflate(12),
							e -> e.isAlive() && e.getItem().is(Items.DRAGON_HEAD));
					if (inPhase % 40 == 0) {
						Log.info("ship: looking for the dropped head near " + headPos.toShortString() + ": " + items.size() + " item(s), any items "
								+ ctx.level().getEntitiesOfClass(ItemEntity.class, new AABB(headPos).inflate(12), e -> true).stream()
										.map(e -> e.getItem().getItem() + "@" + e.blockPosition().toShortString()).toList());
					}
					if (!items.isEmpty() && (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 4)) {
						ItemEntity it = items.get(0);
						if (ctx.tick() % 40 == 0) {
							Log.info("ship: dragon head item at " + it.position() + " onGround=" + it.onGround());
						}
						// it lies where the head was (now on the little platform): walk right onto that block
						BaritoneBridge.goTo(it.blockPosition());
						lastIssue = ctx.tick();
					}
				}
			}
			case CLOSE -> {
				if (p.containerMenu != p.inventoryMenu) {
					p.closeContainer();
				}
				phase(ctx, Phase.NEXT_CHEST);
			}
		}
		return Result.RUNNING;
	}

	private List<ItemEntity> droppedElytra(BotContext ctx) {
		return ctx.level().getEntitiesOfClass(ItemEntity.class, area, e -> e.isAlive() && e.getItem().is(Items.ELYTRA));
	}

	/** A click on a solid neighbour's face that places a block into {@code cell}, or null. */
	private static BlockHitResult supportFace(BotContext ctx, BlockPos cell) {
		for (Direction d : Direction.values()) {
			BlockPos n = cell.relative(d);
			var st = ctx.level().getBlockState(n);
			if (!st.isAir() && !st.getCollisionShape(ctx.level(), n).isEmpty() && !isHead(ctx, n)) {
				Direction face = d.getOpposite();
				Vec3 at = Vec3.atCenterOf(n).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
				return new BlockHitResult(at, face, n, false);
			}
		}
		return null;
	}

	private static boolean isHead(BotContext ctx, BlockPos q) {
		var b = ctx.level().getBlockState(q).getBlock();
		return b == net.minecraft.world.level.block.Blocks.DRAGON_HEAD || b == net.minecraft.world.level.block.Blocks.DRAGON_WALL_HEAD;
	}

	private BlockPos findHead(BotContext ctx) {
		return BlockPos.betweenClosedStream(BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))
				.filter(q -> isHead(ctx, q)).map(BlockPos::immutable).findFirst().orElse(null);
	}

	private void listChests(BotContext ctx) {
		BlockPos.betweenClosedStream(BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))
				.filter(q -> ctx.level().getBlockState(q).getBlock() instanceof ChestBlock)
				.map(BlockPos::immutable)
				.forEach(chests::add);
		Vec3 me = ctx.player().position();
		chests.sort(Comparator.comparingDouble(q -> q.distToCenterSqr(me)));
		Log.info("ship: " + chests.size() + " chest(s)");
	}

	private Result fail(String why) {
		BaritoneBridge.cancelAll();
		message = why;
		Log.warn("ship: " + why);
		return Result.FAILED;
	}
}
