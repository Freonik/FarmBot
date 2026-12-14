package dev.farmbot.breeze;

import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;

import java.util.List;

/** Target and weapon choice for breeze fights. Minecraft-free. */
public final class BreezeTargeting {
	/** Score of a mace in {@link ItemRanks#weaponScore} units: used only when no sword/axe scores higher. */
	public static final int MACE_SCORE = 60;

	/** One entity near the bot, as seen by the client. */
	public record Candidate(int id, boolean breeze, boolean alive, boolean onGround, double distSq) {
	}

	private BreezeTargeting() {
	}

	/**
	 * Only living breezes within {@code maxDist}; landed ones first (they can be reached), then the nearest
	 * (ties: lower id, for a stable choice). Returns the entity id or -1.
	 */
	public static int select(List<Candidate> all, double maxDist) {
		Candidate best = null;
		double max2 = maxDist * maxDist;
		if (all == null) {
			return -1;
		}
		for (Candidate c : all) {
			if (c == null || !c.breeze() || !c.alive() || !(c.distSq() <= max2)) {
				continue;
			}
			if (best == null || better(c, best)) {
				best = c;
			}
		}
		return best == null ? -1 : best.id();
	}

	private static boolean better(Candidate a, Candidate b) {
		if (a.onGround() != b.onGround()) {
			return a.onGround();
		}
		if (a.distSq() != b.distSq()) {
			return a.distSq() < b.distSq();
		}
		return a.id() < b.id();
	}

	public static boolean isMace(String id) {
		return "minecraft:mace".equals(id) || "mace".equals(id);
	}

	/** Never: breezes deflect projectiles. */
	public static boolean isRanged(String id) {
		return id != null && (id.endsWith("bow") || id.endsWith("crossbow") || id.endsWith("trident"));
	}

	/**
	 * Best usable (non-retired) melee weapon slot: the best sword/axe by {@link ItemRanks#weaponScore}, or a
	 * usable mace if nothing scores higher than {@link #MACE_SCORE}. Bows/crossbows are never chosen.
	 * Returns -1 if there is none.
	 */
	public static int chooseWeapon(List<ToolPolicy.Tool> tools, ToolPolicy.Limits limits, boolean allowSwords) {
		int best = -1;
		int bestScore = 0;
		if (tools == null) {
			return -1;
		}
		for (ToolPolicy.Tool t : tools) {
			if (t == null || isRanged(t.itemId())) {
				continue;
			}
			if (!ToolPolicy.usable(t.remaining(), t.maxDurability(), t.enchanted(), limits)) {
				continue;
			}
			int score;
			if (isMace(t.itemId())) {
				score = MACE_SCORE;
			} else if (!allowSwords && ItemRanks.isSword(t.itemId())) {
				continue;
			} else {
				score = ItemRanks.weaponScore(t.itemId());
			}
			if (score > bestScore) {
				best = t.slot();
				bestScore = score;
			}
		}
		return best;
	}

	/** Ticks estimate for walking {@code distance} blocks (Baritone averages ~4 blocks/s over terrain). */
	public static long etaSeconds(double distance) {
		return Math.max(1, Math.round(distance / 4.0));
	}
}
