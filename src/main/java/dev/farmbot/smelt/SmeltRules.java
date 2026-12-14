package dev.farmbot.smelt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What can be smelted where (vanilla 26.4 cooking recipes). Pure logic, Minecraft-free.
 *
 * <p>Furnaces smelt everything below, blast furnaces only {@link Category#ORE}, smokers only
 * {@link Category#FOOD}; blast furnaces and smokers take 100 ticks per item, furnaces 200 (the recipes'
 * {@code cookingtime}). At runtime the server's synced recipe property sets ({@code furnace_input},
 * {@code blast_furnace_input}, {@code smoker_input}) are checked as well, so a datapack that removes a
 * recipe is respected.
 */
public final class SmeltRules {
	public enum Category { ORE, FOOD, OTHER }

	public enum Kind {
		FURNACE("furnace", 200), BLAST_FURNACE("blast_furnace", 100), SMOKER("smoker", 100);

		public final String id;
		/** Vanilla cooking time per item in ticks. */
		public final int ticksPerItem;

		Kind(String id, int ticksPerItem) {
			this.id = id;
			this.ticksPerItem = ticksPerItem;
		}
	}

	/** A smeltable input: its category, its output (for messages) and whether it is in the default set. */
	public record Entry(String input, Category category, String output, boolean byDefault) {
	}

	private static final Map<String, Entry> TABLE = new LinkedHashMap<>();

	private static void add(String in, Category c, String out, boolean def) {
		TABLE.put(in, new Entry(in, c, out, def));
	}

	static {
		// raw ores and ore blocks (furnace + blast furnace)
		add("raw_iron", Category.ORE, "iron_ingot", true);
		add("raw_gold", Category.ORE, "gold_ingot", true);
		add("raw_copper", Category.ORE, "copper_ingot", true);
		add("iron_ore", Category.ORE, "iron_ingot", true);
		add("deepslate_iron_ore", Category.ORE, "iron_ingot", true);
		add("gold_ore", Category.ORE, "gold_ingot", true);
		add("deepslate_gold_ore", Category.ORE, "gold_ingot", true);
		add("nether_gold_ore", Category.ORE, "gold_ingot", true);
		add("copper_ore", Category.ORE, "copper_ingot", true);
		add("deepslate_copper_ore", Category.ORE, "copper_ingot", true);
		add("ancient_debris", Category.ORE, "netherite_scrap", false);
		// raw food (furnace + smoker)
		add("beef", Category.FOOD, "cooked_beef", true);
		add("porkchop", Category.FOOD, "cooked_porkchop", true);
		add("chicken", Category.FOOD, "cooked_chicken", true);
		add("mutton", Category.FOOD, "cooked_mutton", true);
		add("rabbit", Category.FOOD, "cooked_rabbit", true);
		add("cod", Category.FOOD, "cooked_cod", true);
		add("salmon", Category.FOOD, "cooked_salmon", true);
		add("potato", Category.FOOD, "baked_potato", true);
		add("kelp", Category.FOOD, "dried_kelp", true);
		// furnace only, never by default
		add("sand", Category.OTHER, "glass", false);
		add("red_sand", Category.OTHER, "glass", false);
		add("cobblestone", Category.OTHER, "stone", false);
		add("stone", Category.OTHER, "smooth_stone", false);
		add("cobbled_deepslate", Category.OTHER, "deepslate", false);
		add("clay_ball", Category.OTHER, "brick", false);
		add("cactus", Category.OTHER, "green_dye", false);
		add("wet_sponge", Category.OTHER, "sponge", false);
	}

	/** Command words for groups of inputs. */
	private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();

	static {
		ALIASES.put("iron", List.of("raw_iron", "iron_ore", "deepslate_iron_ore"));
		ALIASES.put("gold", List.of("raw_gold", "gold_ore", "deepslate_gold_ore", "nether_gold_ore"));
		ALIASES.put("copper", List.of("raw_copper", "copper_ore", "deepslate_copper_ore"));
		ALIASES.put("debris", List.of("ancient_debris"));
		ALIASES.put("netherite", List.of("ancient_debris"));
		ALIASES.put("glass", List.of("sand", "red_sand"));
		ALIASES.put("meat", List.of("beef", "porkchop", "chicken", "mutton", "rabbit"));
		ALIASES.put("fish", List.of("cod", "salmon"));
		ALIASES.put("potatoes", List.of("potato"));
		ALIASES.put("bricks", List.of("clay_ball"));
		ALIASES.put("brick", List.of("clay_ball"));
		ALIASES.put("smooth_stone", List.of("stone"));
		ALIASES.put("deepslate", List.of("cobbled_deepslate"));
	}

	private SmeltRules() {
	}

	/** "minecraft:raw_iron" / "raw_iron" -> "raw_iron"; other namespaces -> "" (not smeltable here). */
	public static String path(String id) {
		if (id == null) {
			return "";
		}
		String s = id.trim().toLowerCase(Locale.ROOT);
		if (s.startsWith("minecraft:")) {
			return s.substring("minecraft:".length());
		}
		return s.indexOf(':') >= 0 ? "" : s;
	}

	public static Entry entry(String itemId) {
		return TABLE.get(path(itemId));
	}

	public static boolean isSmeltable(String itemId) {
		return entry(itemId) != null;
	}

	/** True if a furnace of this kind has a recipe for the item (static vanilla table). */
	public static boolean canSmelt(Kind kind, String itemId) {
		Entry e = entry(itemId);
		if (e == null || kind == null) {
			return false;
		}
		return switch (kind) {
			case FURNACE -> true;
			case BLAST_FURNACE -> e.category() == Category.ORE;
			case SMOKER -> e.category() == Category.FOOD;
		};
	}

	/** Kinds that can smelt the item, best first (blast furnace for ores, smoker for food, then furnace). */
	public static List<Kind> preferredKinds(String itemId) {
		Entry e = entry(itemId);
		if (e == null) {
			return List.of();
		}
		return switch (e.category()) {
			case ORE -> List.of(Kind.BLAST_FURNACE, Kind.FURNACE);
			case FOOD -> List.of(Kind.SMOKER, Kind.FURNACE);
			case OTHER -> List.of(Kind.FURNACE);
		};
	}

	/** Output id (namespaced) for messages, e.g. "minecraft:iron_ingot"; "" if unknown. */
	public static String output(String itemId) {
		Entry e = entry(itemId);
		return e == null ? "" : "minecraft:" + e.output();
	}

	/** Every known output id (namespaced). */
	public static Set<String> outputs() {
		Set<String> out = new LinkedHashSet<>();
		for (Entry e : TABLE.values()) {
			out.add("minecraft:" + e.output());
		}
		return out;
	}

	/** The built-in default set (raw ores, iron/gold/copper ore blocks and raw food), namespaced. */
	public static List<String> defaultItems() {
		List<String> out = new ArrayList<>();
		for (Entry e : TABLE.values()) {
			if (e.byDefault()) {
				out.add("minecraft:" + e.input());
			}
		}
		return out;
	}

	/**
	 * Resolves a command argument to namespaced input ids: "all" (or empty) = {@code defaultSet}
	 * (filtered to known smeltables), "ores"/"food" = the default items of that category, an alias
	 * ("iron", "glass", "meat", ...), an output name ("iron_ingot", "cooked_beef", "glass"), or an input id.
	 *
	 * @return the ids, or an empty list if the word is unknown
	 */
	public static List<String> resolve(String arg, Collection<String> defaultSet) {
		String a = arg == null ? "" : arg.trim().toLowerCase(Locale.ROOT);
		Set<String> out = new LinkedHashSet<>();
		if (a.isEmpty() || a.equals("all")) {
			if (defaultSet != null) {
				for (String id : defaultSet) {
					if (isSmeltable(id)) {
						out.add("minecraft:" + path(id));
					}
				}
			}
			return new ArrayList<>(out);
		}
		if (a.equals("ores") || a.equals("ore") || a.equals("food")) {
			Category c = a.equals("food") ? Category.FOOD : Category.ORE;
			for (Entry e : TABLE.values()) {
				if (e.category() == c && e.byDefault()) {
					out.add("minecraft:" + e.input());
				}
			}
			return new ArrayList<>(out);
		}
		String p = path(a);
		if (p.isEmpty()) {
			return List.of();
		}
		List<String> alias = ALIASES.get(p);
		if (alias != null) {
			alias.forEach(x -> out.add("minecraft:" + x));
			return new ArrayList<>(out);
		}
		if (TABLE.containsKey(p)) {
			return List.of("minecraft:" + p);
		}
		for (Entry e : TABLE.values()) { // by output: "iron_ingot", "cooked_beef", "dried_kelp"
			if (e.output().equals(p)) {
				out.add("minecraft:" + e.input());
			}
		}
		return new ArrayList<>(out);
	}
}
