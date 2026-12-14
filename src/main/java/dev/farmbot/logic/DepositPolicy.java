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
	 * Slots holding one kept stack per group: the largest stack of any id in each group (ties: lowest
	 * slot). Used to keep one stack of throwaway blocks and one stack of each replanting seed.
	 */
	public static java.util.Set<Integer> keepOneStackPerGroup(java.util.List<Stack> stacks,
			java.util.List<? extends Collection<String>> groups) {
		java.util.Set<Integer> out = new java.util.TreeSet<>();
		if (groups == null) {
			return out;
		}
		for (Collection<String> g : groups) {
			int slot = throwawayToKeep(stacks, g);
			if (slot >= 0) {
				out.add(slot);
			}
		}
		return out;
	}

	/**
	 * Food that is also farm produce: not kept automatically (beyond the one seed stack), otherwise a
	 * farm would never empty the inventory.
	 */
	static final Set<String> PRODUCE_FOOD = Set.of("carrot", "potato", "beetroot");

	/** An inventory stack, for {@link #throwawayToKeep}. */
	public record Stack(int slot, String itemId, int count) {
	}

	/**
	 * Picks the one stack of building/throwaway blocks to keep so Baritone can still pillar and bridge
	 * after a deposit: the largest stack whose item is in {@code throwawayIds} (ties: lowest slot).
	 *
	 * @return the slot to keep, or -1 if there is none
	 */
	public static int throwawayToKeep(java.util.List<Stack> stacks, Collection<String> throwawayIds) {
		int best = -1;
		int bestCount = 0;
		if (stacks == null || throwawayIds == null) {
			return -1;
		}
		for (Stack s : stacks) {
			if (s == null || s.count() <= 0 || !throwawayIds.contains(s.itemId())) {
				continue;
			}
			if (s.count() > bestCount || s.count() == bestCount && s.slot() < best) {
				best = s.slot();
				bestCount = s.count();
			}
		}
		return best;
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
		if (isFood && PRODUCE_FOOD.contains(p)) {
			return false;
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
