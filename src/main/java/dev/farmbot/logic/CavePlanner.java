package dev.farmbot.logic;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Groups sampled underground-air positions into cave regions (coarse cells, connected through the 26
 * neighbouring cells) and picks the next region to visit. Pure logic, unit tested on small grids.
 */
public final class CavePlanner {
	/** Cell edge length in blocks. */
	public static final int CELL = 4;
	/** Regions with fewer air samples are ignored (tiny pockets). */
	public static final int MIN_SAMPLES = 3;

	/** A cave region. {@code key} identifies it (its smallest cell) for the visited set. */
	public record Region(long key, int x, int y, int z, int samples, int cells) {
	}

	private CavePlanner() {
	}

	static long cellKey(int cx, int cy, int cz) {
		return ((long) (cx & 0x1FFFFF) << 42) | ((long) (cy & 0xFFFFF) << 21) | (cz & 0x1FFFFF);
	}

	/**
	 * @param airSamples underground air positions {x, y, z}
	 */
	public static List<Region> cluster(List<int[]> airSamples) {
		Map<Long, int[]> cells = new HashMap<>(); // key -> {cx, cy, cz, count, sumX, sumY, sumZ}
		for (int[] p : airSamples) {
			int cx = Math.floorDiv(p[0], CELL);
			int cy = Math.floorDiv(p[1], CELL);
			int cz = Math.floorDiv(p[2], CELL);
			int[] c = cells.computeIfAbsent(cellKey(cx, cy, cz), k -> new int[] {cx, cy, cz, 0, 0, 0, 0});
			c[3]++;
			c[4] += p[0];
			c[5] += p[1];
			c[6] += p[2];
		}
		List<Region> out = new ArrayList<>();
		Set<Long> seen = new HashSet<>();
		for (Map.Entry<Long, int[]> start : cells.entrySet()) {
			if (!seen.add(start.getKey())) {
				continue;
			}
			ArrayDeque<int[]> queue = new ArrayDeque<>();
			queue.add(start.getValue());
			long samples = 0;
			long sx = 0;
			long sy = 0;
			long sz = 0;
			int n = 0;
			long minKey = start.getKey();
			while (!queue.isEmpty()) {
				int[] c = queue.poll();
				n++;
				samples += c[3];
				sx += c[4];
				sy += c[5];
				sz += c[6];
				minKey = Math.min(minKey, cellKey(c[0], c[1], c[2]));
				for (int dx = -1; dx <= 1; dx++) {
					for (int dy = -1; dy <= 1; dy++) {
						for (int dz = -1; dz <= 1; dz++) {
							long k = cellKey(c[0] + dx, c[1] + dy, c[2] + dz);
							int[] nb = cells.get(k);
							if (nb != null && seen.add(k)) {
								queue.add(nb);
							}
						}
					}
				}
			}
			if (samples >= MIN_SAMPLES) {
				out.add(new Region(minKey, (int) Math.round((double) sx / samples), (int) Math.round((double) sy / samples),
						(int) Math.round((double) sz / samples), (int) samples, n));
			}
		}
		out.sort(Comparator.comparingLong(Region::key));
		return out;
	}

	/**
	 * Nearest region not visited yet; distance counts vertical offset from the ore's best Y double,
	 * so regions around the best layer are preferred. Null if none is left.
	 */
	public static Region choose(List<Region> regions, Set<Long> visited, int px, int py, int pz, int bestY) {
		Region best = null;
		double bestScore = Double.MAX_VALUE;
		for (Region r : regions) {
			if (visited.contains(r.key())) {
				continue;
			}
			double dx = r.x() - px;
			double dy = r.y() - py;
			double dz = r.z() - pz;
			double score = Math.sqrt(dx * dx + dy * dy + dz * dz) + 2.0 * Math.abs(r.y() - bestY);
			if (score < bestScore) {
				bestScore = score;
				best = r;
			}
		}
		return best;
	}

	/** Y band to search: best Y +- 16, inside the ore's range. */
	public static int[] band(OreTable.Layer l, int y) {
		int lo = Math.max(l.minY(), y - 16);
		int hi = Math.min(l.maxY(), y + 16);
		return new int[] {Math.min(lo, hi), Math.max(lo, hi)};
	}
}
