package dev.farmbot.logic;

import java.util.Collection;
import java.util.Set;

/** Decides which inventory items stay with the bot when depositing. */
public final class DepositPolicy {
	private static final Set<String> ALWAYS_KEEP = Set.of("shield", "totem_of_undying", "torch", "water_bucket",
			"bucket", "shears", "flint_and_steel", "elytra", "compass", "clock", "map", "filled_map");

	private DepositPolicy() {
	}

	/**
	 * @param itemId     namespaced item id
	 * @param isFood     the item is edible
	 * @param extraKeeps user configured ids (namespaced or bare)
	 */
	public static boolean keep(String itemId, boolean isFood, Collection<String> extraKeeps) {
		String p = ItemRanks.path(itemId);
		if (extraKeeps != null) {
			for (String k : extraKeeps) {
				if (k.equalsIgnoreCase(itemId) || (!p.isEmpty() && k.equalsIgnoreCase(p))) {
					return true;
				}
			}
		}
		if (p.isEmpty()) {
			return false; // modded item: deposit unless configured
		}
		if (isFood) {
			return FoodChooser.category(itemId) != FoodChooser.Category.BAD
					&& FoodChooser.category(itemId) != FoodChooser.Category.NEVER;
		}
		if (ALWAYS_KEEP.contains(p)) {
			return true;
		}
		if (p.endsWith("_sapling") || p.equals("mangrove_propagule")) {
			return true;
		}
		if (ItemRanks.isPickaxe(p) || ItemRanks.isSword(p) || ItemRanks.isAxe(p) || p.endsWith("_shovel") || p.endsWith("_hoe")) {
			return true;
		}
		return ItemRanks.armorScore(p) > 0;
	}
}
