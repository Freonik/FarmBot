package dev.farmbot.smelt;

import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Box;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.HomeZone;
import dev.farmbot.task.DepositProcess;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Smelting at home: takes the requested raw materials (inventory first, then the home chests), loads
 * them with fuel into the furnaces, blast furnaces and smokers within {@code depositRadius} of home
 * (several in parallel), waits the estimated time without doing anything else, takes the outputs
 * (which also collects the furnace XP) and deposits the results with the normal deposit logic.
 *
 * <p>With {@code depositFirst} (the {@code deposit} command with {@code smelt.autoAfterDeposit}) the task
 * first runs a normal deposit that keeps the carried default-set inputs, then smelts only those (inputs are
 * never fetched from the chests; fuel may be).
 *
 * <p>Container work is one click batch at a time followed by a settle delay, after which the furnace
 * slots are compared with what was expected; any mismatch closes the container and aborts the task.
 * Survival actions suspend the task: Baritone is cancelled and an open container closed; on resume the
 * current step restarts from walking to its block and re-reads the real contents.
 */
public final class SmeltTask extends WorkTask {
	private enum Phase { PRE_DEPOSIT, GO_HOME, SCAN, PLACE, FETCH, PLAN, LOAD, WAIT, COLLECT, MID_DEPOSIT, FINAL_DEPOSIT, STORE_FOOD, FINISHED }

	private enum Step { WALK, AIM, OPEN, WORK }

	private static final int INPUT = 0;
	private static final int FUEL = 1;
	private static final int RESULT = 2;
	private static final int WALK_TIMEOUT = 20 * 60;
	private static final int OPEN_TIMEOUT = 40;
	private static final int WORK_TIMEOUT = 20 * 30;
	private static final int SETTLE = 5;
	private static final int MAX_CONTAINERS = 32;
	private static final int MAX_ROUNDS = 64;
	/** Extra ticks after the estimated finishing time before collecting. */
	private static final int WAIT_MARGIN = 40;
	/** Extra fuel fetched per furnace (burn ticks) to cover rounding up per load. */
	private static final int FUEL_SLACK_PER_FURNACE = 1600;

	private static boolean noFurnaceReported;

	private final SmeltParser.Request request;
	private final boolean depositFirst;
	private final String name;

	private Phase phase;
	private long phaseStart;
	private long lastProgress;
	private boolean started;
	private DepositProcess deposit;
	private int deposited;
	/** Items deposited after smelting (results and leftovers). */
	private int laterDeposited;
	private int depositContainers;
	private boolean hadSmeltables;
	private String depositNote = "";

	private final List<BlockPos> furnaces = new ArrayList<>();
	private final Map<BlockPos, SmeltRules.Kind> kinds = new HashMap<>();
	private final List<BlockPos> chests = new ArrayList<>();
	private final Set<BlockPos> busy = new HashSet<>();

	// container visit
	private BlockPos visit;
	private Step step;
	private long stepStart;
	private boolean actionDone;
	private AbstractContainerMenu openMenu;
	private final List<BlockPos> queue = new ArrayList<>();

	// fetch
	private int fetchTarget;
	private int futile;
	private long settleUntil;
	private long lastCountSum = -1;

	// load
	private final Map<BlockPos, Planned> planned = new LinkedHashMap<>();
	private LoadState load;

	// loaded furnaces waiting for collection
	private final Map<BlockPos, Loaded> loaded = new LinkedHashMap<>();
	private long readyAt;
	private CollectState collect;

	// place
	private BlockPos placeAt;
	private int placeTries;

	// totals
	private int round;
	private int loadedTotal;
	private int roundLoaded;
	private final Map<String, Integer> outputs = new TreeMap<>();
	private final List<String> notes = new ArrayList<>();

	/** A planned load for one furnace. */
	private static final class Planned {
		final SmeltRules.Kind kind;
		final String item;
		final int count;
		String fuel;
		/** Wanted input slot count, fixed at the first open (items already there + count). */
		int wantTotal = -1;
		/** Our input items that were already in the slot at the first open. */
		int baseline;
		/** Items of this load already counted in loadedTotal. */
		int counted;

		Planned(SmeltRules.Kind kind, String item, int count, String fuel) {
			this.kind = kind;
			this.item = item;
			this.count = count;
			this.fuel = fuel;
		}
	}

	/** A furnace holding our input. */
	private static final class Loaded {
		final SmeltRules.Kind kind;
		final String item;
		int lastSeen;
		long seenAt;

		Loaded(SmeltRules.Kind kind, String item, int count, long tick) {
			this.kind = kind;
			this.item = item;
			this.lastSeen = count;
			this.seenAt = tick;
		}
	}

	private enum LoadStep { TAKE_RESULT, VERIFY_RESULT, COMPUTE, MOVE_INPUT, VERIFY_INPUT, MOVE_FUEL, VERIFY_FUEL }

	private static final class LoadState {
		LoadStep step = LoadStep.TAKE_RESULT;
		SlotMover mover;
		int resultBefore;
		String resultItem = "";
		int expectInput;
		int inputAdded;
		int expectFuel;
		int addFuel;
		String fuel = "";
	}

	private enum CollectStep { TAKE_RESULT, VERIFY_RESULT, CHECK_INPUT, VERIFY_TAKE_BACK }

	private static final class CollectState {
		CollectStep step = CollectStep.TAKE_RESULT;
		int resultBefore;
		String resultItem = "";
		int inputBefore;
	}

	public SmeltTask(BotCommand command, SmeltParser.Request request, boolean depositFirst) {
		super(command);
		this.request = request;
		this.depositFirst = depositFirst;
		this.name = depositFirst ? command.describe() : request.describe();
	}

	@Override
	public String name() {
		return name;
	}

	// ------------------------------------------------------------------ lifecycle

	@Override
	public TaskStatus start(BotContext ctx) {
		Home h = ctx.cfg().home;
		if (h == null) {
			return TaskStatus.failed("no home set (use sethome)");
		}
		if (!ctx.inHomeDimension()) {
			return TaskStatus.failed("home is in " + h.dimension() + ", I am in " + ctx.dimension());
		}
		lastProgress = ctx.tick();
		maxFurnaces = Math.max(1, Math.min(SmeltConfig.MAX_FURNACES, ctx.cfg().smelt.maxFurnaces));
		if (depositFirst) {
			Set<Integer> reserved = SmeltWorld.reservedSlots(ctx, SmeltWorld.reservedIds(ctx));
			hadSmeltables = SmeltWorld.usableInputs(ctx, request.items(), reserved).values().stream().anyMatch(n -> n > 0);
			// the hook smelts only what the bot carries: its smeltable inputs stay out of this deposit and no
			// input is ever fetched from the chests (needsInput); the explicit smelt command may use the chests
			deposit = new DepositProcess(st -> request.items().contains(Ids.of(st)) && SmeltWorld.plain(st));
			phase(ctx, Phase.PRE_DEPOSIT);
		} else {
			phase(ctx, Phase.GO_HOME);
		}
		started = true;
		return TaskStatus.RUNNING;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
		closeIfOpen(ctx);
		if (deposit != null) {
			deposit.interrupt(ctx);
		}
		if (visit != null) {
			step(ctx, Step.WALK); // re-walk, re-open and re-read the contents on resume
			load = null;
			collect = null;
		}
		if (phase == Phase.PLACE) {
			placeAt = null;
			placeTick = -1;
		}
	}

	@Override
	protected void onResume(BotContext ctx) {
		lastProgress = ctx.tick();
		phaseStart = ctx.tick();
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
		closeIfOpen(ctx);
		if (deposit != null) {
			deposit.abort(ctx);
		}
		if (!loaded.isEmpty() && phase != Phase.FINISHED) {
			Log.info("smelt: stopped with items still in " + loaded.size() + " furnace(s): " + loaded.keySet());
		}
		phase = Phase.FINISHED;
	}

	@Override
	public String progress() {
		StringBuilder sb = new StringBuilder(phase == null ? "starting" : phase.name().toLowerCase(Locale.ROOT));
		if (phase == Phase.WAIT) {
			long left = Math.max(0, readyAt - lastTick);
			sb.append(' ').append(left / 20).append("s, ").append(loaded.size()).append(" furnace(s)");
		} else if (visit != null) {
			sb.append(' ').append(visit.toShortString());
		}
		sb.append(", loaded ").append(loadedTotal);
		int out = outputs.values().stream().mapToInt(Integer::intValue).sum();
		if (out > 0) {
			sb.append(", got ").append(out);
		}
		return sb.toString();
	}

	private long lastTick;

	// ------------------------------------------------------------------ tick

	@Override
	public TaskStatus tick(BotContext ctx) {
		lastTick = ctx.tick();
		if (!started) {
			return TaskStatus.failed("not started");
		}
		Home home = ctx.cfg().home;
		if (home == null) {
			return TaskStatus.failed("home was removed");
		}
		if (!ctx.inHomeDimension()) {
			return TaskStatus.failed("not in the home dimension");
		}
		if (phase != Phase.WAIT && phase != Phase.PRE_DEPOSIT && phase != Phase.MID_DEPOSIT && phase != Phase.FINAL_DEPOSIT
				&& phase != Phase.FINISHED
				&& ctx.tick() - lastProgress > ctx.cfg().taskStallSeconds * 20L) {
			return abort(ctx, "no progress for " + ctx.cfg().taskStallSeconds + "s in " + phase.name().toLowerCase(Locale.ROOT));
		}
		BlockPos homePos = new BlockPos(home.x(), home.y(), home.z());
		return switch (phase) {
			case PRE_DEPOSIT -> preDeposit(ctx);
			case GO_HOME -> goHome(ctx, homePos);
			case SCAN -> scan(ctx, homePos);
			case PLACE -> place(ctx, homePos);
			case FETCH -> fetch(ctx);
			case PLAN -> plan(ctx);
			case LOAD -> load(ctx);
			case WAIT -> waitPhase(ctx);
			case COLLECT -> collect(ctx);
			case MID_DEPOSIT -> midDeposit(ctx);
			case FINAL_DEPOSIT -> finalDeposit(ctx);
			case STORE_FOOD -> storeFood(ctx);
			case FINISHED -> TaskStatus.done(summary());
		};
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		actionDone = false;
	}

	private void progressed(BotContext ctx) {
		lastProgress = ctx.tick();
	}

	private TaskStatus abort(BotContext ctx, String why) {
		closeIfOpen(ctx);
		BaritoneBridge.cancelAll();
		SmeltEvents.log(SmeltEvents.Type.SMELT_ABORTED, "reason=" + why.replace(' ', '_') + " loaded=" + loadedTotal);
		phase = Phase.FINISHED;
		String still = loaded.isEmpty() ? "" : " (items left in furnaces at " + positions(loaded.keySet()) + ")";
		return TaskStatus.failed(why + still);
	}

	/** Ends without smelting anything more: a hook run reports the deposit as done, a command fails. */
	private TaskStatus nothingToDo(BotContext ctx, String why) {
		closeIfOpen(ctx);
		BaritoneBridge.cancelAll();
		if (depositFirst) {
			phase = Phase.FINISHED;
			if (!why.isEmpty()) {
				notes.add(why);
			}
			return TaskStatus.done(summary());
		}
		if (loadedTotal > 0) {
			notes.add(why);
			phase(ctx, Phase.FINAL_DEPOSIT);
			return TaskStatus.RUNNING;
		}
		phase = Phase.FINISHED;
		return TaskStatus.failed(why);
	}

	private String summary() {
		StringBuilder sb = new StringBuilder();
		if (depositFirst) {
			sb.append("deposited ").append(deposited).append(" items into ").append(depositContainers).append(" container(s)");
		}
		int out = outputs.values().stream().mapToInt(Integer::intValue).sum();
		if (loadedTotal > 0 || out > 0) {
			if (sb.length() > 0) {
				sb.append("; ");
			}
			sb.append("smelted ").append(loadedTotal).append(" item(s)");
			if (out > 0) {
				sb.append(" -> ");
				List<String> parts = new ArrayList<>();
				outputs.forEach((k, v) -> parts.add(v + " " + Ids.shortId(k)));
				sb.append(String.join(", ", parts));
			}
		}
		if (laterDeposited > 0) {
			sb.append(sb.length() > 0 ? "; " : "").append("deposited ").append(laterDeposited).append(" item(s) afterwards");
		}
		if (stored > 0) {
			sb.append(sb.length() > 0 ? "; " : "").append("stored ").append(stored).append(" cooked food (kept one stack of each)");
		}
		if (!depositNote.isEmpty()) {
			sb.append(sb.length() > 0 ? "; " : "").append(depositNote);
		}
		for (String n : notes) {
			sb.append(sb.length() > 0 ? "; " : "").append(n);
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ phases

	private TaskStatus preDeposit(BotContext ctx) {
		TaskStatus st = deposit.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return st;
		}
		DepositProcess p = deposit;
		deposit = null;
		p.abort(ctx);
		if (st.state() == TaskStatus.State.FAILED) {
			phase = Phase.FINISHED;
			return st; // the deposit itself failed: report exactly as the plain deposit would
		}
		deposited = p.deposited();
		depositContainers = p.chestsUsed();
		Log.event(Events.Type.DEPOSITED, "items=" + p.deposited() + " containers=" + p.chestsUsed());
		ctx.bot().stats().deposits++;
		progressed(ctx);
		if (!hadSmeltables) {
			phase = Phase.FINISHED;
			return TaskStatus.done(summary());
		}
		phase(ctx, Phase.SCAN);
		return TaskStatus.RUNNING;
	}

	private TaskStatus goHome(BotContext ctx, BlockPos homePos) {
		int r = ctx.cfg().depositRadius;
		if (ctx.player().blockPosition().closerThan(homePos, Math.max(4, r - 2))) {
			BaritoneBridge.cancelAll();
			phase(ctx, Phase.SCAN);
		} else if (!actionDone) {
			actionDone = BaritoneBridge.goNear(homePos, 2);
			if (!actionDone) {
				return TaskStatus.failed("Baritone unavailable");
			}
		} else if (ctx.tick() - phaseStart > 40 && !BaritoneBridge.isGoalActive()) {
			if (ctx.player().blockPosition().closerThan(homePos, r + 2.0)) {
				phase(ctx, Phase.SCAN);
			} else {
				return TaskStatus.failed("cannot reach home");
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus scan(BotContext ctx, BlockPos homePos) {
		furnaces.clear();
		kinds.clear();
		chests.clear();
		int r = ctx.cfg().depositRadius;
		int ry = Math.max(3, r / 2);
		for (BlockPos p : BlockPos.betweenClosed(homePos.offset(-r, -ry, -r), homePos.offset(r, ry, r))) {
			SmeltRules.Kind k = SmeltWorld.kindAt(ctx, p);
			if (k != null && furnaces.size() < MAX_CONTAINERS) {
				BlockPos im = p.immutable();
				furnaces.add(im);
				kinds.put(im, k);
			} else if (SmeltWorld.isStorage(ctx, p) && chests.size() < MAX_CONTAINERS) {
				chests.add(p.immutable());
			}
		}
		BlockPos me = ctx.player().blockPosition();
		furnaces.sort(Comparator.comparingDouble(p -> p.distSqr(me)));
		chests.sort(Comparator.comparingDouble(p -> p.distSqr(me)));
		progressed(ctx);
		if (furnaces.isEmpty()) {
			String what = "no furnace, blast furnace or smoker within " + r + " blocks of home";
			if (ctx.cfg().smelt.placeFurnace && furnaceItemSlot(ctx) >= 0 && placeTries < 2) {
				placeTries++;
				placeAt = null;
				phase(ctx, Phase.PLACE);
				return TaskStatus.RUNNING;
			}
			SmeltEvents.log(SmeltEvents.Type.SMELT_NO_FURNACE, "radius=" + r);
			if (depositFirst) {
				if (!noFurnaceReported) {
					noFurnaceReported = true;
					return nothingToDo(ctx, what + " - not smelting (reported once per session)");
				}
				return nothingToDo(ctx, "");
			}
			return nothingToDo(ctx, what + (ctx.cfg().smelt.placeFurnace ? " and none in my inventory to place"
					: " (set smelt.placeFurnace to let me place one from my inventory)"));
		}
		if (round == 0) {
			Map<SmeltRules.Kind, Integer> byKind = new TreeMap<>();
			furnaces.forEach(p -> byKind.merge(kinds.get(p), 1, Integer::sum));
			Log.info("smelt: furnaces near home " + byKind + ", chests " + chests.size());
		}
		startRound(ctx);
		return TaskStatus.RUNNING;
	}

	private void startRound(BotContext ctx) {
		round++;
		roundLoaded = 0;
		planned.clear();
		int capacity = 0;
		for (BlockPos f : usableFurnaces()) {
			for (String item : request.items()) {
				if (SmeltRules.canSmelt(kinds.get(f), item)) {
					capacity += SmeltPlanner.SLOT_CAP;
					break;
				}
			}
		}
		fetchTarget = Math.min(capacity, remainingRequest());
		queue.clear();
		if (needsFetch(ctx)) {
			queue.addAll(chests);
		}
		phase(ctx, Phase.FETCH);
	}

	private int remainingRequest() {
		return request.count() > 0 ? Math.max(0, request.count() - loadedTotal) : Integer.MAX_VALUE;
	}

	/** Furnaces that may get a new load this round (not busy with someone else's items, not still smelting ours). */
	private List<BlockPos> usableFurnaces() {
		List<BlockPos> out = new ArrayList<>();
		for (BlockPos f : furnaces) {
			if (!busy.contains(f) && !loaded.containsKey(f) && out.size() < maxFurnaces) {
				out.add(f);
			}
		}
		return out;
	}

	private int maxFurnaces = 8;

	// ------------------------------------------------------------------ fetch from chests

	private int usableInputTotal(BotContext ctx) {
		Set<Integer> reserved = SmeltWorld.reservedSlots(ctx, SmeltWorld.reservedIds(ctx));
		return SmeltWorld.usableInputs(ctx, request.items(), reserved).values().stream().mapToInt(Integer::intValue).sum();
	}

	private long fuelTicksNeeded(BotContext ctx) {
		int inputs = Math.min(fetchTarget, usableInputTotal(ctx));
		int furnacesUsed = Math.min(usableFurnaces().size(), Math.max(1, (inputs + SmeltPlanner.SLOT_CAP - 1) / SmeltPlanner.SLOT_CAP));
		return inputs <= 0 ? 0 : (long) inputs * FuelRules.TICKS_PER_ITEM + (long) furnacesUsed * FUEL_SLACK_PER_FURNACE;
	}

	private long fuelTicksHave(BotContext ctx) {
		Set<Integer> reserved = SmeltWorld.reservedSlots(ctx, SmeltWorld.reservedIds(ctx));
		return SmeltWorld.fuelTicks(SmeltWorld.fuels(ctx, reserved));
	}

	private boolean needsInput(BotContext ctx) {
		return !depositFirst && usableInputTotal(ctx) < fetchTarget;
	}

	private boolean needsFuel(BotContext ctx) {
		return fuelTicksHave(ctx) < fuelTicksNeeded(ctx);
	}

	private boolean needsFetch(BotContext ctx) {
		return fetchTarget > 0 && (needsInput(ctx) || needsFuel(ctx));
	}

	private TaskStatus fetch(BotContext ctx) {
		if (visit == null) {
			if (queue.isEmpty() || !needsFetch(ctx) || InventoryUtil.freeSlots(ctx.player()) <= 1) {
				phase(ctx, Phase.PLAN);
				return TaskStatus.RUNNING;
			}
			beginVisit(ctx, queue.remove(0));
		}
		return visitTick(ctx, false, this::fetchWork);
	}

	private TaskStatus fetchWork(BotContext ctx) {
		if (ctx.tick() < settleUntil) {
			return TaskStatus.RUNNING;
		}
		AbstractContainerMenu menu = openMenu;
		if (!menu.getCarried().isEmpty()) {
			return abort(ctx, "cursor not empty while taking items from the chest at " + visit.toShortString());
		}
		long sum = inventorySum(ctx);
		if (lastCountSum >= 0) {
			if (sum <= lastCountSum) {
				futile++;
			} else {
				futile = 0;
				progressed(ctx);
			}
		}
		boolean wantInput = needsInput(ctx);
		boolean wantFuel = needsFuel(ctx);
		if (!wantInput && !wantFuel || InventoryUtil.freeSlots(ctx.player()) <= 1 || futile >= 2) {
			return finishVisit(ctx);
		}
		int clicks = 0;
		int bestFuelPref = Integer.MAX_VALUE;
		List<Slot> fuelSlots = new ArrayList<>();
		for (Slot s : menu.slots) {
			if (s.container instanceof Inventory || !s.hasItem()) {
				continue;
			}
			ItemStack st = s.getItem();
			String id = Ids.of(st);
			if (wantInput && request.items().contains(id) && SmeltWorld.plain(st) && clicks < 3) {
				log(ctx, "fetch " + id + " x" + st.getCount() + " from " + visit.toShortString());
				SmeltEvents.log(SmeltEvents.Type.SMELT_FETCHED, "item=" + id + " count=" + st.getCount() + " from=" + pos(visit));
				ctx.mc().gameMode.handleContainerInput(menu.containerId, s.index, 0, ContainerInput.QUICK_MOVE, ctx.player());
				clicks++;
			} else if (wantFuel && SmeltWorld.acceptableFuel(ctx, st)) {
				int pref = FuelRules.preference(ctx.cfg().smelt.fuel, id);
				if (pref < bestFuelPref) {
					bestFuelPref = pref;
					fuelSlots.clear();
				}
				if (pref == bestFuelPref) {
					fuelSlots.add(s);
				}
			}
		}
		if (clicks == 0 && !fuelSlots.isEmpty()) {
			Slot s = fuelSlots.get(0); // one fuel stack per batch, best fuel first
			SmeltEvents.log(SmeltEvents.Type.SMELT_FETCHED, "item=" + Ids.of(s.getItem()) + " count=" + s.getItem().getCount()
					+ " from=" + pos(visit) + " fuel=true");
			ctx.mc().gameMode.handleContainerInput(menu.containerId, s.index, 0, ContainerInput.QUICK_MOVE, ctx.player());
			clicks++;
		}
		if (clicks == 0) {
			return finishVisit(ctx);
		}
		lastCountSum = sum;
		settleUntil = ctx.tick() + SETTLE;
		return TaskStatus.RUNNING;
	}

	/** Items in the main inventory (all kinds): rises when a quick move from the chest worked. */
	private static long inventorySum(BotContext ctx) {
		long n = 0;
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			n += inv.getItem(i).getCount();
		}
		return n;
	}

	// ------------------------------------------------------------------ plan

	private TaskStatus plan(BotContext ctx) {
		Set<Integer> reserved = SmeltWorld.reservedSlots(ctx, SmeltWorld.reservedIds(ctx));
		Map<String, Integer> have = SmeltWorld.usableInputs(ctx, request.items(), reserved);
		List<BlockPos> usable = usableFurnaces();
		List<SmeltPlanner.Furnace> fs = new ArrayList<>();
		for (int i = 0; i < usable.size(); i++) {
			fs.add(new SmeltPlanner.Furnace(i, kinds.get(usable.get(i))));
		}
		int budget = remainingRequest();
		Map<String, Integer> items = new LinkedHashMap<>();
		for (Map.Entry<String, Integer> e : have.entrySet()) {
			int n = Math.min(e.getValue(), budget);
			// runtime check too: skip items the server has no recipe for in any of these furnaces
			if (n > 0 && fs.stream().anyMatch(f -> runtimeCanSmelt(ctx, f.kind(), e.getKey()))) {
				items.put(e.getKey(), n);
				budget -= n;
			}
		}
		List<SmeltPlanner.Load> loads = SmeltPlanner.plan(fs, items);
		List<SmeltWorld.Fuel> fuels = SmeltWorld.fuels(ctx, reserved);
		List<SmeltPlanner.FuelStock> stocks = new ArrayList<>();
		for (SmeltWorld.Fuel f : fuels) {
			stocks.add(new SmeltPlanner.FuelStock(f.id(), f.burnTicks(), f.usable()));
		}
		List<SmeltPlanner.FueledLoad> fueled = SmeltPlanner.assignFuel(loads, stocks);
		planned.clear();
		for (SmeltPlanner.FueledLoad fl : fueled) {
			if (fl.load().count() > 0) {
				BlockPos p = usable.get(fl.load().furnaceId());
				planned.put(p, new Planned(fl.load().kind(), fl.load().item(), fl.load().count(), fl.fuel()));
			}
		}
		if (planned.isEmpty()) {
			boolean haveAny = have.values().stream().anyMatch(n -> n > 0);
			return endRound(ctx, items.isEmpty() && haveAny && remainingRequest() > 0
					? "no free furnace that can smelt " + String.join(", ", shortIds(have.keySet().stream().filter(k -> have.get(k) > 0).toList()))
					: items.isEmpty() ? (loadedTotal == 0 ? "nothing to smelt (" + request.label() + ") in my inventory or the home chests" : "")
					: loads.isEmpty() ? "no free furnace that can smelt " + String.join(", ", shortIds(items.keySet()))
					: "no fuel (smelt.fuel: " + String.join(", ", ctx.cfg().smelt.fuel) + ") in my inventory or the home chests");
		}
		StringBuilder sb = new StringBuilder();
		planned.forEach((p, pl) -> sb.append(' ').append(pl.kind.id).append('@').append(pos(p)).append('=')
				.append(Ids.shortId(pl.item)).append('x').append(pl.count).append('+').append(Ids.shortId(pl.fuel)));
		Log.info("smelt: round " + round + " plan:" + sb);
		queue.clear();
		queue.addAll(nearestFirst(ctx, planned.keySet()));
		progressed(ctx);
		phase(ctx, Phase.LOAD);
		return TaskStatus.RUNNING;
	}

	private static boolean runtimeCanSmelt(BotContext ctx, SmeltRules.Kind kind, String id) {
		return Ids.item(id).map(i -> SmeltWorld.canSmelt(ctx, kind, new ItemStack(i))).orElse(false);
	}

	private static List<String> shortIds(java.util.Collection<String> ids) {
		List<String> out = new ArrayList<>();
		ids.forEach(i -> out.add(Ids.shortId(i)));
		return out;
	}

	/** After a round's planning/collection: next round, or the final deposit. */
	private TaskStatus endRound(BotContext ctx, String why) {
		if (loadedTotal == 0 && loaded.isEmpty()) {
			return nothingToDo(ctx, why);
		}
		if (!why.isEmpty() && !notes.contains(why)) {
			notes.add(why);
		}
		if (!loaded.isEmpty()) {
			scheduleWait(ctx);
			return TaskStatus.RUNNING;
		}
		phase(ctx, Phase.FINAL_DEPOSIT);
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ load

	private TaskStatus load(BotContext ctx) {
		if (visit == null) {
			if (queue.isEmpty()) {
				if (roundLoaded == 0 && loaded.isEmpty()) {
					return endRound(ctx, "no furnace could be loaded (busy or blocked)");
				}
				scheduleWait(ctx);
				return TaskStatus.RUNNING;
			}
			beginVisit(ctx, queue.remove(0));
			load = new LoadState();
		}
		return visitTick(ctx, true, this::loadWork);
	}

	private TaskStatus loadWork(BotContext ctx) {
		if (load == null) {
			load = new LoadState();
		}
		if (ctx.tick() < settleUntil) {
			return TaskStatus.RUNNING;
		}
		AbstractContainerMenu menu = openMenu;
		Planned pl = planned.get(visit);
		if (pl == null) {
			return finishVisit(ctx);
		}
		Slot in = menu.getSlot(INPUT);
		Slot fuel = menu.getSlot(FUEL);
		Slot res = menu.getSlot(RESULT);
		switch (load.step) {
			case TAKE_RESULT -> {
				if (!menu.getCarried().isEmpty()) {
					return abort(ctx, "cursor not empty at the furnace " + visit.toShortString());
				}
				if (!res.hasItem()) {
					load.step = LoadStep.COMPUTE;
					return TaskStatus.RUNNING;
				}
				load.resultBefore = res.getItem().getCount();
				load.resultItem = Ids.of(res.getItem());
				ctx.mc().gameMode.handleContainerInput(menu.containerId, RESULT, 0, ContainerInput.QUICK_MOVE, ctx.player());
				settleUntil = ctx.tick() + SETTLE;
				load.step = LoadStep.VERIFY_RESULT;
				return TaskStatus.RUNNING;
			}
			case VERIFY_RESULT -> {
				int taken = taken(res, load.resultItem, load.resultBefore);
				if (taken < 0) {
					return abort(ctx, "furnace result slot at " + visit.toShortString() + " changed unexpectedly");
				}
				if (taken > 0) {
					collected(ctx, load.resultItem, taken, visit);
				}
				if (res.hasItem()) {
					// inventory full: this furnace cannot smelt something else now
					notes.add("output left in " + visit.toShortString() + " (inventory full)");
					busy.add(visit);
					return finishVisit(ctx);
				}
				load.step = LoadStep.COMPUTE;
				return TaskStatus.RUNNING;
			}
			case COMPUTE -> {
				Set<Integer> reserved = SmeltWorld.reservedSlots(ctx, SmeltWorld.reservedIds(ctx));
				String inItem = in.hasItem() ? Ids.of(in.getItem()) : "";
				int inCount = in.hasItem() ? in.getItem().getCount() : 0;
				if (in.hasItem() && (!inItem.equals(pl.item) || !SmeltWorld.plain(in.getItem()))) {
					Log.info("smelt: furnace " + visit.toShortString() + " is busy with " + inItem + " x" + inCount);
					busy.add(visit);
					return finishVisit(ctx);
				}
				if (pl.wantTotal < 0) {
					pl.wantTotal = Math.min(SmeltPlanner.SLOT_CAP, inCount + pl.count);
					pl.baseline = inCount;
				}
				List<SmeltWorld.Fuel> fuels = SmeltWorld.fuels(ctx, reserved);
				String slotFuel = fuel.hasItem() ? Ids.of(fuel.getItem()) : "";
				int slotFuelCount = fuel.hasItem() ? fuel.getItem().getCount() : 0;
				int slotFuelBurn = fuel.hasItem() ? SmeltWorld.burnTicks(fuel.getItem()) : 0;
				String useFuel = pl.fuel;
				if (fuel.hasItem() && SmeltWorld.plain(fuel.getItem()) && fuels.stream().anyMatch(f -> f.id().equals(slotFuel))) {
					useFuel = slotFuel; // top up what is already there
				}
				final String planFuel = useFuel;
				SmeltWorld.Fuel f = fuels.stream().filter(x -> x.id().equals(planFuel)).findFirst().orElse(null);
				if (!fuel.hasItem() && (f == null || f.usable() <= 0) && !fuels.isEmpty()) {
					f = fuels.get(0); // the planned fuel ran out: use the best one left
				}
				final String chosen = f == null ? planFuel : f.id();
				int haveInput = SmeltWorld.usableInputs(ctx, List.of(pl.item), reserved).getOrDefault(pl.item, 0);
				SmeltPlanner.Addition add = SmeltPlanner.adapt(pl.item, pl.wantTotal, inItem, inCount, chosen,
						f == null ? 0 : f.burnTicks(), slotFuel, slotFuelCount, slotFuelBurn, haveInput, f == null ? 0 : f.usable(),
						Math.min(in.getMaxStackSize(), SmeltPlanner.SLOT_CAP));
				if (fuel.hasItem() && !SmeltWorld.plain(fuel.getItem()) && add.fuel() > 0) {
					add = new SmeltPlanner.Addition(add.input(), 0, "fuel slot holds a special item");
				}
				if (add.input() <= 0 && add.fuel() <= 0) {
					if (inCount > 0 && inItem.equals(pl.item)) {
						register(ctx, pl, inCount);
					} else if (!add.reason().isEmpty()) {
						Log.info("smelt: not loading " + visit.toShortString() + ": " + add.reason());
					}
					return finishVisit(ctx);
				}
				load.expectInput = inCount + add.input();
				load.inputAdded = add.input();
				load.addFuel = add.fuel();
				load.fuel = chosen;
				load.expectFuel = (chosen.equals(slotFuel) ? slotFuelCount : 0) + add.fuel();
				if (add.input() > 0) {
					load.mover = new SlotMover(menu, INPUT, pl.item, add.input(), reserved);
					load.step = LoadStep.MOVE_INPUT;
				} else {
					load.step = LoadStep.MOVE_FUEL;
					load.mover = new SlotMover(menu, FUEL, chosen, add.fuel(), reserved);
				}
				return TaskStatus.RUNNING;
			}
			case MOVE_INPUT, MOVE_FUEL -> {
				SlotMover.Result r = load.mover.tick(ctx);
				if (r == SlotMover.Result.FAILED) {
					return abort(ctx, "loading the furnace at " + visit.toShortString() + " failed: " + load.mover.error());
				}
				if (r == SlotMover.Result.DONE) {
					settleUntil = ctx.tick() + SETTLE;
					load.step = load.step == LoadStep.MOVE_INPUT ? LoadStep.VERIFY_INPUT : LoadStep.VERIFY_FUEL;
				}
				return TaskStatus.RUNNING;
			}
			case VERIFY_INPUT -> {
				if (!menu.getCarried().isEmpty() || !matches(in, pl.item, load.expectInput, 1)) {
					return abort(ctx, "furnace input at " + visit.toShortString() + " is " + describe(in) + ", expected "
							+ Ids.shortId(pl.item) + " x" + load.expectInput);
				}
				progressed(ctx);
				if (load.addFuel > 0) {
					Set<Integer> reserved = SmeltWorld.reservedSlots(ctx, SmeltWorld.reservedIds(ctx));
					load.mover = new SlotMover(menu, FUEL, load.fuel, load.addFuel, reserved);
					load.step = LoadStep.MOVE_FUEL;
					return TaskStatus.RUNNING;
				}
				return loadedOk(ctx, pl, in);
			}
			case VERIFY_FUEL -> {
				if (!menu.getCarried().isEmpty() || !matches(fuel, load.fuel, load.expectFuel, 1)) {
					return abort(ctx, "furnace fuel at " + visit.toShortString() + " is " + describe(fuel) + ", expected "
							+ Ids.shortId(load.fuel) + " x" + load.expectFuel);
				}
				return loadedOk(ctx, pl, in);
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus loadedOk(BotContext ctx, Planned pl, Slot in) {
		int now = in.hasItem() && Ids.of(in.getItem()).equals(pl.item) ? in.getItem().getCount() : 0;
		// counted against the slot as it was at the first open, so a load interrupted half way is not lost
		int added = Math.max(0, Math.min(load.expectInput, pl.wantTotal) - pl.baseline - pl.counted);
		pl.counted += added;
		SmeltEvents.log(SmeltEvents.Type.SMELT_LOADED, "pos=" + pos(visit) + " type=" + pl.kind.id + " item=" + pl.item
				+ " count=" + added + " input=" + now + " fuel=" + (load.addFuel > 0 ? load.fuel + "x" + load.addFuel : "none"));
		loadedTotal += added;
		roundLoaded += added;
		register(ctx, pl, Math.max(now, 1));
		progressed(ctx);
		return finishVisit(ctx);
	}

	private void register(BotContext ctx, Planned pl, int count) {
		Loaded l = loaded.get(visit);
		if (l == null) {
			loaded.put(visit, new Loaded(pl.kind, pl.item, count, ctx.tick()));
		} else {
			l.lastSeen = count;
			l.seenAt = ctx.tick();
		}
	}

	private void scheduleWait(BotContext ctx) {
		long latest = ctx.tick();
		for (Loaded l : loaded.values()) {
			latest = Math.max(latest, l.seenAt + (long) l.lastSeen * l.kind.ticksPerItem);
		}
		readyAt = latest + WAIT_MARGIN;
		long secs = (readyAt - ctx.tick() + 19) / 20;
		SmeltEvents.log(SmeltEvents.Type.SMELT_WAIT, "seconds=" + secs + " furnaces=" + loaded.size());
		log(ctx, "waiting " + secs + " s for " + loaded.size() + " furnace(s)");
		phase(ctx, Phase.WAIT);
	}

	// ------------------------------------------------------------------ wait + collect

	private TaskStatus waitPhase(BotContext ctx) {
		if (ctx.tick() < readyAt) {
			return TaskStatus.RUNNING;
		}
		queue.clear();
		queue.addAll(nearestFirst(ctx, loaded.keySet()));
		progressed(ctx);
		phase(ctx, Phase.COLLECT);
		return TaskStatus.RUNNING;
	}

	private TaskStatus collect(BotContext ctx) {
		if (visit == null) {
			if (queue.isEmpty()) {
				return afterCollect(ctx);
			}
			beginVisit(ctx, queue.remove(0));
			collect = new CollectState();
		}
		return visitTick(ctx, true, this::collectWork);
	}

	private boolean needDeposit;

	private TaskStatus collectWork(BotContext ctx) {
		if (collect == null) {
			collect = new CollectState();
		}
		if (ctx.tick() < settleUntil) {
			return TaskStatus.RUNNING;
		}
		AbstractContainerMenu menu = openMenu;
		Slot in = menu.getSlot(INPUT);
		Slot res = menu.getSlot(RESULT);
		Loaded l = loaded.get(visit);
		if (!menu.getCarried().isEmpty()) {
			return abort(ctx, "cursor not empty at the furnace " + visit.toShortString());
		}
		switch (collect.step) {
			case TAKE_RESULT -> {
				if (!res.hasItem()) {
					collect.step = CollectStep.CHECK_INPUT;
					return TaskStatus.RUNNING;
				}
				collect.resultBefore = res.getItem().getCount();
				collect.resultItem = Ids.of(res.getItem());
				ctx.mc().gameMode.handleContainerInput(menu.containerId, RESULT, 0, ContainerInput.QUICK_MOVE, ctx.player());
				settleUntil = ctx.tick() + SETTLE;
				collect.step = CollectStep.VERIFY_RESULT;
				return TaskStatus.RUNNING;
			}
			case VERIFY_RESULT -> {
				int taken = taken(res, collect.resultItem, collect.resultBefore);
				if (taken < 0) {
					return abort(ctx, "furnace result slot at " + visit.toShortString() + " changed unexpectedly");
				}
				if (taken > 0) {
					collected(ctx, collect.resultItem, taken, visit);
				}
				if (res.hasItem() && taken == 0) {
					needDeposit = true; // inventory full: deposit, then come back
					return finishVisit(ctx);
				}
				collect.step = res.hasItem() ? CollectStep.TAKE_RESULT : CollectStep.CHECK_INPUT;
				return TaskStatus.RUNNING;
			}
			case CHECK_INPUT -> {
				if (l == null) {
					return finishVisit(ctx);
				}
				boolean ours = in.hasItem() && Ids.of(in.getItem()).equals(l.item);
				if (!ours) {
					loaded.remove(visit); // done (or someone replaced it)
					return finishVisit(ctx);
				}
				int n = in.getItem().getCount();
				if (n < l.lastSeen) {
					l.lastSeen = n;
					l.seenAt = ctx.tick();
					return finishVisit(ctx); // still smelting: wait for it
				}
				// nothing smelted since the last visit (no fuel, output blocked): take the input back
				collect.inputBefore = n;
				SmeltEvents.log(SmeltEvents.Type.SMELT_STUCK, "pos=" + pos(visit) + " item=" + l.item + " count=" + n);
				ctx.mc().gameMode.handleContainerInput(menu.containerId, INPUT, 0, ContainerInput.QUICK_MOVE, ctx.player());
				settleUntil = ctx.tick() + SETTLE;
				collect.step = CollectStep.VERIFY_TAKE_BACK;
				return TaskStatus.RUNNING;
			}
			case VERIFY_TAKE_BACK -> {
				if (l == null) {
					return finishVisit(ctx);
				}
				int left = in.hasItem() && Ids.of(in.getItem()).equals(l.item) ? in.getItem().getCount() : 0;
				if (left >= collect.inputBefore) {
					needDeposit = true;
					notes.add(Ids.shortId(l.item) + " x" + left + " left in the furnace at " + visit.toShortString());
				} else {
					loadedTotal = Math.max(0, loadedTotal - (collect.inputBefore - left));
				}
				notes.add("the furnace at " + visit.toShortString() + " stopped (no fuel?)");
				loaded.remove(visit);
				busy.add(visit); // not used again in this run
				return finishVisit(ctx);
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus afterCollect(BotContext ctx) {
		if (needDeposit) {
			needDeposit = false;
			deposit = new DepositProcess();
			phase(ctx, Phase.MID_DEPOSIT);
			return TaskStatus.RUNNING;
		}
		if (!loaded.isEmpty()) {
			scheduleWait(ctx);
			return TaskStatus.RUNNING;
		}
		if (roundLoaded > 0 && remainingRequest() > 0 && round < MAX_ROUNDS) {
			phase(ctx, Phase.SCAN); // more material may be left: next round
			return TaskStatus.RUNNING;
		}
		phase(ctx, Phase.FINAL_DEPOSIT);
		return TaskStatus.RUNNING;
	}

	private TaskStatus midDeposit(BotContext ctx) {
		TaskStatus st = deposit.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return st;
		}
		DepositProcess p = deposit;
		deposit = null;
		p.abort(ctx);
		if (st.state() == TaskStatus.State.FAILED) {
			return abort(ctx, "inventory full and the deposit failed: " + st.message());
		}
		Log.event(Events.Type.DEPOSITED, "items=" + p.deposited() + " containers=" + p.chestsUsed() + " smelt=true");
		ctx.bot().stats().deposits++;
		laterDeposited += p.deposited();
		progressed(ctx);
		storeThenCollect = true; // cooked food is kept by the deposit: store the surplus too, then collect again
		return startStoreFood(ctx);
	}

	private boolean storeThenCollect;

	private TaskStatus backToCollect(BotContext ctx) {
		storeThenCollect = false;
		if (InventoryUtil.freeSlots(ctx.player()) == 0) {
			return abort(ctx, "inventory still full after depositing");
		}
		queue.clear();
		queue.addAll(nearestFirst(ctx, loaded.keySet()));
		phase(ctx, loaded.isEmpty() ? Phase.FINAL_DEPOSIT : Phase.COLLECT);
		return TaskStatus.RUNNING;
	}

	private TaskStatus finalDeposit(BotContext ctx) {
		if (deposit == null) {
			if (!DepositProcess.hasDepositable(ctx)) {
				return startStoreFood(ctx);
			}
			deposit = new DepositProcess();
		}
		TaskStatus st = deposit.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return st;
		}
		DepositProcess p = deposit;
		deposit = null;
		p.abort(ctx);
		if (st.state() == TaskStatus.State.DONE) {
			Log.event(Events.Type.DEPOSITED, "items=" + p.deposited() + " containers=" + p.chestsUsed() + " smelt=true");
			ctx.bot().stats().deposits++;
			laterDeposited += p.deposited();
		} else {
			depositNote = "could not deposit the results: " + st.message();
		}
		return startStoreFood(ctx);
	}

	// ------------------------------------------------------------------ cooked food beyond one stack

	/**
	 * The normal deposit keeps all good food, so cooked food would pile up in the inventory: one stack of
	 * each cooked food stays with the bot, the rest goes into the home chests.
	 */
	private TaskStatus startStoreFood(BotContext ctx) {
		queue.clear();
		if (!foodToStore(ctx).isEmpty()) {
			queue.addAll(nearestFirst(ctx, chests));
		}
		phase(ctx, Phase.STORE_FOOD);
		return TaskStatus.RUNNING;
	}

	private static final Set<String> FOOD_OUTPUTS = foodOutputs();

	private static Set<String> foodOutputs() {
		Set<String> out = new HashSet<>();
		for (String in : SmeltRules.defaultItems()) {
			SmeltRules.Entry e = SmeltRules.entry(in);
			if (e != null && e.category() == SmeltRules.Category.FOOD) {
				out.add("minecraft:" + e.output());
			}
		}
		return out;
	}

	/** Inventory indices (0-35) of cooked food stacks beyond the largest stack of each kind. */
	private static List<Integer> foodToStore(BotContext ctx) {
		Set<Integer> keep = SmeltWorld.reservedSlots(ctx, FOOD_OUTPUTS);
		List<Integer> out = new ArrayList<>();
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && !keep.contains(i) && FOOD_OUTPUTS.contains(Ids.of(s))) {
				out.add(i);
			}
		}
		return out;
	}

	private int stored;
	private int storedLogged;

	private TaskStatus storeFood(BotContext ctx) {
		if (visit == null) {
			if (queue.isEmpty() || foodToStore(ctx).isEmpty()) {
				if (stored > storedLogged) {
					SmeltEvents.log(SmeltEvents.Type.SMELT_STORED, "items=" + (stored - storedLogged));
					storedLogged = stored;
				}
				return storeThenCollect ? backToCollect(ctx) : finish(ctx);
			}
			beginVisit(ctx, queue.remove(0));
		}
		return visitTick(ctx, false, this::storeWork);
	}

	private TaskStatus storeWork(BotContext ctx) {
		if (ctx.tick() < settleUntil) {
			return TaskStatus.RUNNING;
		}
		AbstractContainerMenu menu = openMenu;
		if (!menu.getCarried().isEmpty()) {
			return abort(ctx, "cursor not empty while storing food in the chest at " + visit.toShortString());
		}
		long sum = 0;
		for (String id : FOOD_OUTPUTS) {
			sum += SmeltWorld.count(ctx, id);
		}
		if (lastCountSum >= 0) {
			if (sum >= lastCountSum) {
				futile++;
			} else {
				stored += (int) (lastCountSum - sum);
				futile = 0;
				progressed(ctx);
			}
		}
		List<Integer> todo = foodToStore(ctx);
		if (todo.isEmpty() || futile >= 2) {
			return finishVisit(ctx); // done, or this container is full
		}
		int clicks = 0;
		for (Slot s : menu.slots) {
			if (clicks >= 3) {
				break;
			}
			if (s.container instanceof Inventory && todo.contains(s.getContainerSlot()) && s.hasItem()) {
				ctx.mc().gameMode.handleContainerInput(menu.containerId, s.index, 0, ContainerInput.QUICK_MOVE, ctx.player());
				clicks++;
			}
		}
		if (clicks == 0) {
			return finishVisit(ctx);
		}
		lastCountSum = sum;
		settleUntil = ctx.tick() + SETTLE;
		return TaskStatus.RUNNING;
	}

	private TaskStatus finish(BotContext ctx) {
		phase = Phase.FINISHED;
		int out = outputs.values().stream().mapToInt(Integer::intValue).sum();
		SmeltEvents.log(SmeltEvents.Type.SMELT_DONE, "loaded=" + loadedTotal + " collected=" + out + " rounds=" + round);
		return TaskStatus.done(summary());
	}

	// ------------------------------------------------------------------ furnace placement

	private TaskStatus place(BotContext ctx, BlockPos homePos) {
		if (placeAt == null) {
			placeAt = findPlaceSpot(ctx, homePos);
			if (placeAt == null) {
				return nothingToDo(ctx, "no furnace near home and no free spot next to the home chests to place one");
			}
			actionDone = false;
			phaseStart = ctx.tick();
			Log.info("smelt: placing a furnace at " + placeAt.toShortString());
		}
		BlockPos below = placeAt.below();
		if (SmeltWorld.kindAt(ctx, placeAt) != null) {
			SmeltEvents.log(SmeltEvents.Type.SMELT_FURNACE_PLACED, "pos=" + pos(placeAt) + " type=" + SmeltWorld.kindAt(ctx, placeAt).id);
			ctx.chat().notifyOwners("Placed a " + SmeltWorld.kindAt(ctx, placeAt).id.replace('_', ' ') + " at " + placeAt.toShortString());
			progressed(ctx);
			placeAt = null;
			phase(ctx, Phase.SCAN);
			return TaskStatus.RUNNING;
		}
		if (!placeable(ctx, placeAt)) {
			placeAt = null; // the spot changed: look again
			return TaskStatus.RUNNING;
		}
		boolean inReach = ctx.player().isWithinBlockInteractionRange(below, -0.5);
		long t = ctx.tick() - phaseStart;
		if (!inReach) {
			if (!actionDone) {
				actionDone = BaritoneBridge.goNear(placeAt, 2);
			} else if (t > WALK_TIMEOUT || t > 40 && !BaritoneBridge.isGoalActive()) {
				return nothingToDo(ctx, "cannot get next to " + placeAt.toShortString() + " to place a furnace");
			}
			return TaskStatus.RUNNING;
		}
		BaritoneBridge.cancelAll();
		if (!InventoryUtil.canClick(ctx.player())) {
			closeIfOpen(ctx);
			return TaskStatus.RUNNING;
		}
		int slot = furnaceItemSlot(ctx);
		if (slot < 0) {
			return nothingToDo(ctx, "the furnace item is gone");
		}
		int hb = InventoryUtil.select(ctx.mc(), ctx.player(), slot);
		if (hb < 0 || SmeltWorld.kindOf(net.minecraft.world.level.block.Block.byItem(ctx.player().getMainHandItem().getItem())) == null) {
			return TaskStatus.RUNNING; // selected next tick
		}
		Vec3 hit = Vec3.atCenterOf(below).add(0, 0.5, 0);
		if (placeTick < 0) {
			Look.at(ctx.player(), hit); // turn first; place on the next tick
			placeTick = ctx.tick();
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() == placeTick) {
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() - placeTick == 1) {
			Look.at(ctx.player(), hit);
			ctx.mc().gameMode.useItemOn(ctx.player(), InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, below, false));
			return TaskStatus.RUNNING;
		}
		if (ctx.tick() - placeTick > 20) {
			placeTick = -1;
			if (++placeAttempts >= 3) {
				return nothingToDo(ctx, "placing a furnace at " + placeAt.toShortString() + " did not work");
			}
		}
		return TaskStatus.RUNNING;
	}

	private long placeTick = -1;
	private int placeAttempts;

	private static int furnaceItemSlot(BotContext ctx) {
		return InventoryUtil.find(ctx.player(), s -> SmeltWorld.plain(s)
				&& SmeltWorld.kindOf(net.minecraft.world.level.block.Block.byItem(s.getItem())) != null);
	}

	/** Air next to a home chest, on a sturdy non-interactive block, inside the home zone, outside field and pen. */
	private BlockPos findPlaceSpot(BotContext ctx, BlockPos homePos) {
		List<BlockPos> spots = new ArrayList<>();
		for (BlockPos c : chests) {
			for (Direction d : Direction.Plane.HORIZONTAL) {
				BlockPos p = c.relative(d);
				if (placeable(ctx, p)) {
					spots.add(p);
				}
			}
		}
		spots.sort(Comparator.comparingDouble(p -> p.distSqr(homePos)));
		return spots.isEmpty() ? null : spots.get(0);
	}

	private boolean placeable(BotContext ctx, BlockPos p) {
		Home h = ctx.cfg().home;
		if (h == null || !HomeZone.contains(h.x(), h.y(), h.z(), ctx.cfg().depositRadius, p.getX(), p.getY(), p.getZ())) {
			return false;
		}
		if (inArea(ctx.cfg().field, ctx, p) || inArea(ctx.cfg().pen, ctx, p)) {
			return false;
		}
		var level = ctx.level();
		if (!level.getBlockState(p).isAir()) {
			return false;
		}
		BlockPos below = p.below();
		var bs = level.getBlockState(below);
		var b = bs.getBlock();
		// a full, sturdy block without a use action: clicking its top face places the furnace on it
		if (!bs.isFaceSturdy(level, below, Direction.UP) || !bs.isCollisionShapeFullBlock(level, below)
				|| b instanceof net.minecraft.world.level.block.EntityBlock || b instanceof net.minecraft.world.level.block.RespawnAnchorBlock
				|| b instanceof net.minecraft.world.level.block.TrapDoorBlock || b instanceof net.minecraft.world.level.block.FenceGateBlock
				|| b instanceof net.minecraft.world.level.block.DoorBlock
				|| b instanceof net.minecraft.world.level.block.CraftingTableBlock || b instanceof net.minecraft.world.level.block.CartographyTableBlock
				|| b instanceof net.minecraft.world.level.block.LoomBlock || b instanceof net.minecraft.world.level.block.NoteBlock) {
			return false;
		}
		return ctx.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new net.minecraft.world.phys.AABB(p)).isEmpty();
	}

	private static boolean inArea(Box b, BotContext ctx, BlockPos p) {
		return b != null && b.dimension().equals(ctx.dimension()) && b.containsXZ(p.getX(), p.getZ())
				&& p.getY() >= b.minY() - 2 && p.getY() <= b.maxY() + 2;
	}

	// ------------------------------------------------------------------ container visits

	private interface Worker {
		TaskStatus work(BotContext ctx);
	}

	private void beginVisit(BotContext ctx, BlockPos p) {
		visit = p;
		openMenu = null;
		settleUntil = 0;
		lastCountSum = -1;
		futile = 0;
		step(ctx, Step.WALK);
	}

	private void step(BotContext ctx, Step s) {
		step = s;
		stepStart = ctx.tick();
		actionDone = false;
	}

	/**
	 * Walks to {@link #visit}, turns to it, opens it and then runs the worker while the expected menu
	 * stays open. {@code furnace}: a furnace menu of the block's kind is expected, else a chest menu.
	 */
	private TaskStatus visitTick(BotContext ctx, boolean furnace, Worker worker) {
		BlockPos p = visit;
		boolean valid = furnace ? SmeltWorld.kindAt(ctx, p) != null && SmeltWorld.kindAt(ctx, p) == kinds.get(p)
				: SmeltWorld.isStorage(ctx, p);
		switch (step) {
			case WALK -> {
				if (!valid) {
					Log.info("smelt: " + p.toShortString() + " is gone");
					loaded.remove(p);
					return skipVisit(ctx);
				}
				if (ctx.player().isWithinBlockInteractionRange(p, -0.5)) {
					BaritoneBridge.cancelAll();
					step(ctx, Step.AIM);
					return TaskStatus.RUNNING;
				}
				if (!actionDone) {
					actionDone = BaritoneBridge.goAdjacent(p);
				} else if (ctx.tick() - stepStart > WALK_TIMEOUT || ctx.tick() - stepStart > 40 && !BaritoneBridge.isGoalActive()) {
					if (ctx.player().isWithinBlockInteractionRange(p, 0.0)) {
						step(ctx, Step.AIM);
						return TaskStatus.RUNNING;
					}
					Log.warn("smelt: cannot reach " + p.toShortString());
					return skipVisit(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case AIM -> {
				if (ctx.player().containerMenu != ctx.player().inventoryMenu) {
					closeIfOpen(ctx); // a screen we did not open: close it before using the block
					return TaskStatus.RUNNING;
				}
				Look.at(ctx.player(), Vec3.atCenterOf(p));
				if (ctx.tick() > stepStart) {
					step(ctx, Step.OPEN);
				}
				return TaskStatus.RUNNING;
			}
			case OPEN -> {
				AbstractContainerMenu m = ctx.player().containerMenu;
				if (m != ctx.player().inventoryMenu) {
					boolean right = furnace ? SmeltWorld.menuIs(m, kinds.get(p)) : m instanceof ChestMenu;
					if (!right) {
						return abort(ctx, "opening " + p.toShortString() + " showed an unexpected screen ("
								+ m.getClass().getSimpleName() + ")");
					}
					if (furnace && !(m instanceof AbstractFurnaceMenu)) {
						return abort(ctx, "not a furnace menu");
					}
					openMenu = m;
					step(ctx, Step.WORK);
					settleUntil = ctx.tick() + SETTLE; // let the contents arrive
					return TaskStatus.RUNNING;
				}
				if (!actionDone) {
					actionDone = true;
					Look.at(ctx.player(), Vec3.atCenterOf(p));
					Vec3 center = Vec3.atCenterOf(p);
					Direction face = Direction.getApproximateNearest(ctx.player().getEyePosition().subtract(center));
					Vec3 hit = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
					ctx.mc().gameMode.useItemOn(ctx.player(), InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, p, false));
				} else if (ctx.tick() - stepStart > OPEN_TIMEOUT) {
					Log.warn("smelt: " + p.toShortString() + " did not open");
					return skipVisit(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case WORK -> {
				if (ctx.player().containerMenu != openMenu) {
					return abort(ctx, "the container at " + p.toShortString() + " was closed by someone else - smelting interrupted");
				}
				if (ctx.tick() - stepStart > WORK_TIMEOUT) {
					return abort(ctx, "timed out working at " + p.toShortString());
				}
				return worker.work(ctx);
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus skipVisit(BotContext ctx) {
		if (phase == Phase.LOAD && visit != null) {
			busy.add(visit);
		}
		if (phase == Phase.COLLECT && visit != null && unreachable.merge(visit, 1, Integer::sum) >= 3) {
			Loaded l = loaded.remove(visit);
			busy.add(visit);
			if (l != null) {
				notes.add(Ids.shortId(l.item) + " left in the furnace at " + visit.toShortString() + " (cannot reach it)");
			}
		}
		return finishVisit(ctx);
	}

	private final Map<BlockPos, Integer> unreachable = new HashMap<>();

	private TaskStatus finishVisit(BotContext ctx) {
		closeIfOpen(ctx);
		visit = null;
		openMenu = null;
		load = null;
		collect = null;
		settleUntil = 0;
		return TaskStatus.RUNNING;
	}

	private void closeIfOpen(BotContext ctx) {
		if (ctx.player().containerMenu != ctx.player().inventoryMenu) {
			ctx.player().closeContainer();
		}
		openMenu = null;
	}

	// ------------------------------------------------------------------ helpers

	/** Items taken from a result slot after a quick move; -1 if the slot now holds something else or more. */
	private static int taken(Slot res, String item, int before) {
		if (!res.hasItem()) {
			return before;
		}
		if (!Ids.of(res.getItem()).equals(item)) {
			return -1;
		}
		int now = res.getItem().getCount();
		return now > before ? (now - before <= 1 ? 0 : -1) : before - now;
	}

	private void collected(BotContext ctx, String item, int n, BlockPos at) {
		outputs.merge(item, n, Integer::sum);
		SmeltEvents.log(SmeltEvents.Type.SMELT_COLLECTED, "pos=" + pos(at) + " item=" + item + " count=" + n);
		progressed(ctx);
	}

	/** Slot holds {@code item} with a count in [expected - tolerance, expected] (empty allowed if that is 0). */
	private static boolean matches(Slot s, String item, int expected, int tolerance) {
		if (!s.hasItem()) {
			return expected - tolerance <= 0;
		}
		int n = s.getItem().getCount();
		return Ids.of(s.getItem()).equals(item) && n <= expected && n >= expected - tolerance;
	}

	private static String describe(Slot s) {
		return s.hasItem() ? Ids.shortId(Ids.of(s.getItem())) + " x" + s.getItem().getCount() : "empty";
	}

	private static List<BlockPos> nearestFirst(BotContext ctx, java.util.Collection<BlockPos> ps) {
		List<BlockPos> left = new ArrayList<>(ps);
		List<BlockPos> out = new ArrayList<>();
		BlockPos at = ctx.player().blockPosition();
		while (!left.isEmpty()) {
			BlockPos from = at;
			BlockPos best = left.stream().min(Comparator.comparingDouble(p -> p.distSqr(from))).orElseThrow();
			left.remove(best);
			out.add(best);
			at = best;
		}
		return out;
	}

	private static String pos(BlockPos p) {
		return p.getX() + "," + p.getY() + "," + p.getZ();
	}

	private static String positions(java.util.Collection<BlockPos> ps) {
		List<String> out = new ArrayList<>();
		ps.forEach(p -> out.add(p.toShortString()));
		return String.join("; ", out);
	}

	private static void log(BotContext ctx, String msg) {
		Log.info("smelt: " + msg);
	}
}
