package dev.farmbot.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Ground truth: /locate structure minecraft:end_city answers of a vanilla 26.4 server (test seed, SeedCheck workflow). */
class EndCityFinderTest {
	private static final long SEED = 20261227L;

	private static Set<Long> truth() throws Exception {
		Set<Long> out = new HashSet<>();
		try (var r = new BufferedReader(new InputStreamReader(
				EndCityFinderTest.class.getResourceAsStream("/endcity/seed-20261227.txt"), StandardCharsets.UTF_8))) {
			String line;
			while ((line = r.readLine()) != null) {
				String[] w = line.trim().split("\\s+");
				if (w.length == 2) {
					out.add(key(Math.floorDiv(Integer.parseInt(w[0]), 16), Math.floorDiv(Integer.parseInt(w[1]), 16)));
				}
			}
		}
		return out;
	}

	private static long key(int cx, int cz) {
		return ((long) cx << 32) ^ (cz & 0xffffffffL);
	}

	@Test
	void everyRealCityIsACandidate() throws Exception {
		Set<Long> t = truth();
		assertTrue(t.size() > 30, "ground truth too small: " + t.size());
		EndCityFinder f = new EndCityFinder(SEED);
		for (long k : t) {
			int cx = (int) (k >> 32), cz = (int) k;
			EndCityFinder.Candidate c = f.inRegion(Math.floorDiv(cx, EndCityFinder.SPACING), Math.floorDiv(cz, EndCityFinder.SPACING));
			assertNotNull(c, "real city at chunk " + cx + "," + cz + " was ruled out");
			assertEquals(cx, c.chunkX());
			assertEquals(cz, c.chunkZ());
		}
	}

	@Test
	void precisionReport() throws Exception {
		Set<Long> t = truth();
		EndCityFinder f = new EndCityFinder(SEED);
		List<EndCityFinder.Candidate> all = f.near(0, 0, 3700);
		int likely = 0, likelyReal = 0, maybe = 0, maybeReal = 0;
		for (EndCityFinder.Candidate c : all) {
			if (Math.abs(c.blockX()) > 3700 || Math.abs(c.blockZ()) > 3700) {
				continue;
			}
			boolean real = t.contains(key(c.chunkX(), c.chunkZ()));
			if (c.likely()) {
				likely++;
				likelyReal += real ? 1 : 0;
			} else {
				maybe++;
				maybeReal += real ? 1 : 0;
			}
		}
		System.out.println("ENDCITY_PRECISION likely " + likelyReal + "/" + likely + " maybe " + maybeReal + "/" + maybe);
		assertTrue(likely > 0);
	}
}
