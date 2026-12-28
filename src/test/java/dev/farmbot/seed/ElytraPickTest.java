package dev.farmbot.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ElytraPickTest {
	private static EndCitySeed.City city(int x, int z) {
		return new EndCitySeed.City(x >> 4, z >> 4, x, 70, z, true, x, 120, z, x - 6, 110, z - 6, x + 6, 130, z + 6);
	}

	@Test
	void prefersOutwardAndSkipsVisited() {
		EndCitySeed.City inner = city(1500, 0); // 500 back toward the centre
		EndCitySeed.City outer = city(2700, 0); // 700 further out
		EndCitySeed.City side = city(2000, 600); // same radius-ish, 600 away
		var all = List.of(inner, outer, side);
		assertEquals(outer, ElytraTask.pick(all, 2000, 0, 0, Set.of()));
		assertEquals(side, ElytraTask.pick(all, 2000, 0, 0, Set.of(ElytraTask.key(outer))));
		assertNull(ElytraTask.pick(List.of(inner), 2000, 0, 0, Set.of()));
		assertNull(ElytraTask.pick(all, 2000, 0, 5000, Set.of()));
	}
}
