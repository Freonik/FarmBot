package dev.farmbot.logic;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Where each ore generates, derived from the Minecraft 26.4 worldgen data - NOT from memory.
 *
 * <p>GENERATED: tools/gen_oretable.py read data/minecraft/worldgen/placed_feature/ore_*.json (count, height_range)
 * and data/minecraft/worldgen/feature/ore_*.json (size, discard_chance_on_air_exposure) extracted from the 26.4
 * client jar by CI, with world bounds from dimension_type (overworld min_y -64, height 384; nether generation
 * height 128). The weight per Y is the sum over features of count * size * shape density; {@code peakY} is its
 * maximum, {@code bestY} the best Y for strip mining: limited to [world min + 6, 48] in the overworld (bedrock
 * occupies the bottom layers; higher layers are surface/mountains) and [0+6, 119] in the nether, preferring Ys at
 * least 5 above the lava level (overworld cave lava aquifer below Y -54 - NoiseBasedChunkGenerator bytecode;
 * nether lava sea up to Y 31 - noise_settings sea_level 32) when the distribution is flat. Biome-only features
 * (ore_gold_extra in badlands) are left out; emerald only generates in mountain biomes.
 *
 * <p>Source features:
 * <br>coal: ore_coal_upper: uniform 136..319, count 30, size 17, air-discard 0
 * <br>coal: ore_coal_lower: trapezoid 0..192, count 20, size 17, air-discard 0.5
 * <br>iron: ore_iron_upper: trapezoid 80..384, count 90, size 9, air-discard 0
 * <br>iron: ore_iron_middle: trapezoid -24..56, count 10, size 9, air-discard 0
 * <br>iron: ore_iron_small: uniform -64..72, count 10, size 4, air-discard 0
 * <br>copper: ore_copper: trapezoid -16..112, count 16, size 10, air-discard 0
 * <br>copper: ore_copper_large: trapezoid -16..112, count 16, size 20, air-discard 0
 * <br>gold: ore_gold: trapezoid -64..32, count 4, size 9, air-discard 0.5
 * <br>gold: ore_gold_lower: uniform -64..-48, count 0.5, size 9, air-discard 0.5
 * <br>redstone: ore_redstone: uniform -64..15, count 4, size 8, air-discard 0
 * <br>redstone: ore_redstone_lower: trapezoid -96..-32, count 8, size 8, air-discard 0
 * <br>lapis: ore_lapis: trapezoid -32..32, count 2, size 7, air-discard 0
 * <br>lapis: ore_lapis_buried: uniform -64..64, count 4, size 7, air-discard 1
 * <br>diamond: ore_diamond: trapezoid -144..16, count 7, size 4, air-discard 0.5
 * <br>diamond: ore_diamond_medium: uniform -64..-4, count 2, size 8, air-discard 0.5
 * <br>diamond: ore_diamond_large: trapezoid -144..16, count 0.111111, size 12, air-discard 0.7
 * <br>diamond: ore_diamond_buried: trapezoid -144..16, count 4, size 8, air-discard 1
 * <br>emerald: ore_emerald: trapezoid -16..480, count 100, size 3, air-discard 0
 * <br>quartz: ore_quartz_nether: uniform 10..117, count 16, size 14, air-discard 0
 * <br>quartz: ore_quartz_deltas: uniform 10..117, count 32, size 14, air-discard 0
 * <br>nether_gold: ore_gold_nether: uniform 10..117, count 10, size 10, air-discard 0
 * <br>nether_gold: ore_gold_deltas: uniform 10..117, count 20, size 10, air-discard 0
 * <br>ancient_debris: ore_ancient_debris_large: trapezoid 8..24, count 1, size 3, air-discard 1
 * <br>ancient_debris: ore_debris_small: uniform 8..119, count 1, size 2, air-discard 1
 */
public final class OreTable {
	/**
	 * @param dimension  "minecraft:overworld" or "minecraft:the_nether"
	 * @param minY       lowest Y the ore can generate at (within the world)
	 * @param maxY       highest Y the ore can generate at
	 * @param peakY      Y with the most ore
	 * @param bestY      Y FarmBot strip-mines at when no ore is known nearby
	 * @param airDiscard highest discard_chance_on_air_exposure of its features (1.0 = never next to caves)
	 * @param biomeTag   biome tag required (null = any biome of the dimension)
	 */
	public record Layer(String ore, String dimension, int minY, int maxY, int peakY, int bestY, double airDiscard, String biomeTag) {
	}

	private static final Map<String, Layer> LAYERS = new LinkedHashMap<>();

	static {
		put(new Layer("coal", "minecraft:overworld", 0, 319, 136, 48, 0.5, null));
		put(new Layer("iron", "minecraft:overworld", -64, 319, 232, 16, 0.0, null));
		put(new Layer("copper", "minecraft:overworld", -16, 112, 48, 48, 0.0, null));
		put(new Layer("gold", "minecraft:overworld", -64, 32, -16, -16, 0.5, null));
		put(new Layer("redstone", "minecraft:overworld", -64, 15, -64, -58, 0.0, null));
		put(new Layer("lapis", "minecraft:overworld", -64, 64, 0, 0, 1.0, null));
		put(new Layer("diamond", "minecraft:overworld", -64, 16, -64, -57, 1.0, null));
		put(new Layer("emerald", "minecraft:overworld", -16, 319, 232, 48, 0.0, "minecraft:is_mountain"));
		put(new Layer("quartz", "minecraft:the_nether", 10, 117, 10, 77, 0.0, null));
		put(new Layer("nether_gold", "minecraft:the_nether", 10, 117, 10, 77, 0.0, null));
		put(new Layer("ancient_debris", "minecraft:the_nether", 8, 119, 16, 16, 1.0, null));
	}

	private static void put(Layer l) {
		LAYERS.put(l.ore(), l);
	}

	private OreTable() {
	}

	/** Maps a block id like "minecraft:deepslate_diamond_ore" (or an alias display name) to its ore key. */
	public static String oreKey(String blockOrAlias) {
		String p = ItemRanks.path(blockOrAlias);
		if (p.isEmpty()) {
			return null;
		}
		if (p.startsWith("deepslate_")) {
			p = p.substring("deepslate_".length());
		}
		return switch (p) {
			case "coal_ore", "coal" -> "coal";
			case "iron_ore", "iron" -> "iron";
			case "copper_ore", "copper" -> "copper";
			case "gold_ore", "gold" -> "gold";
			case "redstone_ore", "redstone" -> "redstone";
			case "lapis_ore", "lapis" -> "lapis";
			case "diamond_ore", "diamond", "diamonds" -> "diamond";
			case "emerald_ore", "emerald", "emeralds" -> "emerald";
			case "nether_quartz_ore", "quartz" -> "quartz";
			case "nether_gold_ore" -> "nether_gold";
			case "ancient_debris", "debris", "netherite" -> "ancient_debris";
			default -> null;
		};
	}

	public static Layer layer(String oreKey) {
		return oreKey == null ? null : LAYERS.get(oreKey);
	}

	public static java.util.Collection<Layer> all() {
		return LAYERS.values();
	}

	/** Best Y clamped into the actual world [minBuild + 6, maxBuild - 6] (for custom world heights). */
	public static int clampedBestY(Layer l, int worldMinY, int worldMaxY) {
		int lo = worldMinY + 6;
		int hi = worldMaxY - 6;
		if (lo > hi) {
			return (worldMinY + worldMaxY) / 2;
		}
		return Math.max(lo, Math.min(hi, l.bestY()));
	}
}
