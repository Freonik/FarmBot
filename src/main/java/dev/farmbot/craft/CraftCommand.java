package dev.farmbot.craft;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parser for {@code craft <item> [count]} (pure logic). {@code item} is a craftable item id (with or
 * without "minecraft:"), an alias (sticks, table, torches, planks, ...) or a bare tool class
 * (pickaxe, axe, shovel, sword) meaning "the best tier I can afford, up to craft.maxTier".
 */
public final class CraftCommand {
	public static final int MAX_COUNT = 256;
	public static final String USAGE = "craft <item> [count]: a tool (pickaxe = best affordable, or stone_pickaxe...), "
			+ "axe, shovel, sword, shears, planks, sticks, table, torch, chest, furnace, bread, bucket";
	public static final Set<String> TOOL_CLASSES = Set.of("pickaxe", "axe", "shovel", "sword");

	private static final Map<String, String> ALIASES = Map.ofEntries(
			Map.entry("sticks", "stick"), Map.entry("table", "crafting_table"), Map.entry("workbench", "crafting_table"),
			Map.entry("craftingtable", "crafting_table"), Map.entry("torches", "torch"), Map.entry("plank", "planks"),
			Map.entry("chests", "chest"), Map.entry("furnaces", "furnace"), Map.entry("buckets", "bucket"),
			Map.entry("pick", "pickaxe"), Map.entry("pickaxes", "pickaxe"), Map.entry("axes", "axe"),
			Map.entry("shovels", "shovel"), Map.entry("swords", "sword"));

	/**
	 * @param item     "minecraft:stone_pickaxe", "minecraft:planks" (any wood) or a tool class ("pickaxe")
	 * @param bestTier true when {@code item} is a tool class
	 */
	public record Request(String item, int count, boolean bestTier) {
		public String describe() {
			return "craft " + (bestTier ? item : item.substring("minecraft:".length())) + " " + count;
		}
	}

	public record Result(Request request, String error) {
		public boolean ok() {
			return request != null;
		}
	}

	static final Set<String> WOODS = Set.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry",
			"pale_oak", "bamboo", "crimson", "warped");

	private CraftCommand() {
	}

	/** True if the line is a craft command (first word "craft"), whatever its arguments. */
	public static boolean matches(String line) {
		if (line == null) {
			return false;
		}
		String[] w = line.trim().split("\\s+");
		return w.length > 0 && w[0].equalsIgnoreCase("craft");
	}

	public static Result parse(String line) {
		String[] w = line == null ? new String[0] : line.trim().split("\\s+");
		if (w.length < 2 || w.length > 3 || !w[0].equalsIgnoreCase("craft")) {
			return new Result(null, "usage: " + USAGE);
		}
		String item = normalize(w[1]);
		int count = 1;
		if (w.length == 3) {
			try {
				count = Integer.parseInt(w[2]);
			} catch (NumberFormatException e) {
				return new Result(null, "count must be a number 1-" + MAX_COUNT);
			}
			if (count < 1 || count > MAX_COUNT) {
				return new Result(null, "count must be a number 1-" + MAX_COUNT);
			}
		}
		if (item == null) {
			return new Result(null, "cannot craft '" + (w[1].length() > 32 ? w[1].substring(0, 32) : w[1]) + "'. Usage: " + USAGE);
		}
		if (TOOL_CLASSES.contains(item)) {
			return new Result(new Request(item, count, true), null);
		}
		return new Result(new Request("minecraft:" + item, count, false), null);
	}

	/** Canonical path ("stone_pickaxe", "planks", "pickaxe") or null if it cannot be crafted. */
	static String normalize(String raw) {
		String s = raw.toLowerCase(Locale.ROOT);
		if (s.startsWith("minecraft:")) {
			s = s.substring("minecraft:".length());
		}
		if (s.isEmpty() || !s.matches("[a-z_]+")) {
			return null;
		}
		s = ALIASES.getOrDefault(s, s);
		if (s.startsWith("wood_")) {
			s = "wooden_" + s.substring(5);
		}
		if (TOOL_CLASSES.contains(s) || Recipes.craftable().contains(s)) {
			return s;
		}
		if (s.endsWith("_planks") && WOODS.contains(s.substring(0, s.length() - "_planks".length()))) {
			return s; // planks of one wood type, made from matching logs/stems
		}
		return null;
	}

	/** Tier index (0 wooden .. 3 diamond) for a {@code craft.maxTier} name, or -1. */
	public static int tierIndex(String name) {
		return name == null ? -1 : Recipes.TIERS.indexOf(name.toLowerCase(Locale.ROOT));
	}
}
