package dev.farmbot.logic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves user input like "diamonds", "iron", "deepslate_diamond_ore" or "minecraft:coal_ore"
 * into a {@link MiningTarget}. Pure Java; the Minecraft layer validates ids against the registry.
 */
public final class BlockAliases {
	private record Ore(String drop, int tier) {
	}

	/** Known single blocks: block path -> (drop item path, required pickaxe tier). */
	private static final Map<String, Ore> KNOWN = new LinkedHashMap<>();
	/** Aliases: alias -> block paths. */
	private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();

	/** Overworld logs that "wood" mines (missing ones are skipped by the MC layer). */
	public static final List<String> LOGS = List.of(
			"oak_log", "spruce_log", "birch_log", "jungle_log", "acacia_log", "dark_oak_log",
			"mangrove_log", "cherry_log", "pale_oak_log");

	static {
		ore("coal_ore", "coal", ItemRanks.TIER_WOOD);
		ore("deepslate_coal_ore", "coal", ItemRanks.TIER_WOOD);
		ore("iron_ore", "raw_iron", ItemRanks.TIER_STONE);
		ore("deepslate_iron_ore", "raw_iron", ItemRanks.TIER_STONE);
		ore("copper_ore", "raw_copper", ItemRanks.TIER_STONE);
		ore("deepslate_copper_ore", "raw_copper", ItemRanks.TIER_STONE);
		ore("lapis_ore", "lapis_lazuli", ItemRanks.TIER_STONE);
		ore("deepslate_lapis_ore", "lapis_lazuli", ItemRanks.TIER_STONE);
		ore("gold_ore", "raw_gold", ItemRanks.TIER_IRON);
		ore("deepslate_gold_ore", "raw_gold", ItemRanks.TIER_IRON);
		ore("redstone_ore", "redstone", ItemRanks.TIER_IRON);
		ore("deepslate_redstone_ore", "redstone", ItemRanks.TIER_IRON);
		ore("diamond_ore", "diamond", ItemRanks.TIER_IRON);
		ore("deepslate_diamond_ore", "diamond", ItemRanks.TIER_IRON);
		ore("emerald_ore", "emerald", ItemRanks.TIER_IRON);
		ore("deepslate_emerald_ore", "emerald", ItemRanks.TIER_IRON);
		ore("nether_quartz_ore", "quartz", ItemRanks.TIER_WOOD);
		ore("nether_gold_ore", "gold_nugget", ItemRanks.TIER_WOOD);
		ore("ancient_debris", "ancient_debris", ItemRanks.TIER_DIAMOND);
		ore("obsidian", "obsidian", ItemRanks.TIER_DIAMOND);
		ore("crying_obsidian", "crying_obsidian", ItemRanks.TIER_DIAMOND);
		ore("stone", "cobblestone", ItemRanks.TIER_WOOD);
		ore("cobblestone", "cobblestone", ItemRanks.TIER_WOOD);
		ore("deepslate", "cobbled_deepslate", ItemRanks.TIER_WOOD);
		ore("netherrack", "netherrack", ItemRanks.TIER_WOOD);
		ore("glowstone", "glowstone_dust", 0);
		ore("clay", "clay_ball", 0);
		ore("grass_block", "dirt", 0);
		ore("amethyst_cluster", "amethyst_shard", ItemRanks.TIER_WOOD);

		alias(List.of("diamond", "diamonds"), "diamond_ore", "deepslate_diamond_ore");
		alias(List.of("iron"), "iron_ore", "deepslate_iron_ore");
		alias(List.of("gold"), "gold_ore", "deepslate_gold_ore");
		alias(List.of("coal"), "coal_ore", "deepslate_coal_ore");
		alias(List.of("copper"), "copper_ore", "deepslate_copper_ore");
		alias(List.of("lapis"), "lapis_ore", "deepslate_lapis_ore");
		alias(List.of("redstone"), "redstone_ore", "deepslate_redstone_ore");
		alias(List.of("emerald", "emeralds"), "emerald_ore", "deepslate_emerald_ore");
		alias(List.of("quartz"), "nether_quartz_ore");
		alias(List.of("debris", "netherite", "ancient_debris"), "ancient_debris");
		ALIASES.put("logs", LOGS);
		ALIASES.put("log", LOGS);
		ALIASES.put("wood", LOGS);
	}

	private static void ore(String block, String drop, int tier) {
		KNOWN.put(block, new Ore(drop, tier));
	}

	private static void alias(List<String> names, String... blocks) {
		for (String n : names) {
			ALIASES.put(n, List.of(blocks));
		}
	}

	private BlockAliases() {
	}

	/** Strips a "minecraft:" namespace and lowercases. Returns null if the id has a foreign namespace. */
	static String vanillaPath(String input) {
		String s = input.trim().toLowerCase(Locale.ROOT);
		int colon = s.indexOf(':');
		if (colon >= 0) {
			String ns = s.substring(0, colon);
			if (!ns.equals("minecraft")) {
				return null;
			}
			s = s.substring(colon + 1);
		}
		return s.isEmpty() ? null : s;
	}

	/**
	 * Resolves a user string. Unknown ids are passed through (namespaced) with empty drops and tier 0,
	 * so modded/other blocks still work; the MC layer then checks they exist in the registry.
	 */
	public static MiningTarget resolve(String input) {
		String raw = input.trim().toLowerCase(Locale.ROOT);
		String path = vanillaPath(raw);
		if (path == null) {
			// Foreign namespace: pass through untouched.
			return new MiningTarget(raw, List.of(raw), List.of(), 0);
		}
		List<String> blocks = ALIASES.get(path);
		if (blocks == null) {
			blocks = List.of(path);
		}
		List<String> ids = new ArrayList<>();
		List<String> drops = new ArrayList<>();
		int tier = 0;
		boolean allKnown = true;
		for (String b : blocks) {
			ids.add("minecraft:" + b);
			Ore ore = KNOWN.get(b);
			if (ore == null) {
				allKnown = false;
			} else {
				String d = "minecraft:" + ore.drop();
				if (!drops.contains(d)) {
					drops.add(d);
				}
				tier = Math.max(tier, ore.tier());
			}
		}
		if (!allKnown) {
			// Mixed / unknown: let the MC layer use each block's own item as the counted drop.
			drops.clear();
		}
		return new MiningTarget(path, ids, drops, tier);
	}

	/** True if the alias names the log group (so "mine logs" behaves like "wood"). */
	public static boolean isLogAlias(String input) {
		String p = vanillaPath(input);
		return p != null && ALIASES.get(p) == LOGS;
	}
}
