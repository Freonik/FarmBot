package dev.farmbot.craft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Plans a craft from an inventory: which recipes to run in which order, including intermediates
 * (logs -> planks -> sticks), and what is missing. Pure logic over item-id counts.
 */
public final class CraftPlanner {
	/** One recipe executed {@code times} times. */
	public record Step(Recipe recipe, int times) {
	}

	/**
	 * @param missing ingredient key -> amount that could not be found or made ("#logs" for planks wood)
	 */
	/**
	 * @param used items taken from the given inventory (net, by item id): what a withdrawal must provide
	 */
	public record Plan(String target, int count, List<Step> steps, Map<String, Integer> missing, boolean needsTable,
			Map<String, Integer> used) {
		public boolean ok() {
			return missing.isEmpty() && !steps.isEmpty();
		}

		/** Human readable missing list, e.g. "3 iron_ingot, 1 #logs". */
		public String describeMissing() {
			StringBuilder b = new StringBuilder();
			missing.forEach((k, v) -> b.append(b.length() == 0 ? "" : ", ").append(v).append(' ')
					.append(k.replace("minecraft:", "").replace("#", "")));
			return b.toString();
		}
	}

	private static final int MAX_DEPTH = 6;

	private final Map<String, Integer> inv;
	private final List<Step> steps = new ArrayList<>();
	private final Map<String, Integer> missing = new LinkedHashMap<>();

	private CraftPlanner(Map<String, Integer> inventory) {
		this.inv = new LinkedHashMap<>(inventory);
	}

	/**
	 * @param target      output id ("minecraft:iron_pickaxe") or "minecraft:planks"
	 * @param count       number of output items wanted
	 * @param tableNearby a crafting table can be used without carrying one
	 */
	public static Plan plan(Map<String, Integer> inventory, String target, int count, boolean tableNearby) {
		String t = target.startsWith("minecraft:") ? target : "minecraft:" + target;
		if (count <= 0) {
			return new Plan(t, 0, List.of(), Map.of(), false, Map.of());
		}
		if (!isPlanks(t) && Recipes.get(t) == null) {
			return new Plan(t, count, List.of(), Map.of("recipe:" + t, count), false, Map.of());
		}
		CraftPlanner p = new CraftPlanner(inventory);
		p.make(t, count);
		boolean needsTable = p.steps.stream().anyMatch(s -> !s.recipe().fits2x2());
		if (needsTable && !tableNearby && p.missing.isEmpty()) {
			// bring a crafting table: use one from the inventory or make one (2x2 recipe) first
			CraftPlanner q = new CraftPlanner(inventory);
			if (q.count(TABLE) == 0) {
				q.craft(Recipes.get(TABLE.key()), 1, 0);
			}
			q.make(t, count);
			return q.result(t, count, true, inventory);
		}
		return p.result(t, count, needsTable, inventory);
	}

	private static final Ingredient TABLE = Ingredient.item("crafting_table");

	static boolean isPlanks(String id) {
		return id.equals("minecraft:planks") || id.endsWith("_planks");
	}

	private void make(String t, int count) {
		if (t.equals("minecraft:planks")) {
			satisfy(Ingredient.PLANKS, count, 0, false);
		} else if (t.endsWith("_planks")) {
			satisfy(Ingredient.item(t), count, 0, false);
		} else {
			Recipe r = Recipes.get(t);
			craft(r, ceilDiv(count, r.outputCount()), 0);
		}
	}

	private Plan result(String t, int count, boolean needsTable, Map<String, Integer> initial) {
		Map<String, Integer> used = new LinkedHashMap<>();
		initial.forEach((k, v) -> {
			int left = inv.getOrDefault(k, 0);
			if (v > left) {
				used.put(k, v - left);
			}
		});
		return new Plan(t, count, List.copyOf(steps), Map.copyOf(missing), needsTable, Map.copyOf(used));
	}

	/** Highest tier (index in {@link Recipes#TIERS}) of {@code tool} ("pickaxe") craftable within [minTier, maxTier]. */
	public static Plan bestTool(Map<String, Integer> inventory, String tool, int minTier, int maxTier, boolean tableNearby) {
		return bestTool(inventory, tool, minTier, maxTier, tableNearby, t -> true);
	}

	/** Like {@link #bestTool(Map, String, int, int, boolean)}, only tiers accepted by {@code tierOk}. */
	public static Plan bestTool(Map<String, Integer> inventory, String tool, int minTier, int maxTier, boolean tableNearby,
			java.util.function.IntPredicate tierOk) {
		for (int tier = Math.min(maxTier, Recipes.TIERS.size() - 1); tier >= Math.max(0, minTier); tier--) {
			if (!tierOk.test(tier)) {
				continue;
			}
			Plan p = plan(inventory, "minecraft:" + Recipes.TIERS.get(tier) + "_" + tool, 1, tableNearby);
			if (p.ok()) {
				return p;
			}
		}
		return null;
	}

	static int ceilDiv(int a, int b) {
		return (a + b - 1) / b;
	}

	int count(Ingredient ing) {
		int n = 0;
		for (Map.Entry<String, Integer> e : inv.entrySet()) {
			if (ing.matches(e.getKey())) {
				n += e.getValue();
			}
		}
		return n;
	}

	private void consume(Ingredient ing, int n) {
		for (Map.Entry<String, Integer> e : inv.entrySet()) {
			if (n <= 0) {
				break;
			}
			if (ing.matches(e.getKey()) && e.getValue() > 0) {
				int take = Math.min(n, e.getValue());
				e.setValue(e.getValue() - take);
				n -= take;
			}
		}
		inv.values().removeIf(v -> v <= 0);
	}

	private void add(String item, int n) {
		inv.merge(item, n, Integer::sum);
	}

	private void craft(Recipe r, int times, int depth) {
		for (Map.Entry<Ingredient, Integer> e : r.perCraft().entrySet()) {
			satisfy(e.getKey(), e.getValue() * times, depth + 1, true);
		}
		if (missing.isEmpty()) {
			addStep(r, times);
		}
	}

	private void addStep(Recipe r, int times) {
		int last = steps.size() - 1;
		if (last >= 0 && steps.get(last).recipe().output().equals(r.output())) {
			steps.set(last, new Step(steps.get(last).recipe(), steps.get(last).times() + times));
		} else {
			steps.add(new Step(r, times));
		}
		add(r.output(), r.outputCount() * times);
	}

	/** Makes sure {@code need} items matching {@code ing} exist, producing the deficit; then consumes them if asked. */
	private void satisfy(Ingredient ing, int need, int depth, boolean consume) {
		int have = count(ing);
		int missingBefore = missing.size();
		if (have < need && depth <= MAX_DEPTH) {
			produce(ing, need - have, depth);
			have = count(ing);
		}
		if (have < need) {
			if (missing.size() == missingBefore) {
				missing.merge(ing.key(), need - have, Integer::sum); // only base materials are reported
			}
			if (consume) {
				consume(ing, have);
			}
			return;
		}
		if (consume) {
			consume(ing, need);
		}
	}

	private void produce(Ingredient ing, int deficit, int depth) {
		if (ing == Ingredient.PLANKS || ing.key().endsWith("_planks")) {
			int remaining = deficit;
			for (String log : new ArrayList<>(inv.keySet())) {
				if (remaining <= 0) {
					break;
				}
				Recipe r = Recipes.planks(log);
				if (r == null || !ing.matches(r.output())) {
					continue;
				}
				int logs = inv.getOrDefault(log, 0);
				int times = Math.min(logs, ceilDiv(remaining, r.outputCount()));
				if (times <= 0) {
					continue;
				}
				consume(Ingredient.item(log), times);
				addStep(r, times);
				remaining -= r.outputCount() * times;
			}
			if (remaining > 0) {
				missing.merge("#logs", ceilDiv(remaining, 4), Integer::sum);
			}
			return;
		}
		Recipe r = Recipes.get(ing.key());
		if (r != null) {
			craft(r, ceilDiv(deficit, r.outputCount()), depth);
		}
	}
}
