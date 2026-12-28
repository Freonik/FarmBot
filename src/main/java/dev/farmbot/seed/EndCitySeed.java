package dev.farmbot.seed;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** End Cities of one seed: placement + biome ({@link EndCityFinder}), terrain and ship ({@link EndTerrain}). Thread safe, cached. */
public final class EndCitySeed {
	/** A real End City (start block at y = the city's base), with or without a ship. */
	/** shipX/Y/Z: middle of the ship's floor; box: the ship piece's bounds (all 0 without a ship). */
	public record City(int chunkX, int chunkZ, int x, int y, int z, boolean ship, int shipX, int shipY, int shipZ,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		public double distSq(double px, double pz) {
			double dx = x - px, dz = z - pz;
			return dx * dx + dz * dz;
		}
	}

	private final long seed;
	private final EndCityFinder finder;
	private EndTerrain terrain;
	/** chunk key -> city, or NONE when the terrain rules it out. */
	private final Map<Long, City> checked = new ConcurrentHashMap<>();
	private static final City NONE = new City(0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0);

	public EndCitySeed(long seed) {
		this.seed = seed;
		this.finder = new EndCityFinder(seed);
	}

	public long seed() {
		return seed;
	}

	private synchronized EndTerrain terrain() {
		if (terrain == null) {
			terrain = new EndTerrain(seed);
		}
		return terrain;
	}

	/** The real city of a candidate, or null. */
	public City check(EndCityFinder.Candidate c) throws java.io.IOException {
		long key = ((long) c.chunkX() << 32) ^ (c.chunkZ() & 0xffffffffL);
		City hit = checked.get(key);
		if (hit == null) {
			EndTerrain t = terrain();
			int y = t.lowestY(c.chunkX(), c.chunkZ());
			if (y < 60) {
				hit = NONE;
			} else {
				var box = t.shipBox(c.chunkX(), c.chunkZ(), y);
				hit = box == null ? new City(c.chunkX(), c.chunkZ(), c.blockX(), y, c.blockZ(), false, 0, 0, 0, 0, 0, 0, 0, 0, 0)
						: new City(c.chunkX(), c.chunkZ(), c.blockX(), y, c.blockZ(), true,
								(box.minX() + box.maxX()) / 2, box.minY(), (box.minZ() + box.maxZ()) / 2,
								box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
			}
			checked.put(key, hit);
		}
		return hit == NONE ? null : hit;
	}

	/** Up to {@code count} real cities nearest to (x, z) within {@code radius}, optionally ships only. */
	public List<City> nearest(double x, double z, int radius, int count, boolean shipsOnly) throws java.io.IOException {
		List<City> out = new ArrayList<>();
		for (EndCityFinder.Candidate c : finder.near(x, z, radius)) {
			City city = check(c);
			if (city != null && (!shipsOnly || city.ship())) {
				out.add(city);
				if (out.size() >= count) {
					break;
				}
			}
		}
		return out;
	}
}
