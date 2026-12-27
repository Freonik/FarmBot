package dev.farmbot.seed;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * End City positions from the world seed (Minecraft 26.4): the end_cities structure set's random spread
 * placement (spacing 20, separation 11, salt 10387313, triangular), then the city's biome test
 * (end_highlands or end_midlands at the start chunk, from the end islands noise exactly as
 * TheEndBiomeSource does). The last vanilla test - the lowest terrain of a 5x5 box must be at Y 60 or
 * higher - needs the full End terrain noise; it is only estimated from the island height
 * ({@link Candidate#likely}), so a candidate can still turn out to be empty until it is seen.
 */
public final class EndCityFinder {
	public static final int SPACING = 20;
	public static final int SEPARATION = 11;
	public static final int SALT = 10387313;

	private final long seed;
	private final SimplexNoise islands;

	public EndCityFinder(long seed) {
		this.seed = seed;
		LegacyRandomSource r = new LegacyRandomSource(seed);
		r.consumeCount(17292);
		this.islands = new SimplexNoise(r, true);
	}

	/**
	 * @param chunkX  start chunk
	 * @param blockX  city start block (chunk x * 16 + 7), as /locate reports it
	 * @param erosion end islands noise at the chunk (higher = higher island)
	 * @param likely  highlands: the terrain is very likely high enough
	 */
	public record Candidate(int chunkX, int chunkZ, int blockX, int blockZ, float erosion, boolean likely) {
		public double distSq(double x, double z) {
			double dx = blockX - x, dz = blockZ - z;
			return dx * dx + dz * dz;
		}
	}

	/** The one possible start chunk of the region (regionX = floorDiv(chunkX, 20)). */
	public static int[] potentialChunk(long seed, int regionX, int regionZ) {
		Random r = new Random(regionX * 341873128712L + regionZ * 132897987541L + seed + SALT);
		int k = SPACING - SEPARATION;
		int dx = (r.nextInt(k) + r.nextInt(k)) / 2;
		int dz = (r.nextInt(k) + r.nextInt(k)) / 2;
		return new int[] {regionX * SPACING + dx, regionZ * SPACING + dz};
	}

	/** End islands density ("erosion") at a block column, as the noise router computes it. */
	public float erosion(int blockX, int blockZ) {
		return (heightValue(islands, blockX / 8, blockZ / 8) - 8.0f) / 128.0f;
	}

	/** A city can start in this chunk's biome (end_highlands / end_midlands). */
	public boolean biomeAllows(int chunkX, int chunkZ) {
		if ((long) chunkX * chunkX + (long) chunkZ * chunkZ <= 4096L) {
			return false; // the main island: biome the_end
		}
		return erosion((chunkX * 2 + 1) * 8, (chunkZ * 2 + 1) * 8) >= -0.0625f;
	}

	/** The city candidate of a region, or null if its biome rules a city out. */
	public Candidate inRegion(int regionX, int regionZ) {
		int[] c = potentialChunk(seed, regionX, regionZ);
		if (!biomeAllows(c[0], c[1])) {
			return null;
		}
		float e = erosion((c[0] * 2 + 1) * 8, (c[1] * 2 + 1) * 8);
		return new Candidate(c[0], c[1], c[0] * 16 + 7, c[1] * 16 + 7, e, e > 0.25f);
	}

	/** Candidates within {@code radius} blocks of (x, z), nearest first. */
	public List<Candidate> near(double x, double z, int radius) {
		int r0x = Math.floorDiv((int) Math.floor(x) - radius, 16 * SPACING) - 1;
		int r1x = Math.floorDiv((int) Math.floor(x) + radius, 16 * SPACING) + 1;
		int r0z = Math.floorDiv((int) Math.floor(z) - radius, 16 * SPACING) - 1;
		int r1z = Math.floorDiv((int) Math.floor(z) + radius, 16 * SPACING) + 1;
		List<Candidate> out = new ArrayList<>();
		for (int rx = r0x; rx <= r1x; rx++) {
			for (int rz = r0z; rz <= r1z; rz++) {
				Candidate c = inRegion(rx, rz);
				if (c != null && c.distSq(x, z) <= (double) radius * radius) {
					out.add(c);
				}
			}
		}
		out.sort(Comparator.comparingDouble(c -> c.distSq(x, z)));
		return out;
	}

	/** Copy of the vanilla 26.4 EndIslandFunction.getHeightValue (float math kept identical). */
	static float heightValue(SimplexNoise noise, int x, int z) {
		int cx = x / 2;
		int cz = z / 2;
		int ox = x % 2;
		int oz = z % 2;
		float best = -100.0f;
		for (int dx = -12; dx <= 12; dx++) {
			for (int dz = -12; dz <= 12; dz++) {
				long ix = cx + dx;
				long iz = cz + dz;
				if (ix * ix + iz * iz > 4096L && noise.get((double) ix, (double) iz) < -0.9f) {
					float size = (Math.abs((float) ix) * 3439.0f + Math.abs((float) iz) * 147.0f) % 13.0f + 9.0f;
					float fx = (float) (ox - dx * 2);
					float fz = (float) (oz - dz * 2);
					float h = 100.0f - (float) Math.sqrt(fx * fx + fz * fz) * size;
					h = Math.clamp(h, -100.0f, 80.0f);
					best = Math.max(best, h);
				}
			}
		}
		return best;
	}
}
