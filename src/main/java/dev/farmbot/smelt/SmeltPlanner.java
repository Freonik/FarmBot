package dev.farmbot.smelt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Splits smeltable items over several furnaces and chooses fuel for each load. Pure logic,
 * Minecraft-free; every result is bounded by the furnace slot sizes.
 *
 * <p>Each furnace gets at most one item type (its input slot holds one stack). Item types are first
 * given one furnace each (most items first, preferring a blast furnace for ores and a smoker for food),
 * then free furnaces go to the type whose finishing time drops the most, and finally the items of a
 * type are spread so its furnaces finish at about the same time (a blast furnace/smoker gets twice as
 * many items as a furnace).
 */
public final class SmeltPlanner {
	/** Items per input slot / fuel per fuel slot (all relevant items stack to 64). */
	public static final int SLOT_CAP = 64;
	/** Cost of an item that does not fit in this round (dominates any time difference). */
	private static final long LEFTOVER_COST = 1_000_000_000L;

	/** A usable furnace; {@code id} is opaque to the planner (e.g. an index into the furnace list). */
	public record Furnace(int id, SmeltRules.Kind kind) {
	}

	/** Items of one type put into one furnace. */
	public record Load(int furnaceId, SmeltRules.Kind kind, String item, int count) {
		/** Ticks until this load is smelted. */
		public long ticks() {
			return (long) count * kind.ticksPerItem;
		}
	}

	/** A fuel the bot can burn: id, normal-furnace burn ticks, amount that may be used; best first. */
	public record FuelStock(String item, int burnTicks, int usable) {
	}

	/** A load with its fuel. {@code fuel} is "" when the load needs none (count 0). */
	public record FueledLoad(Load load, String fuel, int fuelCount) {
	}

	private SmeltPlanner() {
	}

	/**
	 * @param furnaces furnaces to use (empty ones; at most a few dozen)
	 * @param items    item id -> count to smelt this round (insertion order breaks ties)
	 * @return loads with count >= 1, at most one per furnace and at most {@link #SLOT_CAP} items each
	 */
	public static List<Load> plan(List<Furnace> furnaces, Map<String, Integer> items) {
		if (furnaces == null || furnaces.isEmpty() || items == null || items.isEmpty()) {
			return List.of();
		}
		// item types that at least one of the furnaces can smelt, most items first
		List<String> types = new ArrayList<>();
		Map<String, Integer> order = new HashMap<>();
		for (Map.Entry<String, Integer> e : items.entrySet()) {
			if (e.getValue() != null && e.getValue() > 0 && furnaces.stream().anyMatch(f -> SmeltRules.canSmelt(f.kind(), e.getKey()))) {
				order.put(e.getKey(), types.size());
				types.add(e.getKey());
			}
		}
		types.sort(Comparator.<String>comparingInt(t -> -items.get(t)).thenComparingInt(order::get));

		Map<Integer, String> assigned = new LinkedHashMap<>(); // furnace id -> type
		Map<String, List<Furnace>> byType = new LinkedHashMap<>();
		for (String t : types) {
			byType.put(t, new ArrayList<>());
		}
		// 1. one furnace per type, best kind first
		for (String t : types) {
			Furnace best = null;
			for (SmeltRules.Kind k : SmeltRules.preferredKinds(t)) {
				for (Furnace f : furnaces) {
					if (f.kind() == k && !assigned.containsKey(f.id())) {
						best = f;
						break;
					}
				}
				if (best != null) {
					break;
				}
			}
			if (best != null) {
				assigned.put(best.id(), t);
				byType.get(t).add(best);
			}
		}
		// 2. give each remaining furnace to the type that gains the most from it
		while (true) {
			long bestGain = 0;
			Furnace bestF = null;
			String bestT = null;
			for (Furnace f : furnaces) {
				if (assigned.containsKey(f.id())) {
					continue;
				}
				for (String t : types) {
					List<Furnace> s = byType.get(t);
					if (s.isEmpty() || !SmeltRules.canSmelt(f.kind(), t)) {
						continue;
					}
					long before = cost(s, items.get(t));
					List<Furnace> with = new ArrayList<>(s);
					with.add(f);
					long gain = before - cost(with, items.get(t));
					if (gain > bestGain) {
						bestGain = gain;
						bestF = f;
						bestT = t;
					}
				}
			}
			if (bestF == null) {
				break;
			}
			assigned.put(bestF.id(), bestT);
			byType.get(bestT).add(bestF);
		}
		// 3. spread each type over its furnaces
		List<Load> out = new ArrayList<>();
		for (String t : types) {
			List<Furnace> s = byType.get(t);
			int[] counts = distribute(s, items.get(t));
			for (int i = 0; i < s.size(); i++) {
				if (counts[i] > 0) {
					out.add(new Load(s.get(i).id(), s.get(i).kind(), t, counts[i]));
				}
			}
		}
		out.sort(Comparator.comparingInt(Load::furnaceId));
		return out;
	}

	/** Finishing time of {@code n} items on these furnaces, plus a large cost per item that does not fit. */
	static long cost(List<Furnace> s, int n) {
		int[] c = distribute(s, n);
		long makespan = 0;
		int placed = 0;
		for (int i = 0; i < s.size(); i++) {
			makespan = Math.max(makespan, (long) c[i] * s.get(i).kind().ticksPerItem);
			placed += c[i];
		}
		return makespan + (long) (n - placed) * LEFTOVER_COST;
	}

	/**
	 * Gives each item to the furnace that would finish it first (ties: earlier furnace), at most
	 * {@link #SLOT_CAP} per furnace. O(min(n, cap * furnaces) * furnaces).
	 */
	static int[] distribute(List<Furnace> s, int n) {
		int[] c = new int[s.size()];
		int left = Math.min(Math.max(0, n), SLOT_CAP * s.size());
		while (left > 0) {
			int best = -1;
			long bestT = Long.MAX_VALUE;
			for (int i = 0; i < s.size(); i++) {
				if (c[i] >= SLOT_CAP) {
					continue;
				}
				long t = (long) (c[i] + 1) * s.get(i).kind().ticksPerItem;
				if (t < bestT) {
					bestT = t;
					best = i;
				}
			}
			if (best < 0) {
				break;
			}
			c[best]++;
			left--;
		}
		return c;
	}

	/**
	 * Chooses fuel for each load, biggest load first: the most preferred fuel that covers the whole load
	 * (and fits in a fuel slot); otherwise the most preferred fuel that is left, and the load shrinks to
	 * what that fuel can smelt. Loads that no fuel can serve get count 0.
	 *
	 * @param fuels available fuels, best first
	 * @return one entry per load, in the order of {@code loads}
	 */
	public static List<FueledLoad> assignFuel(List<Load> loads, List<FuelStock> fuels) {
		List<FueledLoad> out = new ArrayList<>();
		if (loads == null) {
			return out;
		}
		int[] left = new int[fuels == null ? 0 : fuels.size()];
		for (int i = 0; i < left.length; i++) {
			left[i] = Math.max(0, fuels.get(i).usable());
		}
		List<Integer> idx = new ArrayList<>();
		for (int i = 0; i < loads.size(); i++) {
			idx.add(i);
		}
		idx.sort(Comparator.<Integer>comparingInt(i -> -loads.get(i).count()).thenComparingInt(i -> i));
		FueledLoad[] res = new FueledLoad[loads.size()];
		for (int i : idx) {
			Load l = loads.get(i);
			FueledLoad r = null;
			for (int f = 0; f < left.length && r == null; f++) {
				int burn = fuels.get(f).burnTicks();
				int need = FuelRules.fuelNeeded(l.count(), burn);
				if (burn > 0 && need <= left[f] && need <= SLOT_CAP) {
					left[f] -= need;
					r = new FueledLoad(l, fuels.get(f).item(), need);
				}
			}
			for (int f = 0; f < left.length && r == null; f++) {
				int burn = fuels.get(f).burnTicks();
				int units = Math.min(left[f], SLOT_CAP);
				int n = Math.min(l.count(), FuelRules.itemsSmelted(units, burn));
				if (n > 0) {
					int need = FuelRules.fuelNeeded(n, burn);
					left[f] -= need;
					r = new FueledLoad(new Load(l.furnaceId(), l.kind(), l.item(), n), fuels.get(f).item(), need);
				}
			}
			res[i] = r != null ? r : new FueledLoad(new Load(l.furnaceId(), l.kind(), l.item(), 0), "", 0);
		}
		for (FueledLoad r : res) {
			out.add(r);
		}
		return out;
	}

	/** What to add to a furnace that is open right now. */
	public record Addition(int input, int fuel, String reason) {
		public static final Addition NONE = new Addition(0, 0, "");
	}

	/**
	 * Adapts a planned load to the furnace's real contents.
	 *
	 * @param item           the input to add
	 * @param wantTotal      wanted input slot count after loading (items already there + planned)
	 * @param inputItem      current input slot item ("" if empty), {@code inputCount} its count
	 * @param fuelItem       fuel we would add; {@code fuelBurn} its burn ticks
	 * @param slotFuelItem   current fuel slot item ("" if empty), {@code slotFuelCount}, {@code slotFuelBurn}
	 *                       (burn ticks of what is there, 0 if unknown)
	 * @param haveInput      usable input in the inventory; {@code haveFuel} usable fuel in the inventory
	 * @param slotCap        input/fuel slot capacity (64)
	 */
	public static Addition adapt(String item, int wantTotal, String inputItem, int inputCount, String fuelItem, int fuelBurn,
			String slotFuelItem, int slotFuelCount, int slotFuelBurn, int haveInput, int haveFuel, int slotCap) {
		boolean inputEmpty = inputItem == null || inputItem.isEmpty() || inputCount <= 0;
		if (!inputEmpty && !inputItem.equals(item)) {
			return new Addition(0, 0, "busy with " + inputItem);
		}
		int current = inputEmpty ? 0 : inputCount;
		int addIn = Math.max(0, Math.min(Math.min(wantTotal - current, slotCap - current), haveInput));
		boolean fuelEmpty = slotFuelItem == null || slotFuelItem.isEmpty() || slotFuelCount <= 0;
		boolean sameFuel = !fuelEmpty && slotFuelItem.equals(fuelItem);
		long coverage = fuelEmpty ? 0 : (long) slotFuelCount * Math.max(0, slotFuelBurn);
		int maxAddFuel;
		int burn;
		if (fuelEmpty || sameFuel) {
			burn = fuelBurn;
			maxAddFuel = burn <= 0 ? 0 : Math.max(0, Math.min(haveFuel, slotCap - (fuelEmpty ? 0 : slotFuelCount)));
		} else {
			burn = 0; // another fuel is in the slot: we cannot add ours
			maxAddFuel = 0;
		}
		long maxTicks = coverage + (long) maxAddFuel * Math.max(0, burn);
		int maxTotal = (int) Math.min(Integer.MAX_VALUE, maxTicks / FuelRules.TICKS_PER_ITEM);
		int total = Math.min(current + addIn, Math.max(maxTotal, 0));
		addIn = Math.max(0, total - current);
		total = current + addIn;
		long missing = (long) total * FuelRules.TICKS_PER_ITEM - coverage;
		int addFuel = missing <= 0 || burn <= 0 ? 0 : (int) Math.min(maxAddFuel, (missing + burn - 1) / burn);
		String reason = addIn == 0 && current + addIn < wantTotal ? (haveInput <= 0 ? "no input left"
				: current >= slotCap ? "input slot full" : "not enough fuel") : "";
		return new Addition(addIn, addFuel, reason);
	}
}
