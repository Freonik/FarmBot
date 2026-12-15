package dev.farmbot.mobfarm;

import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;

import java.util.List;

/**
 * Weapon choice for the mob farm (Minecraft-free, unit tested): {@link ToolPolicy#chooseWeapon}'s rules (usable
 * by the durability policy, best {@link ItemRanks#weaponScore}, no sword where its sweep is unsafe), except that
 * a Looting weapon is preferred when its damage is similar: at least 7/8 (87.5 %) of the best usable weapon's.
 */
public final class MobWeapons {
	private MobWeapons() {
	}

	/** A damageable item in inventory slot 0-35. */
	public record Weapon(int slot, String itemId, int remaining, int maxDurability, boolean enchanted, boolean looting) {
	}

	/** True if {@code score} counts as similar damage to {@code best} (Looting is preferred then). */
	public static boolean similar(int score, int best) {
		return score * 8 >= best * 7;
	}

	/** Slot of the weapon to use, -1 = bare hands. */
	public static int choose(List<Weapon> weapons, ToolPolicy.Limits limits, boolean allowSwords) {
		if (weapons == null) {
			return -1;
		}
		Weapon best = null;
		int bestScore = 0;
		Weapon bestLooting = null;
		int bestLootingScore = 0;
		for (Weapon w : weapons) {
			if (w == null || !allowSwords && ItemRanks.isSword(w.itemId())) {
				continue;
			}
			int score = ItemRanks.weaponScore(w.itemId());
			if (score <= 0 || !ToolPolicy.usable(w.remaining(), w.maxDurability(), w.enchanted(), limits)) {
				continue;
			}
			if (score > bestScore) {
				best = w;
				bestScore = score;
			}
			if (w.looting() && score > bestLootingScore) {
				bestLooting = w;
				bestLootingScore = score;
			}
		}
		if (best == null) {
			return -1;
		}
		if (bestLooting != null && similar(bestLootingScore, bestScore)) {
			return bestLooting.slot();
		}
		return best.slot();
	}
}
