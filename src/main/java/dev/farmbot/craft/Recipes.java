package dev.farmbot.craft;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The recipes FarmBot can craft (vanilla shapes). Planks are per log type (see {@link #planks}).
 */
public final class Recipes {
	private static final Map<String, Recipe> BY_OUTPUT = new LinkedHashMap<>();

	private static final Map<Character, Ingredient> L = Map.of(
			'P', Ingredient.PLANKS, 'S', Ingredient.STICK, 'C', Ingredient.STONE, 'I', Ingredient.IRON,
			'D', Ingredient.DIAMOND, 'K', Ingredient.COAL, 'W', Ingredient.WHEAT);

	static {
		add(Recipe.shaped("stick", 4, L, "P", "P"));
		add(Recipe.shaped("crafting_table", 1, L, "PP", "PP"));
		add(Recipe.shaped("torch", 4, L, "K", "S"));
		add(Recipe.shaped("chest", 1, L, "PPP", "P P", "PPP"));
		add(Recipe.shaped("furnace", 1, L, "CCC", "C C", "CCC"));
		add(Recipe.shaped("bread", 1, L, "WWW"));
		add(Recipe.shaped("shears", 1, L, " I", "I "));
		add(Recipe.shaped("bucket", 1, L, "I I", " I "));
		tools("wooden", 'P');
		tools("stone", 'C');
		tools("iron", 'I');
		tools("diamond", 'D');
	}

	private static void tools(String tier, char m) {
		add(Recipe.shaped(tier + "_pickaxe", 1, L, "" + m + m + m, " S ", " S "));
		add(Recipe.shaped(tier + "_axe", 1, L, "" + m + m, "" + m + "S", " S"));
		add(Recipe.shaped(tier + "_shovel", 1, L, "" + m, "S", "S"));
		add(Recipe.shaped(tier + "_sword", 1, L, "" + m, "" + m, "S"));
	}

	private static void add(Recipe r) {
		BY_OUTPUT.put(r.output(), r);
	}

	private Recipes() {
	}

	/** Recipe for an output id ("minecraft:stick"), or null. Planks: use {@link #planks}. */
	public static Recipe get(String outputId) {
		return BY_OUTPUT.get(outputId);
	}

	/** 1 log of that type -> 4 planks (bamboo block -> 2). */
	public static Recipe planks(String logId) {
		String out = Ingredient.planksFor(logId);
		if (out == null) {
			return null;
		}
		return new Recipe(out, out.endsWith("bamboo_planks") ? 2 : 4, 1, 1, List.of(Ingredient.item(logId)));
	}

	/** Items that can be requested with {@code craft}. */
	public static java.util.Set<String> craftable() {
		java.util.Set<String> s = new java.util.TreeSet<>();
		for (String k : BY_OUTPUT.keySet()) {
			s.add(k.substring("minecraft:".length()));
		}
		s.add("planks");
		return s;
	}

	/** Vanilla max durability of a craftable tool ("minecraft:stone_pickaxe", shears), 0 if not damageable. */
	public static int maxDurability(String outputId) {
		if (outputId.equals("minecraft:shears")) {
			return 238;
		}
		for (int i = 0; i < TIERS.size(); i++) {
			if (outputId.startsWith("minecraft:" + TIERS.get(i) + "_")) {
				return TIER_DURABILITY.get(i);
			}
		}
		return 0;
	}

	/** Durability per tier (wooden, stone, iron, diamond); the same for every tool of a tier. */
	static final List<Integer> TIER_DURABILITY = List.of(59, 131, 250, 1561);

	/** Minimum uses a freshly crafted tool must have before the durability rule retires it. */
	public static final int MIN_USABLE_USES = 10;

	/** True if a new {@code outputId} has at least {@link #MIN_USABLE_USES} uses above its retirement threshold. */
	public static boolean worthCrafting(String outputId, dev.farmbot.logic.ToolPolicy.Limits limits) {
		int max = maxDurability(outputId);
		return max <= 0 || max - dev.farmbot.logic.ToolPolicy.threshold(max, false, limits) >= MIN_USABLE_USES;
	}

	/** Tool tiers in order (index = tier rank for maxTier). */
	public static final List<String> TIERS = List.of("wooden", "stone", "iron", "diamond");
}
