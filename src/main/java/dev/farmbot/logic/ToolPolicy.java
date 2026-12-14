package dev.farmbot.logic;

import java.util.List;

/**
 * Durability protection for every damageable item the bot uses. A tool is "retired" when its remaining
 * uses are at or below its threshold:
 * {@code max(absolute, ceil(percent% of max durability))}, where enchanted tools use the higher
 * {@code enchantedAbsolute} instead of {@code absolute}.
 */
public final class ToolPolicy {
	/** Warn once when a tool falls below this share of its durability. */
	public static final double LOW_FRACTION = 0.25;

	/** Settings for the threshold maths (from the config). */
	public record Limits(int absolute, int percent, int enchantedAbsolute) {
		public Limits {
			absolute = Math.max(0, absolute);
			percent = Math.max(0, Math.min(100, percent));
			enchantedAbsolute = Math.max(absolute, enchantedAbsolute);
		}
	}

	/** A damageable item for {@link #chooseWeapon}. */
	public record Tool(int slot, String itemId, int remaining, int maxDurability, boolean enchanted) {
	}

	private ToolPolicy() {
	}

	public static int threshold(int maxDurability, boolean enchanted, Limits l) {
		if (maxDurability <= 0) {
			return 0;
		}
		int pct = (int) Math.ceil(maxDurability * (l.percent() / 100.0));
		int abs = enchanted ? l.enchantedAbsolute() : l.absolute();
		// never more than max-1, so a brand new tool is always usable
		return Math.min(maxDurability - 1, Math.max(abs, pct));
	}

	public static boolean usable(int remaining, int maxDurability, boolean enchanted, Limits l) {
		return maxDurability <= 0 || remaining > threshold(maxDurability, enchanted, l);
	}

	public static boolean low(int remaining, int maxDurability) {
		return maxDurability > 0 && remaining < maxDurability * LOW_FRACTION;
	}

	/**
	 * Best usable weapon (by {@link ItemRanks#weaponScore}); a retired weapon is never chosen, even if it
	 * is the only one. Returns -1 for "bare hands".
	 */
	public static int chooseWeapon(List<Tool> tools, Limits l) {
		return chooseWeapon(tools, l, true);
	}

	/** @param allowSwords false where a sword's sweep attack could hit protected animals */
	public static int chooseWeapon(List<Tool> tools, Limits l, boolean allowSwords) {
		int best = -1;
		int bestScore = 0;
		if (tools == null) {
			return -1;
		}
		for (Tool t : tools) {
			if (t == null) {
				continue;
			}
			int score = ItemRanks.weaponScore(t.itemId());
			if (!allowSwords && ItemRanks.isSword(t.itemId())) {
				continue;
			}
			if (score <= 0 || !usable(t.remaining(), t.maxDurability(), t.enchanted(), l)) {
				continue;
			}
			if (score > bestScore) {
				best = t.slot();
				bestScore = score;
			}
		}
		return best;
	}

	/**
	 * Value for Baritone's single global itemSaverThreshold (Baritone skips a tool when its remaining
	 * uses are &lt;= the threshold). It is the largest remaining-uses value among RETIRED breaking tools
	 * (so Baritone skips every retired one) and at least the absolute limit - never derived from unrelated
	 * items (bows, armor, elytra) or from healthy tools, so a high threshold of one valuable enchanted tool
	 * cannot lock Baritone out of cheaper tools.
	 */
	public static int baritoneThreshold(List<Tool> tools, Limits l) {
		int t = l.absolute();
		if (tools != null) {
			for (Tool tool : tools) {
				if (tool != null && tool.maxDurability() > 0 && ItemRanks.isBreakingTool(tool.itemId())
						&& !usable(tool.remaining(), tool.maxDurability(), tool.enchanted(), l)) {
					t = Math.max(t, tool.remaining());
				}
			}
		}
		return t;
	}

	/** The strictest (largest) threshold among the given tools (informational). */
	public static int strictestThreshold(List<Tool> tools, Limits l) {
		int max = l.absolute();
		if (tools != null) {
			for (Tool t : tools) {
				if (t != null && t.maxDurability() > 0) {
					max = Math.max(max, threshold(t.maxDurability(), t.enchanted(), l));
				}
			}
		}
		return max;
	}
}
