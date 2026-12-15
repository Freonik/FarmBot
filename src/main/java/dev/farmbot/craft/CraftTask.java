package dev.farmbot.craft;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.HomeZone;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.ToolGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Crafts an item (or the best affordable tool of a class) from the inventory, taking missing
 * materials from the chests near home once. 2x2 recipes use the inventory grid; 3x3 recipes use a
 * crafting table near the bot, or one placed from the inventory (never in a field or pen) and broken
 * and picked up again afterwards (a table placed inside the home zone stays there, because FarmBot
 * never breaks blocks there).
 *
 * <p>Suspension (survival) closes any open grid/container at once - the server returns grid and cursor
 * items - and the task re-plans from the real inventory when it resumes.
 */
public final class CraftTask extends WorkTask {
	private enum Phase {
		PLAN, WITHDRAW, EXEC, CRAFT, TABLE, HOME_FOR_TABLE, WALK_TABLE, AIM_TABLE, OPEN_TABLE, PLACE_SELECT, PLACE_AIM, PLACE_USE,
		FINISH, BREAK_AIM, BREAK, COLLECT
	}

	private static final int TABLE_SEARCH_RADIUS = 12;
	private static final int WALK_TIMEOUT = 20 * 60;
	private static final int OPEN_TIMEOUT = 40;
	private static final int PLACE_TIMEOUT = 40;
	private static final int BREAK_TIMEOUT = 20 * 15;
	private static final int COLLECT_TIMEOUT = 20 * 6;
	private static final int MAX_PLANS = 6;

	private final CraftCommand.Request request;
	/** Auto-replace: minimum tier index the replacement must have; -1 for a manual craft. */
	private final int minTier;
	/** Auto-replace for cobwebs: shears, else a sword. */
	private final boolean shearsOrSword;
	private final boolean auto;

	private Phase phase = Phase.PLAN;
	private long phaseStart;
	private boolean actionDone;
	private String targetId;
	private int goal = -1;
	private List<CraftPlanner.Step> steps = List.of();
	private int stepIdx;
	private int plans;
	private boolean replanAfterResume;
	private WithdrawProcess withdraw;
	private boolean withdrawn;
	private GridCrafter crafter;
	private int craftMenuId = -1;
	private BlockPos table;
	private BlockPos placedTable;
	private BlockPos placeSpot;
	private Direction breakFace = Direction.UP;
	private int tablesBefore;
	private String result;
	private String status = "planning";

	private CraftTask(BotCommand command, CraftCommand.Request request, int minTier, boolean shearsOrSword, boolean auto) {
		super(command);
		this.request = request;
		this.minTier = minTier;
		this.shearsOrSword = shearsOrSword;
		this.auto = auto;
	}

	/** {@code craft <item> [count]} from the owner. */
	public static CraftTask manual(BotCommand command, CraftCommand.Request request) {
		return new CraftTask(command, request, -1, false, false);
	}

	/**
	 * Replacement for a retired tool; {@code resume} is the interrupted task's command, run again after
	 * a successful craft (it is also what a death resume restarts).
	 *
	 * @param tool    "pickaxe", "axe", "shovel", "sword" or "shears" (shears, else a sword)
	 * @param minTier minimum tier index (0 wooden .. 3 diamond)
	 */
	public static CraftTask replacement(BotCommand resume, String tool, int minTier) {
		boolean shears = tool.equals("shears");
		return new CraftTask(resume, new CraftCommand.Request(shears ? "minecraft:shears" : tool, 1, !shears), minTier, shears, true);
	}

	public boolean isAuto() {
		return auto;
	}

	@Override
	public String name() {
		return auto ? "craft replacement " + (shearsOrSword ? "shears/sword" : request.item()) + " (then " + command.describe() + ")"
				: request.describe();
	}

	@Override
	public String progress() {
		return status;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		actionDone = false;
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (!request.bestTier()) {
			targetId = request.item();
			goal = countTarget(ctx) + request.count();
		}
		phase(ctx, Phase.PLAN);
		return TaskStatus.RUNNING;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
		if (ctx.mc().gameMode != null && ctx.mc().gameMode.isDestroying()) {
			ctx.mc().gameMode.stopDestroyBlock();
		}
		if (withdraw != null && phase == Phase.WITHDRAW) {
			withdraw.interrupt(ctx);
		}
		closeMenus(ctx);
		crafter = null;
	}

	@Override
	protected void onResume(BotContext ctx) {
		if (phase == Phase.WITHDRAW) {
			phaseStart = ctx.tick();
		} else if (finalMessage != null) {
			phase(ctx, Phase.FINISH); // outcome known: only the table pick-up is left
		} else {
			replanAfterResume = true;
			phase(ctx, Phase.PLAN);
		}
	}

	@Override
	public void stop(BotContext ctx) {
		if (withdraw != null) {
			withdraw.abort(ctx);
		}
		BaritoneBridge.cancelAll();
		if (ctx.mc().gameMode != null && ctx.mc().gameMode.isDestroying()) {
			ctx.mc().gameMode.stopDestroyBlock();
		}
		closeMenus(ctx);
		if (placedTable != null && ctx.level().getBlockState(placedTable).getBlock() == Blocks.CRAFTING_TABLE) {
			Log.info("craft: left the crafting table at " + placedTable.toShortString());
		}
	}

	/** Closes a crafting table/chest, and returns anything in the 2x2 grid or on the cursor. */
	private static void closeMenus(BotContext ctx) {
		var p = ctx.player();
		boolean gridUsed = false;
		for (int s = 0; s <= 4; s++) {
			if (p.inventoryMenu.getSlot(s).hasItem()) {
				gridUsed = true;
			}
		}
		if (p.containerMenu != p.inventoryMenu || gridUsed || !p.containerMenu.getCarried().isEmpty()) {
			p.closeContainer(); // the server puts grid and cursor items back into the inventory
		}
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		var p = ctx.player();
		switch (phase) {
			case PLAN -> {
				return plan(ctx);
			}
			case WITHDRAW -> {
				status = withdraw.describe();
				TaskStatus st = withdraw.tick(ctx);
				if (st.state() == TaskStatus.State.FAILED) {
					return finish(ctx, false, st.message());
				}
				if (st.state() == TaskStatus.State.DONE) {
					withdrawn = true;
					phase(ctx, Phase.PLAN);
				}
				return TaskStatus.RUNNING;
			}
			case EXEC -> {
				if (stepIdx >= steps.size()) {
					phase(ctx, Phase.PLAN); // re-plan: checks the goal against the real inventory
					return TaskStatus.RUNNING;
				}
				CraftPlanner.Step step = steps.get(stepIdx);
				AbstractContainerMenu menu = p.containerMenu;
				if (menu instanceof CraftingMenu cm) {
					return beginCraft(ctx, step, cm, 3);
				}
				if (!step.recipe().fits2x2()) {
					phase(ctx, Phase.TABLE);
					return TaskStatus.RUNNING;
				}
				if (menu != p.inventoryMenu) {
					p.closeContainer();
					return TaskStatus.RUNNING;
				}
				if (!InventoryUtil.canClick(p) || p.isUsingItem()) {
					if (ctx.tick() - phaseStart > 100) {
						return finish(ctx, false, "the inventory is busy (item on the cursor)");
					}
					return TaskStatus.RUNNING;
				}
				return beginCraft(ctx, step, menu, 2);
			}
			case CRAFT -> {
				AbstractContainerMenu menu = p.containerMenu;
				if (crafter == null || menu.containerId != craftMenuId) {
					return finish(ctx, false, "the crafting grid was closed by someone else");
				}
				GridCrafter.Result r = crafter.tick(ctx, menu);
				if (r == GridCrafter.Result.DONE) {
					Log.info("craft: made " + crafter.crafted() * steps.get(stepIdx).recipe().outputCount() + " "
							+ steps.get(stepIdx).recipe().output());
					crafter = null;
					stepIdx++;
					phase(ctx, Phase.EXEC);
				} else if (r == GridCrafter.Result.FAILED) {
					String why = crafter.error();
					crafter = null;
					return finish(ctx, false, why);
				}
				return TaskStatus.RUNNING;
			}
			case TABLE -> {
				if (p.containerMenu != p.inventoryMenu) {
					p.closeContainer();
				}
				table = findTable(ctx);
				if (table != null) {
					phase(ctx, Phase.WALK_TABLE);
				} else if (dev.farmbot.protect.FarmProtection.nearAnyZone(ctx)) {
					// at a protected farm a table is never placed: craft at home (walking there without breaking)
					var h = ctx.cfg().home;
					if (h == null || !ctx.inHomeDimension()) {
						return finish(ctx, false, "a crafting table is needed but I am at a protected farm and have no home here to craft at");
					}
					phase(ctx, Phase.HOME_FOR_TABLE);
				} else if (InventoryUtil.find(p, s -> Ids.of(s).equals("minecraft:crafting_table")) >= 0) {
					phase(ctx, Phase.PLACE_SELECT);
				} else {
					return finish(ctx, false, "no crafting table nearby and none in the inventory");
				}
				return TaskStatus.RUNNING;
			}
			case HOME_FOR_TABLE -> {
				status = "walking home to craft (no table at the farm)";
				var h = ctx.cfg().home;
				BlockPos home = new BlockPos(h.x(), h.y(), h.z());
				if (p.blockPosition().closerThan(home, 4) && !dev.farmbot.protect.FarmProtection.nearAnyZone(ctx)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.TABLE);
				} else if (!actionDone) {
					actionDone = BaritoneBridge.goNear(home, 2);
					if (!actionDone) {
						return finish(ctx, false, "Baritone unavailable");
					}
				} else if (ctx.tick() - phaseStart > WALK_TIMEOUT || ctx.tick() - phaseStart > 60 && !BaritoneBridge.isGoalActive()) {
					if (dev.farmbot.protect.FarmProtection.nearAnyZone(ctx)) {
						return finish(ctx, false, "cannot walk away from the protected farm without breaking blocks - not crafting here");
					}
					phase(ctx, Phase.TABLE);
				}
				return TaskStatus.RUNNING;
			}
			case WALK_TABLE -> {
				status = "walking to the crafting table";
				if (ctx.level().getBlockState(table).getBlock() != Blocks.CRAFTING_TABLE) {
					phase(ctx, Phase.TABLE);
				} else if (p.isWithinBlockInteractionRange(table, -0.5)) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.AIM_TABLE);
				} else if (!actionDone) {
					actionDone = BaritoneBridge.goAdjacent(table);
					if (!actionDone) {
						return finish(ctx, false, "Baritone unavailable");
					}
				} else if (ctx.tick() - phaseStart > WALK_TIMEOUT || ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (p.isWithinBlockInteractionRange(table, 0.0)) {
						phase(ctx, Phase.AIM_TABLE);
					} else {
						return finish(ctx, false, "cannot reach the crafting table at " + table.toShortString());
					}
				}
				return TaskStatus.RUNNING;
			}
			case AIM_TABLE -> {
				Look.at(p, Vec3.atCenterOf(table)); // open next tick, after the rotation reached the server
				if (ctx.tick() > phaseStart) {
					phase(ctx, Phase.OPEN_TABLE);
				}
				return TaskStatus.RUNNING;
			}
			case OPEN_TABLE -> {
				if (p.containerMenu instanceof CraftingMenu) {
					phase(ctx, Phase.EXEC);
				} else if (!actionDone) {
					if (!InventoryUtil.canClick(p)) {
						return TaskStatus.RUNNING;
					}
					actionDone = true;
					Vec3 center = Vec3.atCenterOf(table);
					Direction face = Direction.getApproximateNearest(p.getEyePosition().subtract(center));
					Vec3 hit = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
					ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, table, false));
				} else if (ctx.tick() - phaseStart > OPEN_TIMEOUT) {
					return finish(ctx, false, "the crafting table at " + table.toShortString() + " did not open");
				}
				return TaskStatus.RUNNING;
			}
			case PLACE_SELECT -> {
				status = "placing a crafting table";
				if (placeSpot == null || !freeSpot(ctx, placeSpot)) {
					placeSpot = chooseSpot(ctx);
					if (placeSpot == null) {
						return finish(ctx, false, "no free spot to place a crafting table here (never in a field or pen)");
					}
				}
				int slot = InventoryUtil.find(p, s -> Ids.of(s).equals("minecraft:crafting_table"));
				if (slot < 0) {
					return finish(ctx, false, "the crafting table is gone from the inventory");
				}
				if (InventoryUtil.select(ctx.mc(), p, slot) >= 0 && Ids.of(p.getMainHandItem()).equals("minecraft:crafting_table")) {
					phase(ctx, Phase.PLACE_AIM);
				} else if (ctx.tick() - phaseStart > PLACE_TIMEOUT) {
					return finish(ctx, false, "could not take the crafting table into the hand");
				}
				return TaskStatus.RUNNING;
			}
			case PLACE_AIM -> {
				Look.at(p, Vec3.atBottomCenterOf(placeSpot)); // the top face of the block below; place next tick
				if (ctx.tick() > phaseStart) {
					phase(ctx, Phase.PLACE_USE);
				}
				return TaskStatus.RUNNING;
			}
			case PLACE_USE -> {
				if (ctx.level().getBlockState(placeSpot).getBlock() == Blocks.CRAFTING_TABLE) {
					placedTable = placeSpot; // confirmed by the block state
					table = placeSpot;
					Log.info("craft: placed a crafting table at " + placeSpot.toShortString());
					phase(ctx, Phase.AIM_TABLE);
				} else if (!actionDone) {
					if (!Ids.of(p.getMainHandItem()).equals("minecraft:crafting_table") || !freeSpot(ctx, placeSpot)) {
						phase(ctx, Phase.PLACE_SELECT);
						return TaskStatus.RUNNING;
					}
					actionDone = true;
					// remembered as soon as the click is sent (an interruption right after must not lose it); every
					// later use checks the block state, so a failed placement never breaks anything
					placedTable = placeSpot;
					ctx.mc().gameMode.useItemOn(p, InteractionHand.MAIN_HAND,
							new BlockHitResult(Vec3.atBottomCenterOf(placeSpot), Direction.UP, placeSpot.below(), false));
				} else if (ctx.tick() - phaseStart > PLACE_TIMEOUT) {
					return finish(ctx, false, "placing the crafting table at " + placeSpot.toShortString() + " failed");
				}
				return TaskStatus.RUNNING;
			}
			case FINISH -> {
				closeMenus(ctx);
				if (placedTable == null || ctx.level().getBlockState(placedTable).getBlock() != Blocks.CRAFTING_TABLE) {
					placedTable = null;
					return end(ctx);
				}
				if (inHomeZone(ctx, placedTable)) {
					note("left the crafting table at " + placedTable.toShortString() + " (home zone: FarmBot does not break blocks there)");
					placedTable = null;
					return end(ctx);
				}
				if (!p.isWithinBlockInteractionRange(placedTable, -0.5)) {
					// e.g. a survival action moved the bot away: walk back to pick the table up
					if (!actionDone) {
						actionDone = BaritoneBridge.goAdjacent(placedTable);
					}
					if (!actionDone || ctx.tick() - phaseStart > WALK_TIMEOUT
							|| ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
						BaritoneBridge.cancelAll();
						note("left the crafting table at " + placedTable.toShortString());
						placedTable = null;
						return end(ctx);
					}
					status = "walking back to the crafting table";
					return TaskStatus.RUNNING;
				}
				BaritoneBridge.cancelAll();
				status = "picking the crafting table up";
				phase(ctx, Phase.BREAK_AIM);
				return TaskStatus.RUNNING;
			}
			case BREAK_AIM -> {
				if (!selectBreakSlot(ctx)) {
					if (ctx.tick() - phaseStart > PLACE_TIMEOUT) {
						note("left the crafting table at " + placedTable.toShortString() + " (no free hand slot)");
						placedTable = null;
						return end(ctx);
					}
					return TaskStatus.RUNNING;
				}
				Vec3 c = Vec3.atCenterOf(placedTable);
				breakFace = Direction.getApproximateNearest(p.getEyePosition().subtract(c));
				Look.at(p, c);
				if (!actionDone) {
					actionDone = true; // break on a later tick, after the rotation reached the server
				} else {
					tablesBefore = InventoryUtil.count(p, java.util.Set.of(net.minecraft.world.item.Items.CRAFTING_TABLE));
					ctx.mc().gameMode.startDestroyBlock(placedTable, breakFace);
					phase(ctx, Phase.BREAK);
				}
				return TaskStatus.RUNNING;
			}
			case BREAK -> {
				if (ctx.level().getBlockState(placedTable).getBlock() != Blocks.CRAFTING_TABLE) {
					phase(ctx, Phase.COLLECT);
				} else if (ctx.tick() - phaseStart > BREAK_TIMEOUT || !p.isWithinBlockInteractionRange(placedTable, 0.0)
						|| !breakToolOk(ctx)) {
					ctx.mc().gameMode.stopDestroyBlock();
					note("left the crafting table at " + placedTable.toShortString() + " (could not break it)");
					placedTable = null;
					return end(ctx);
				} else {
					Look.at(p, Vec3.atCenterOf(placedTable));
					ctx.mc().gameMode.continueDestroyBlock(placedTable, breakFace);
				}
				return TaskStatus.RUNNING;
			}
			case COLLECT -> {
				int now = InventoryUtil.count(p, java.util.Set.of(net.minecraft.world.item.Items.CRAFTING_TABLE));
				if (now > tablesBefore || ctx.tick() - phaseStart > COLLECT_TIMEOUT) {
					if (now <= tablesBefore) {
						note("the crafting table dropped at " + placedTable.toShortString() + " was not picked up");
					}
					BaritoneBridge.cancelAll();
					placedTable = null;
					return end(ctx);
				}
				var items = ctx.level().getEntities(p, new AABB(placedTable).inflate(3), e -> e instanceof ItemEntity ie && e.isAlive()
						&& Ids.of(ie.getItem()).equals("minecraft:crafting_table"));
				if (!items.isEmpty() && (!actionDone || ctx.tick() % 20 == 0)) {
					actionDone = BaritoneBridge.goNear(items.get(0).blockPosition(), 0);
				}
				return TaskStatus.RUNNING;
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus beginCraft(BotContext ctx, CraftPlanner.Step step, AbstractContainerMenu menu, int side) {
		crafter = new GridCrafter(step.recipe(), step.times(), side);
		craftMenuId = menu.containerId;
		status = "crafting " + Ids.shortId(step.recipe().output()) + " (step " + (stepIdx + 1) + "/" + steps.size() + ")";
		phase(ctx, Phase.CRAFT);
		return TaskStatus.RUNNING;
	}

	private TaskStatus plan(BotContext ctx) {
		if (goal >= 0 && countTarget(ctx) >= goal) {
			return finish(ctx, true, "crafted " + request.count() + " " + Ids.shortId(targetId));
		}
		if (replanAfterResume) {
			replanAfterResume = false; // a re-plan caused by a survival interruption does not count
		} else if (++plans > MAX_PLANS) {
			return finish(ctx, false, "crafting did not reach the goal (" + (targetId == null ? request.item() : Ids.shortId(targetId)) + ")");
		}
		Map<String, Integer> inv = inventory(ctx);
		boolean tableNear = findTable(ctx) != null;
		CraftPlanner.Plan plan = choose(inv, tableNear, ctx);
		if (plan != null && plan.ok()) {
			if (targetId == null) {
				targetId = plan.target();
				goal = countTarget(ctx) + request.count();
			}
			steps = plan.steps();
			stepIdx = 0;
			Log.info("craft plan: " + describe(plan));
			phase(ctx, Phase.EXEC);
			return TaskStatus.RUNNING;
		}
		if (plan == null) {
			return finish(ctx, false, "no tool tier up to craft.maxTier " + ctx.cfg().craft.maxTier + " would have "
					+ Recipes.MIN_USABLE_USES + "+ uses above the durability limit (minToolDurability "
					+ ctx.cfg().minToolDurability + ")");
		}
		if (!withdrawn && ctx.cfg().home != null && ctx.inHomeDimension()) {
			status = "taking materials from the chests at home";
			withdraw = new WithdrawProcess(new WithdrawProcess.Decider() {
				@Override
				public Map<String, Integer> take(Map<String, Integer> have, Map<String, Integer> chest) {
					Map<String, Integer> both = new HashMap<>(have);
					chest.forEach((k, v) -> both.merge(k, v, Integer::sum));
					CraftPlanner.Plan p = choose(both, findTable(ctx) != null, ctx);
					Map<String, Integer> take = new LinkedHashMap<>();
					if (p == null) {
						return take;
					}
					p.used().forEach((k, v) -> {
						int need = Math.min(v - have.getOrDefault(k, 0), chest.getOrDefault(k, 0));
						if (need > 0) {
							take.put(k, need);
						}
					});
					return take;
				}

				@Override
				public boolean enough(Map<String, Integer> have) {
					CraftPlanner.Plan p = choose(have, findTable(ctx) != null, ctx);
					return p != null && p.ok();
				}
			});
			phase(ctx, Phase.WITHDRAW);
			return TaskStatus.RUNNING;
		}
		String missing = plan.describeMissing();
		return finish(ctx, false, "not enough materials" + (withdrawn ? " (also checked the chests at home)" : "")
				+ ": missing " + missing);
	}

	/**
	 * The plan for the request on {@code inv}: the fixed target, or the best tier that works; when none
	 * works, the plan of the cheapest acceptable one (for its missing list and partial withdrawals).
	 */
	private CraftPlanner.Plan choose(Map<String, Integer> inv, boolean tableNear, BotContext ctx) {
		if (targetId != null) {
			return CraftPlanner.plan(inv, targetId, Math.max(1, goal - countTarget(ctx)), tableNear);
		}
		int max = ctx.cfg().craft.maxTierIndex();
		int min = Math.max(0, minTier);
		var limits = ctx.cfg().toolLimits();
		if (shearsOrSword) {
			CraftPlanner.Plan shears = Recipes.worthCrafting("minecraft:shears", limits)
					? CraftPlanner.plan(inv, "minecraft:shears", 1, tableNear) : null;
			if (shears != null && shears.ok()) {
				return shears;
			}
			CraftPlanner.Plan sword = CraftPlanner.bestTool(inv, "sword", 0, max, tableNear,
					t -> Recipes.worthCrafting("minecraft:" + Recipes.TIERS.get(t) + "_sword", limits));
			return sword != null ? sword : shears;
		}
		String tool = request.item();
		// skip tiers a new tool of which would be retired almost at once (high minToolDurability)
		java.util.function.IntPredicate worth = t -> Recipes.worthCrafting("minecraft:" + Recipes.TIERS.get(t) + "_" + tool, limits);
		int lowest = min;
		while (lowest <= max && !worth.test(lowest)) {
			lowest++;
		}
		if (lowest > max) {
			return null;
		}
		CraftPlanner.Plan best = CraftPlanner.bestTool(inv, tool, lowest, max, tableNear, worth);
		return best != null ? best : CraftPlanner.plan(inv, "minecraft:" + Recipes.TIERS.get(lowest) + "_" + tool, 1, tableNear);
	}

	private static String describe(CraftPlanner.Plan plan) {
		StringBuilder b = new StringBuilder();
		for (CraftPlanner.Step s : plan.steps()) {
			b.append(b.length() == 0 ? "" : " -> ").append(Ids.shortId(s.recipe().output())).append(" x").append(s.times());
		}
		return b.toString();
	}

	private void note(String text) {
		result = result == null ? text : result + "; " + text;
	}

	private String finalMessage;
	private boolean finalOk;

	/** Records the outcome, then cleans up (picks up a placed table) before the task really ends. */
	private TaskStatus finish(BotContext ctx, boolean ok, String message) {
		finalOk = ok;
		finalMessage = message;
		if (result == null) {
			result = "";
		}
		phase(ctx, Phase.FINISH);
		return TaskStatus.RUNNING;
	}

	private TaskStatus end(BotContext ctx) {
		String msg = finalMessage == null ? "" : finalMessage;
		if (result != null && !result.isEmpty()) {
			msg = msg + " (" + result + ")";
		}
		String what = targetId != null ? Ids.shortId(targetId) : request.item();
		if (finalOk) {
			Log.event(Events.Type.CRAFT_DONE, "item=" + what + " count=" + request.count() + (auto ? " auto=true" : ""));
			return TaskStatus.done(msg);
		}
		Log.event(Events.Type.CRAFT_FAILED, "item=" + what + (auto ? " auto=true" : "") + " reason=" + msg.replace(' ', '_'));
		// a failed replacement falls back to the normal "no usable tool" handling (go home and wait)
		return auto ? TaskStatus.failedNoTool(msg) : TaskStatus.failed(msg);
	}

	// ---------------------------------------------------------------- world helpers

	/** Item id -> count over inventory slots 0-35 (tools and other damageable items excluded). */
	static Map<String, Integer> inventory(BotContext ctx) {
		Map<String, Integer> m = new LinkedHashMap<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && !s.isDamageableItem()) {
				m.merge(Ids.of(s), s.getCount(), Integer::sum);
			}
		}
		return m;
	}

	private int countTarget(BotContext ctx) {
		String t = targetId;
		int n = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (s.isEmpty()) {
				continue;
			}
			String id = Ids.of(s);
			if (t.equals("minecraft:planks") ? Ingredient.PLANKS.matches(id) : id.equals(t)) {
				n += s.getCount();
			}
		}
		return n;
	}

	/** Nearest crafting table (exactly minecraft:crafting_table) around the bot, or null. */
	private static BlockPos findTable(BotContext ctx) {
		BlockPos me = ctx.player().blockPosition();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		int r = TABLE_SEARCH_RADIUS;
		for (BlockPos q : BlockPos.betweenClosed(me.offset(-r, -4, -r), me.offset(r, 4, r))) {
			if (ctx.level().getBlockState(q).getBlock() == Blocks.CRAFTING_TABLE) {
				double d = q.distSqr(me);
				if (d < bestD) {
					bestD = d;
					best = q.immutable();
				}
			}
		}
		return best;
	}

	/** Air block next to the bot, on a sturdy floor, not in a field/pen; outside the home zone if possible. */
	private static BlockPos chooseSpot(BotContext ctx) {
		BlockPos me = ctx.player().blockPosition();
		BlockPos best = null;
		double bestScore = Double.MAX_VALUE;
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -2; dx <= 2; dx++) {
				for (int dz = -2; dz <= 2; dz++) {
					BlockPos q = me.offset(dx, dy, dz);
					if (!freeSpot(ctx, q)) {
						continue;
					}
					double score = q.distSqr(me) + (inHomeZone(ctx, q) ? 1000 : 0) + Math.abs(dy) * 2;
					if (score < bestScore) {
						bestScore = score;
						best = q.immutable();
					}
				}
			}
		}
		return best;
	}

	private static boolean freeSpot(BotContext ctx, BlockPos q) {
		var level = ctx.level();
		var p = ctx.player();
		if (!level.getBlockState(q).isAir() || !plainSupport(ctx, q.below())) {
			return false;
		}
		if (inArea(ctx.cfg().field, ctx, q) || inArea(ctx.cfg().pen, ctx, q) || nearFarmZone(ctx, q)) {
			return false;
		}
		AABB box = new AABB(q);
		if (p.getBoundingBox().intersects(box) || !level.getEntitiesOfClass(LivingEntity.class, box).isEmpty()) {
			return false;
		}
		return p.isWithinBlockInteractionRange(q, -0.5) && p.isWithinBlockInteractionRange(q.below(), -0.5);
	}

	/**
	 * A full, sturdy block without a use action, so a click on its top face places the table (clicking a
	 * chest, furnace, door, note block... would use that block instead).
	 */
	private static boolean plainSupport(BotContext ctx, BlockPos q) {
		var level = ctx.level();
		var st = level.getBlockState(q);
		var b = st.getBlock();
		return st.isFaceSturdy(level, q, Direction.UP) && st.isCollisionShapeFullBlock(level, q)
				&& !(b instanceof BaseEntityBlock) && st.getMenuProvider(level, q) == null && b != Blocks.CRAFTING_TABLE
				&& !(b instanceof NoteBlock) && !(b instanceof TrapDoorBlock) && !(b instanceof DoorBlock)
				&& !(b instanceof RespawnAnchorBlock) && !(b instanceof FarmlandBlock);
	}

	/** Never place a table inside or near a protected farm zone (raid farm, mob farm). */
	static boolean nearFarmZone(BotContext ctx, BlockPos q) {
		return tableSpotForbidden(dev.farmbot.protect.FarmProtection.zones(), ctx.dimension(), q.getX(), q.getY(), q.getZ());
	}

	/** Pure: a table spot inside or within the approach margin of any zone is forbidden. */
	public static boolean tableSpotForbidden(java.util.List<dev.farmbot.protect.FarmZone> zones, String dim, int x, int y, int z) {
		return dev.farmbot.protect.FarmProtection.nearAny(zones, dim, x + 0.5, y, z + 0.5);
	}

	private static boolean inArea(dev.farmbot.logic.Box b, BotContext ctx, BlockPos q) {
		return b != null && b.dimension().equals(ctx.dimension()) && b.containsXZ(q.getX(), q.getZ())
				&& q.getY() >= b.minY() - 2 && q.getY() <= b.maxY() + 2;
	}

	private static boolean inHomeZone(BotContext ctx, BlockPos q) {
		var h = ctx.cfg().home;
		return h != null && ctx.inHomeDimension()
				&& HomeZone.contains(h.x(), h.y(), h.z(), ctx.cfg().depositRadius, q.getX(), q.getY(), q.getZ());
	}

	/** Selects a usable axe, else a hotbar slot without a damageable item. False if not possible yet. */
	private static boolean selectBreakSlot(BotContext ctx) {
		var p = ctx.player();
		int axe = InventoryUtil.find(p, s -> ItemRanks.isAxe(Ids.of(s)) && ToolGuard.usable(s, ctx.cfg().toolLimits()));
		if (axe >= 0) {
			return InventoryUtil.select(ctx.mc(), p, axe) >= 0 && breakToolOk(ctx);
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

	private static boolean breakToolOk(BotContext ctx) {
		ItemStack held = ctx.player().getMainHandItem();
		return !held.isDamageableItem() || ToolGuard.usable(held, ctx.cfg().toolLimits());
	}
}
