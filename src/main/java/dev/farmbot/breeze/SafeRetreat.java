package dev.farmbot.breeze;

import java.util.List;

/**
 * Picks where to retreat in the breeze area: one of the breeze task's safe cells (never near a drop),
 * within {@code maxFromMe} of the bot, as far as possible from the nearest threat; ties go to the cell
 * closer to the bot. Minecraft-free (cells/threats/me are {x, y, z}).
 */
public final class SafeRetreat {
	private SafeRetreat() {
	}

	/**
	 * @param minGain the chosen cell must be at least this much farther (blocks) from the nearest threat
	 *                than the bot is now, else there is no point in moving (-1 = none)
	 * @return index into {@code cells}, or -1 to stay where it is
	 */
	public static int choose(List<int[]> cells, int[] me, List<int[]> threats, double maxFromMe, double minGain) {
		double here = nearestThreat(me, threats);
		int best = -1;
		double bestThreat = here + minGain;
		double bestMe = Double.MAX_VALUE;
		for (int i = 0; i < cells.size(); i++) {
			int[] c = cells.get(i);
			double dMe = dist(c, me);
			if (dMe > maxFromMe) {
				continue;
			}
			double dThreat = nearestThreat(c, threats);
			boolean better = best < 0 ? dThreat >= bestThreat : dThreat > bestThreat || dThreat == bestThreat && dMe < bestMe;
			if (better) {
				best = i;
				bestThreat = dThreat;
				bestMe = dMe;
			}
		}
		return best;
	}

	static double nearestThreat(int[] p, List<int[]> threats) {
		double m = Double.MAX_VALUE;
		for (int[] t : threats) {
			m = Math.min(m, dist(p, t));
		}
		return m;
	}

	static double dist(int[] a, int[] b) {
		double dx = a[0] - b[0];
		double dy = a[1] - b[1];
		double dz = a[2] - b[2];
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}
}
