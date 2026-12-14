package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CavePlannerTest {
	/** Air samples from a small 3D boolean grid (true = underground air), offset to world coords. */
	private static List<int[]> fromGrid(boolean[][][] g, int ox, int oy, int oz) {
		List<int[]> out = new ArrayList<>();
		for (int x = 0; x < g.length; x++) {
			for (int y = 0; y < g[x].length; y++) {
				for (int z = 0; z < g[x][y].length; z++) {
					if (g[x][y][z]) {
						out.add(new int[] {ox + x, oy + y, oz + z});
					}
				}
			}
		}
		return out;
	}

	@Test
	void twoSeparateCavesAndANoisePocket() {
		boolean[][][] g = new boolean[24][16][16];
		for (int x = 0; x < 6; x++) {
			for (int z = 0; z < 3; z++) {
				g[x][1][z] = true; // cave A around x 0..5
			}
		}
		for (int x = 16; x < 24; x++) {
			g[x][4][4] = true; // cave B, a tunnel x 16..23
		}
		g[13][15][15] = true; // single air block far from both: too small
		List<CavePlanner.Region> r = CavePlanner.cluster(fromGrid(g, 0, -40, 0));
		assertEquals(2, r.size(), r.toString());
		int total = r.stream().mapToInt(CavePlanner.Region::samples).sum();
		assertEquals(18 + 8, total);
	}

	@Test
	void touchingCellsMerge() {
		List<int[]> s = List.of(new int[] {3, 0, 0}, new int[] {4, 0, 0}, new int[] {5, 0, 0}, new int[] {8, 4, 0});
		List<CavePlanner.Region> r = CavePlanner.cluster(s);
		assertEquals(1, r.size(), "cells (0,0,0),(1,0,0),(2,1,0) are 26-connected");
		assertEquals(3, r.get(0).cells());
	}

	@Test
	void negativeCoordinatesCellCorrectly() {
		List<int[]> s = List.of(new int[] {-1, -61, -1}, new int[] {-2, -62, -1}, new int[] {-3, -63, -2});
		var r = CavePlanner.cluster(s);
		assertEquals(1, r.size());
		assertEquals(1, r.get(0).cells(), "all in cell (-1,-16,-1)");
		assertEquals(-2, r.get(0).x());
	}

	@Test
	void chooseNearestUnvisitedPreferringBestY() {
		var a = new CavePlanner.Region(1, 10, -50, 0, 10, 2);
		var b = new CavePlanner.Region(2, 12, 0, 0, 10, 2); // about as near, far from the best Y
		var c = new CavePlanner.Region(3, 60, -53, 0, 10, 2);
		var regions = List.of(a, b, c);
		assertEquals(a, CavePlanner.choose(regions, Set.of(), 0, -20, 0, -53));
		assertEquals(c, CavePlanner.choose(regions, Set.of(1L), 0, -20, 0, -53));
		assertNull(CavePlanner.choose(regions, Set.of(1L, 2L, 3L), 0, 0, 0, -53));
		assertNull(CavePlanner.choose(List.of(), Set.of(), 0, 0, 0, 0));
	}

	@Test
	void band() {
		OreTable.Layer d = OreTable.layer("diamond");
		int[] b = CavePlanner.band(d, d.bestY());
		assertEquals(d.minY(), b[0]);
		assertEquals(d.bestY() + 16, b[1]);
	}
}
