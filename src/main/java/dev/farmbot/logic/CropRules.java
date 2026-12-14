package dev.farmbot.logic;

import java.util.Map;

/** Crops FarmBot harvests and the item that replants them. */
public final class CropRules {
	private static final Map<String, String> SEED = Map.of(
			"minecraft:wheat", "minecraft:wheat_seeds",
			"minecraft:carrots", "minecraft:carrot",
			"minecraft:potatoes", "minecraft:potato",
			"minecraft:beetroots", "minecraft:beetroot_seeds");

	/** Produce items counted as "farmed". */
	public static final java.util.Set<String> PRODUCE = java.util.Set.of("minecraft:wheat", "minecraft:carrot",
			"minecraft:potato", "minecraft:beetroot", "minecraft:wheat_seeds", "minecraft:beetroot_seeds");

	private CropRules() {
	}

	public static boolean isCrop(String blockId) {
		return SEED.containsKey(blockId);
	}

	/** Item used to replant the crop block, or null. */
	public static String seedFor(String blockId) {
		return SEED.get(blockId);
	}

	public static java.util.Collection<String> seeds() {
		return SEED.values();
	}
}
