package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Box;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.CropRules;
import dev.farmbot.logic.Events;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Harvests fully grown wheat, carrots, potatoes and beetroots inside the marked field, replants the
 * same crop and picks up the drops. Crops are broken by hand (they break instantly) so no tool wears.
 * Movement uses Baritone in "gentle" mode (no breaking/placing, no sprint-jumping) to avoid trampling
 * farmland. A pass ends when nothing is left to do; {@code farm N} runs N passes, waiting for regrowth.
 */
public final class FarmTask extends WorkTask {
	private enum Phase { SCAN, MOVE, AIM, ACT, WAIT }

	private static final int MOVE_TIMEOUT = 20 * 30;
	private static final int REGROW_POLL = 100;

	private final Box field;
	private Phase phase = Phase.SCAN;
	private long phaseStart;
	private BlockPos target;
	private boolean targetIsItem;
	private boolean replanting;
	private Entity itemTarget;
	private int pass;
	private int harvested;
	private int replanted;
	private int passHarvested;
	private int passReplanted;
	private final Map<BlockPos, String> lastCrop = new HashMap<>();
	private final Set<BlockPos> skip = new HashSet<>();
	private boolean goalIssued;
	private long lastProgress;
	/** Crop positions (one above farmland), found by an incremental scan of the field. */
	private final java.util.LinkedHashSet<BlockPos> plots = new java.util.LinkedHashSet<>();
	private final java.util.LinkedHashSet<BlockPos> scanning = new java.util.LinkedHashSet<>();
	private long scanCursor;
	private long lastFullScan = Long.MIN_VALUE;
	private boolean scannedOnce;
	private static final int SCAN_BUDGET = 16384;
	private static final int RESCAN_TICKS = 20 * 30;

	/** Scans up to SCAN_BUDGET positions of the field for farmland; returns true once a full scan finished. */
	private boolean scanStep(BotContext ctx) {
		long vol = field.volume();
		int n = 0;
		var m = new BlockPos.MutableBlockPos();
		while (scanCursor < vol && n++ < SCAN_BUDGET) {
			int[] c = field.at(scanCursor++);
			m.set(c[0], c[1], c[2]);
			if (ctx.level().getBlockState(m).getBlock() == Blocks.FARMLAND) {
				scanning.add(m.above().immutable());
			}
		}
		if (scanCursor >= vol) {
			plots.clear();
			plots.addAll(scanning);
			scanning.clear();
			scanCursor = 0;
			lastFullScan = ctx.tick();
			scannedOnce = true;
			return true;
		}
		return false;
	}

	public FarmTask(BotCommand command, Box field) {
		super(command);
		this.field = field;
	}

	@Override
	public boolean gathers() {
		return true;
	}

	@Override
	public boolean gentle() {
		return true;
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (!field.dimension().equals(ctx.dimension())) {
			return TaskStatus.failed("the field is in " + field.dimension());
		}
		lastProgress = ctx.tick();
		phase(ctx, Phase.SCAN);
		return TaskStatus.RUNNING;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		goalIssued = false;
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		if (phase != Phase.WAIT && ctx.tick() - lastProgress > ctx.cfg().taskStallSeconds * 20L) {
			return TaskStatus.failed("no progress for " + ctx.cfg().taskStallSeconds + "s");
		}
		switch (phase) {
			case SCAN -> {
				if (!scannedOnce || ctx.tick() - lastFullScan > RESCAN_TICKS) {
					if (!scanStep(ctx) && !scannedOnce) {
						return TaskStatus.RUNNING; // first scan spread over ticks
					}
				}
				if (findItem(ctx) || findCrop(ctx)) {
					phase(ctx, Phase.MOVE);
					return TaskStatus.RUNNING;
				}
				// pass finished
				pass++;
				Log.event(Events.Type.FARMED, "pass=" + pass + " harvested=" + passHarvested + " replanted=" + passReplanted);
				passHarvested = 0;
				passReplanted = 0;
				skip.clear();
				if (pass >= command.count()) {
					return TaskStatus.done("harvested=" + harvested + " replanted=" + replanted + " passes=" + pass);
				}
				BaritoneBridge.cancelAll();
				phase(ctx, Phase.WAIT);
				return TaskStatus.RUNNING;
			}
			case WAIT -> {
				lastProgress = ctx.tick(); // waiting for growth is not a stall
				if (ctx.tick() - phaseStart >= REGROW_POLL) {
					if (findCrop(ctx) || findItem(ctx)) {
						phase(ctx, Phase.MOVE);
					} else {
						phaseStart = ctx.tick();
					}
				}
				return TaskStatus.RUNNING;
			}
			case MOVE -> {
				if (targetIsItem) {
					if (itemTarget == null || !itemTarget.isAlive()) {
						phase(ctx, Phase.SCAN); // picked up
						return TaskStatus.RUNNING;
					}
					if (!goalIssued) {
						goalIssued = BaritoneBridge.goNear(itemTarget.blockPosition(), 0);
					}
				} else {
					BlockPos reach = replanting ? target.below() : target;
					if (ctx.player().isWithinBlockInteractionRange(reach, -0.5)) {
						BaritoneBridge.cancelAll();
						phase(ctx, Phase.AIM);
						return TaskStatus.RUNNING;
					}
					if (!goalIssued) {
						goalIssued = BaritoneBridge.goNear(target, 1);
					}
				}
				if (ctx.tick() - phaseStart > MOVE_TIMEOUT || ctx.tick() - phaseStart > 60 && !BaritoneBridge.isGoalActive()) {
					if (target != null) {
						skip.add(target);
					}
					phase(ctx, Phase.SCAN);
				}
				return TaskStatus.RUNNING;
			}
			case AIM -> {
				Vec3 at = replanting ? new Vec3(target.getX() + 0.5, target.getY(), target.getZ() + 0.5) : Vec3.atCenterOf(target);
				Look.at(ctx.player(), at);
				if (ctx.tick() > phaseStart) {
					phase(ctx, Phase.ACT);
				}
				return TaskStatus.RUNNING;
			}
			case ACT -> {
				act(ctx);
				phase(ctx, Phase.SCAN);
				return TaskStatus.RUNNING;
			}
		}
		return TaskStatus.RUNNING;
	}

	private void act(BotContext ctx) {
		var p = ctx.player();
		BlockState state = ctx.level().getBlockState(target);
		if (!replanting) {
			if (!(state.getBlock() instanceof CropBlock crop) || !crop.isMaxAge(state)) {
				return;
			}
			String id = Ids.of(state.getBlock());
			// break with a seed / non-tool in hand so no tool loses durability (crops break instantly)
			selectNonTool(ctx);
			if (ctx.mc().gameMode.startDestroyBlock(target, Direction.UP)) {
				harvested++;
				passHarvested++;
				lastProgress = ctx.tick();
				lastCrop.put(target.immutable(), id);
			}
			return;
		}
		String cropId = lastCrop.get(target);
		String seed = cropId == null ? null : CropRules.seedFor(cropId);
		if (seed == null || !state.isAir() || ctx.level().getBlockState(target.below()).getBlock() != Blocks.FARMLAND) {
			return;
		}
		int slot = InventoryUtil.find(p, s -> Ids.of(s).equals(seed));
		if (slot < 0 || InventoryUtil.select(ctx.mc(), p, slot) < 0 || !Ids.of(p.getMainHandItem()).equals(seed)) {
			return;
		}
		BlockPos soil = target.below();
		Vec3 hit = new Vec3(soil.getX() + 0.5, soil.getY() + 1.0, soil.getZ() + 0.5);
		if (ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, soil, false)).consumesAction()) {
			replanted++;
			passReplanted++;
			lastProgress = ctx.tick();
		}
	}

	private static void selectNonTool(BotContext ctx) {
		ItemStack held = ctx.player().getMainHandItem();
		if (held.isEmpty() || !held.isDamageableItem()) {
			return;
		}
		for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
			ItemStack s = InventoryUtil.get(ctx.player(), h);
			if (s.isEmpty() || !s.isDamageableItem()) {
				ctx.player().getInventory().setSelectedSlot(h);
				return;
			}
		}
	}

	/** Nearest mature crop, or empty farmland where a crop was harvested and the seed is carried. */
	private boolean findCrop(BotContext ctx) {
		BlockPos me = ctx.player().blockPosition();
		BlockPos best = null;
		boolean bestReplant = false;
		double bestD = Double.MAX_VALUE;
		for (BlockPos p : plots) {
			if (skip.contains(p)) {
				continue;
			}
			BlockState s = ctx.level().getBlockState(p);
			boolean harvest = s.getBlock() instanceof CropBlock crop && CropRules.isCrop(Ids.of(s.getBlock())) && crop.isMaxAge(s);
			boolean replant = false;
			if (!harvest && s.isAir() && lastCrop.containsKey(p)) {
				String seed = CropRules.seedFor(lastCrop.get(p));
				replant = seed != null && InventoryUtil.find(ctx.player(), st -> Ids.of(st).equals(seed)) >= 0;
			}
			if (!harvest && !replant) {
				continue;
			}
			double d = p.distSqr(me) - (replant ? 4 : 0); // replant right after harvesting nearby
			if (d < bestD) {
				bestD = d;
				best = p.immutable();
				bestReplant = replant;
			}
		}
		if (best == null) {
			return false;
		}
		target = best;
		replanting = bestReplant;
		targetIsItem = false;
		return true;
	}

	/** Nearest dropped crop item inside the field. */
	private boolean findItem(BotContext ctx) {
		AABB box = new AABB(field.minX(), field.minY(), field.minZ(), field.maxX() + 1, field.maxY() + 1, field.maxZ() + 1);
		List<Entity> items = ctx.level().getEntities(ctx.player(), box,
				e -> e instanceof ItemEntity ie && e.isAlive() && CropRules.PRODUCE.contains(Ids.of(ie.getItem()))
						&& !skip.contains(e.blockPosition()));
		if (items.isEmpty() || InventoryUtil.freeSlots(ctx.player()) == 0) {
			return false;
		}
		Entity best = null;
		double bestD = Double.MAX_VALUE;
		for (Entity e : items) {
			double d = e.distanceToSqr(ctx.player());
			if (d < bestD) {
				bestD = d;
				best = e;
			}
		}
		itemTarget = best;
		target = best.blockPosition();
		targetIsItem = true;
		return true;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		phase(ctx, Phase.SCAN);
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	public String progress() {
		return "pass " + Math.min(pass + 1, command.count()) + "/" + command.count() + ", harvested " + harvested + ", replanted "
				+ replanted + (phase == Phase.WAIT ? " (waiting for crops to grow)" : "");
	}
}
