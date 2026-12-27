package dev.farmbot.logic;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Decides when to eat and which food to eat. Pure logic, Minecraft-free. */
public final class FoodChooser {
	/** A food stack the bot carries. {@code slot} is opaque to this class and is returned as-is. */
	public record Candidate(int slot, String itemId, int nutrition, float saturation) {
	}

	/** Never eaten, not even when starving. */
	static final Set<String> NEVER = Set.of("pufferfish", "chorus_fruit");
	/** Harmful foods: only when starving and nothing else is available. */
	static final Set<String> BAD = Set.of("rotten_flesh", "spider_eye", "poisonous_potato", "chicken",
			"suspicious_stew");
	/** Valuable healing food: only in emergencies (low health) or when starving with nothing else. */
	static final Set<String> RESERVED = Set.of("golden_apple", "enchanted_golden_apple");

	/** At or below this food level the bot counts as starving (cannot sprint, about to take damage). */
	public static final int STARVING_FOOD = 6;

	private FoodChooser() {
	}

	/**
	 * @param food          current food level 0..20
	 * @param eatAtFood     configured threshold: eat when food <= this
	 * @param health        current health
	 * @param maxHealth     max health
	 */
	public static boolean shouldEat(int food, int eatAtFood, float health, float maxHealth) {
		if (food >= 20) {
			return false;
		}
		if (food <= eatAtFood) {
			return true;
		}
		// Hurt and not full enough to regenerate quickly (natural regen needs food >= 18).
		return health < maxHealth * 0.5f && food < 18;
	}

	/**
	 * Picks the best candidate or null.
	 *
	 * @param emergency true when health is critically low (unlocks golden apples)
	 */
	public static Candidate choose(List<Candidate> candidates, int food, boolean emergency) {
		if (candidates == null || candidates.isEmpty()) {
			return null;
		}
		boolean starving = food <= STARVING_FOOD;
		Candidate best = pick(candidates, food, Category.NORMAL);
		if (emergency) {
			Candidate gold = pick(candidates, food, Category.RESERVED);
			if (gold != null) {
				return gold;
			}
		}
		if (best != null) {
			return best;
		}
		if (starving) {
			Candidate gold = pick(candidates, food, Category.RESERVED);
			if (gold != null) {
				return gold;
			}
			return pick(candidates, food, Category.BAD);
		}
		return null;
	}

	enum Category { NORMAL, RESERVED, BAD, NEVER }

	/** Food the bot would eat (not bad, not never-eat). */
	public static boolean edible(String itemId) {
		Category c = category(itemId);
		return c == Category.NORMAL || c == Category.RESERVED;
	}

	static Category category(String itemId) {
		String p = ItemRanks.path(itemId);
		if (p.isEmpty()) {
			// Non-vanilla food: treat as normal food.
			p = itemId == null ? "" : itemId.toLowerCase(Locale.ROOT);
		}
		if (NEVER.contains(p)) {
			return Category.NEVER;
		}
		if (BAD.contains(p)) {
			return Category.BAD;
		}
		if (RESERVED.contains(p)) {
			return Category.RESERVED;
		}
		return Category.NORMAL;
	}

	private static Candidate pick(List<Candidate> candidates, int food, Category wanted) {
		int missing = Math.max(0, 20 - food);
		Candidate best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (Candidate c : candidates) {
			if (c == null || c.nutrition() <= 0 && c.saturation() <= 0) {
				continue;
			}
			if (category(c.itemId()) != wanted) {
				continue;
			}
			double overflow = Math.max(0, c.nutrition() - missing);
			double score = c.nutrition() + c.saturation() - overflow * 0.75;
			if (score > bestScore) {
				bestScore = score;
				best = c;
			}
		}
		return best;
	}
}
