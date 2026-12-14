package dev.farmbot.logic;

import java.util.List;

/**
 * What to mine and what to count.
 *
 * @param displayName      human readable name ("diamonds")
 * @param blockIds         namespaced block ids to give to Baritone (e.g. "minecraft:diamond_ore")
 * @param dropItemIds      namespaced item ids whose pickup counts as progress; empty = "use the block's own item"
 * @param requiredPickTier minimum pickaxe tier (see {@link ItemRanks#pickaxeTier}); 0 = no requirement known
 */
public record MiningTarget(String displayName, List<String> blockIds, List<String> dropItemIds, int requiredPickTier) {
	public MiningTarget {
		blockIds = List.copyOf(blockIds);
		dropItemIds = List.copyOf(dropItemIds);
	}
}
