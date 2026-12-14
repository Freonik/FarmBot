package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HomeZoneTest {
	@Test
	void box() {
		assertTrue(HomeZone.contains(0, 64, 0, 10, 10, 74, -10));
		assertFalse(HomeZone.contains(0, 64, 0, 10, 11, 64, 0));
		assertFalse(HomeZone.contains(0, 64, 0, 10, 0, 75, 0));
		assertTrue(HomeZone.contains(0, 64, 0, 1, 0, 67, 0), "at least 3 blocks vertically");
		assertFalse(HomeZone.contains(0, 64, 0, 1, 0, 68, 0));
		assertTrue(HomeZone.contains(-5, 0, 7, 0, -5, 0, 7));
	}

	@Test
	void noOverflowAtWorldEdge() {
		assertFalse(HomeZone.contains(Integer.MAX_VALUE, 0, 0, 10, Integer.MIN_VALUE, 0, 0));
	}
}
