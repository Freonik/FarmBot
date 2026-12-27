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
	void exactWithTerrain() throws Exception {
		net.minecraft.SharedConstants.tryDetectVersion();
		net.minecraft.server.Bootstrap.bootStrap();
		Set<Long> t = truth();
		EndCityFinder f = new EndCityFinder(SEED);
		EndTerrain terrain = new EndTerrain(SEED);
		int tp = 0, fp = 0, fn = 0;
		for (EndCityFinder.Candidate c : f.near(0, 0, 3700)) {
			if (Math.abs(c.blockX()) > 3700 || Math.abs(c.blockZ()) > 3700) {
				continue;
			}
			boolean real = t.contains(key(c.chunkX(), c.chunkZ()));
			boolean fits = terrain.cityFits(c.chunkX(), c.chunkZ());
			if (fits && real) {
				tp++;
			} else if (fits) {
				fp++;
				System.out.println("ENDCITY_FP " + c);
			} else if (real) {
				fn++;
				System.out.println("ENDCITY_FN " + c);
			}
		}
		System.out.println("ENDCITY_EXACT tp=" + tp + " fp=" + fp + " fn=" + fn);
		assertEquals(0, fp + fn, "terrain test disagrees with the server");
	}

	@Test
	void shipsMatchServer() throws Exception {
		net.minecraft.SharedConstants.tryDetectVersion();
		net.minecraft.server.Bootstrap.bootStrap();
		EndTerrain terrain = new EndTerrain(SEED);
		var rm = net.minecraft.server.packs.repository.ServerPacksSource.createVanillaPackSource().asResourceManager();
		System.out.println("ENDCITY_RES ship.nbt=" + rm.getResource(net.minecraft.resources.Identifier.withDefaultNamespace("structure/end_city/ship.nbt")).isPresent()
				+ " ns=" + rm.getNamespaces() + " any=" + rm.listResources("structure", id -> true).size()
				+ " wg=" + rm.listResources("worldgen", id -> true).size());
		System.out.println("ENDCITY_CL ship=" + EndCityFinderTest.class.getClassLoader().getResource("data/minecraft/structure/end_city/ship.nbt")
				+ " mark=" + EndCityFinderTest.class.getClassLoader().getResource("data/.mcassetsroot"));
		int ok = 0, bad = 0;
		try (var r = new BufferedReader(new InputStreamReader(
				EndCityFinderTest.class.getResourceAsStream("/endcity/seed-20261227-ships.txt"), StandardCharsets.UTF_8))) {
			String line;
			while ((line = r.readLine()) != null) {
				String[] w = line.trim().split("\\s+");
				if (w.length < 3) {
					continue;
				}
				int cx = Math.floorDiv(Integer.parseInt(w[0]), 16), cz = Math.floorDiv(Integer.parseInt(w[1]), 16);
				boolean real = w[2].equals("1");
				boolean predicted = terrain.hasShip(cx, cz, terrain.lowestY(cx, cz));
				if (real == predicted) {
					ok++;
				} else {
					bad++;
					System.out.println("ENDCITY_SHIP_MISMATCH chunk " + cx + "," + cz + " server=" + real + " predicted=" + predicted);
				}
			}
		}
		System.out.println("ENDCITY_SHIPS ok=" + ok + " bad=" + bad);
		int ships = 0, n = 0;
		for (long k : truth()) {
			int cx = (int) (k >> 32), cz = (int) k;
			n++;
			ships += terrain.hasShip(cx, cz, terrain.lowestY(cx, cz)) ? 1 : 0;
		}
		System.out.println("ENDCITY_SHIP_RATE " + ships + "/" + n);
		assertEquals(0, bad, "ship prediction disagrees with the server");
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
