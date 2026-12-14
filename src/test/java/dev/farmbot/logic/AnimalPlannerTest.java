package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnimalPlannerTest {
	private static AnimalPlanner.Animal adult(int id) {
		return new AnimalPlanner.Animal(id, false, false, false, -1);
	}

	@Test
	void breedsPairsKeepsMinimum() {
		var p = AnimalPlanner.plan(List.of(adult(1), adult(2), adult(3)), 4, 100_000);
		assertTrue(p.cull().isEmpty());
		assertEquals(List.of(1, 2), p.breed());
	}

	@Test
	void cullsOnlySurplusAdultsNeverBabiesNamedTamed() {
		List<AnimalPlanner.Animal> list = new ArrayList<>();
		for (int i = 1; i <= 6; i++) {
			list.add(adult(i));
		}
		list.add(new AnimalPlanner.Animal(7, true, false, false, -1));
		list.add(new AnimalPlanner.Animal(8, false, true, false, -1));
		list.add(new AnimalPlanner.Animal(9, false, false, true, -1));
		var p = AnimalPlanner.plan(list, 4, 100_000);
		assertEquals(4, p.cull().size(), "8 adults - keep 4");
		assertFalse(p.cull().contains(7));
		assertFalse(p.cull().contains(8));
		assertFalse(p.cull().contains(9));
		for (int id : p.breed()) {
			assertFalse(p.cull().contains(id));
		}
	}

	@Test
	void respectsCooldownAndPrefersCullingRecentParents() {
		long now = 10_000;
		var list = List.of(new AnimalPlanner.Animal(1, false, false, false, now - 100), adult(2), adult(3), adult(4), adult(5));
		var p = AnimalPlanner.plan(list, 4, now);
		assertEquals(List.of(1), p.cull());
		assertEquals(List.of(2, 3, 4, 5), p.breed());
		var p2 = AnimalPlanner.plan(List.of(new AnimalPlanner.Animal(1, false, false, false, now - 100), adult(2)), 4, now);
		assertTrue(p2.breed().isEmpty(), "one partner on cooldown");
	}

	@Test
	void keepAtLeastTwo() {
		var p = AnimalPlanner.plan(List.of(adult(1), adult(2), adult(3)), 0, 100_000);
		assertEquals(1, p.cull().size());
	}

	@Test
	void onlyBabies() {
		var p = AnimalPlanner.plan(List.of(new AnimalPlanner.Animal(1, true, false, false, -1)), 4, 0);
		assertTrue(p.cull().isEmpty());
		assertTrue(p.breed().isEmpty());
	}
}
