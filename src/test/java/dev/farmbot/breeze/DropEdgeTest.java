package dev.farmbot.breeze;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DropEdgeTest {
	/** A tiny block world: a set of solid positions; everything else is air. */
	static final class Grid implements DropEdge.Grid {
		final Set<Long> solid = new HashSet<>();
		final Set<Long> hazard = new HashSet<>();

		static long key(int x, int y, int z) {
			return ((long) x & 0xFFFFF) << 40 | ((long) y & 0xFFFFF) << 20 | ((long) z & 0xFFFFF);
		}

		Grid fill(int x0, int x1, int y, int z0, int z1) {
			for (int x = x0; x <= x1; x++) {
				for (int z = z0; z <= z1; z++) {
					solid.add(key(x, y, z));
				}
			}
			return this;
		}

		Grid clear(int x, int y, int z) {
			solid.remove(key(x, y, z));
			return this;
		}

		@Override
		public boolean solid(int x, int y, int z) {
			return solid.contains(key(x, y, z));
		}

		@Override
		public boolean hazard(int x, int y, int z) {
			return hazard.contains(key(x, y, z));
		}
	}

	/** Flat floor at y=63 (feet at 64) from -10..10. */
	private static Grid floor() {
		return new Grid().fill(-10, 10, 63, -10, 10);
	}

	@Test
	void flatFloorIsSafe() {
		Grid g = floor();
		assertFalse(DropEdge.nearDrop(g, 0, 64, 0));
		assertTrue(DropEdge.safeCell(g, 0, 64, 0));
	}

	@Test
	void holeWithinTwoBlocksIsADrop() {
		Grid g = floor().clear(2, 63, 0); // a single hole, nothing below: bottomless
		assertTrue(DropEdge.nearDrop(g, 0, 64, 0), "hole 2 blocks away");
		assertTrue(DropEdge.nearDrop(g, 1, 64, 1), "diagonal within the 5x5 square");
		assertFalse(DropEdge.nearDrop(g, -1, 64, 0), "3 blocks away is fine");
	}

	@Test
	void shallowDropOfThreeIsOk() {
		// pit: floor at y=63 removed, solid at y=60 -> falling 3 blocks (feet 64 -> 61)
		Grid g = floor().clear(1, 63, 0);
		g.fill(1, 1, 60, 0, 0);
		assertEquals(3, DropEdge.dropBelow(g, 1, 64, 0, 10));
		assertFalse(DropEdge.nearDrop(g, 0, 64, 0));
		// one block deeper: 4 blocks -> a drop
		g.clear(1, 60, 0).fill(1, 1, 59, 0, 0);
		assertEquals(4, DropEdge.dropBelow(g, 1, 64, 0, 10));
		assertTrue(DropEdge.nearDrop(g, 0, 64, 0));
	}

	@Test
	void ledgeEdgeOfPlatform() {
		Grid g = new Grid().fill(-10, 0, 63, -10, 10); // platform ends at x=0, void beyond
		assertTrue(DropEdge.nearDrop(g, 0, 64, 0));
		assertTrue(DropEdge.nearDrop(g, -1, 64, 0), "the void column x=1 is 2 blocks away");
		assertFalse(DropEdge.nearDrop(g, -2, 64, 0), "3 blocks away");
	}

	@Test
	void tallWallShieldsTheDropButLowWallDoesNot() {
		Grid g = new Grid().fill(-10, 0, 63, -10, 10);
		// a 2-high wall at x=1 (feet 64, 65) over the void: knockback could still carry the bot over it
		for (int z = -10; z <= 10; z++) {
			g.solid.add(Grid.key(1, 64, z));
			g.solid.add(Grid.key(1, 65, z));
		}
		assertTrue(DropEdge.nearDrop(g, -1, 64, 0), "a 2-high wall over the void does not count as protection");
		// 3-high wall, and the column beyond (x=2) is out of range from x=-1
		for (int z = -10; z <= 10; z++) {
			g.solid.add(Grid.key(1, 66, z));
		}
		assertFalse(DropEdge.nearDrop(g, -1, 64, 0));
	}

	@Test
	void unloadedCountsAsDrop() {
		Grid g = new Grid(); // nothing known at all
		assertTrue(DropEdge.nearDrop(g, 0, 64, 0));
		assertFalse(DropEdge.standable(g, 0, 64, 0));
	}

	@Test
	void standableNeedsFloorAndHeadroomWithoutHazards() {
		Grid g = floor();
		assertTrue(DropEdge.standable(g, 0, 64, 0));
		g.solid.add(Grid.key(0, 65, 0));
		assertFalse(DropEdge.standable(g, 0, 64, 0), "no headroom");
		g.solid.remove(Grid.key(0, 65, 0));
		g.hazard.add(Grid.key(0, 63, 0));
		assertFalse(DropEdge.standable(g, 0, 64, 0), "magma/lava floor");
	}
}
