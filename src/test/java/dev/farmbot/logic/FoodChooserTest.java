package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FoodChooserTest {
	private static FoodChooser.Candidate c(int slot, String id, int nutrition, float sat) {
		return new FoodChooser.Candidate(slot, "minecraft:" + id, nutrition, sat);
	}

	@Test
	void shouldEat() {
		assertTrue(FoodChooser.shouldEat(14, 14, 20, 20));
		assertFalse(FoodChooser.shouldEat(15, 14, 20, 20));
		assertFalse(FoodChooser.shouldEat(20, 19, 2, 20));
		assertTrue(FoodChooser.shouldEat(17, 14, 8, 20), "hurt and below 18 food");
		assertFalse(FoodChooser.shouldEat(18, 14, 8, 20));
	}

	@Test
	void prefersGoodFoodOverBad() {
		var list = List.of(c(0, "rotten_flesh", 4, 0.8f), c(1, "bread", 5, 6f), c(2, "spider_eye", 2, 3.2f));
		assertEquals(1, FoodChooser.choose(list, 10, false).slot());
	}

	@Test
	void prefersHigherNutritionAndSaturation() {
		var list = List.of(c(0, "bread", 5, 6f), c(1, "cooked_beef", 8, 12.8f), c(2, "apple", 4, 2.4f));
		assertEquals(1, FoodChooser.choose(list, 8, false).slot());
	}

	@Test
	void badFoodOnlyWhenStarving() {
		var list = List.of(c(0, "rotten_flesh", 4, 0.8f));
		assertNull(FoodChooser.choose(list, 12, false));
		assertEquals(0, FoodChooser.choose(list, FoodChooser.STARVING_FOOD, false).slot());
	}

	@Test
	void pufferfishAndChorusNever() {
		var list = List.of(c(0, "pufferfish", 1, 0.2f), c(1, "chorus_fruit", 4, 2.4f));
		assertNull(FoodChooser.choose(list, 0, true));
	}

	@Test
	void goldenAppleReserved() {
		var list = List.of(c(0, "golden_apple", 4, 9.6f), c(1, "bread", 5, 6f));
		assertEquals(1, FoodChooser.choose(list, 10, false).slot());
		assertEquals(0, FoodChooser.choose(list, 10, true).slot(), "emergency unlocks golden apples");
		var onlyGold = List.of(c(0, "golden_apple", 4, 9.6f));
		assertNull(FoodChooser.choose(onlyGold, 12, false));
		assertEquals(0, FoodChooser.choose(onlyGold, 4, false).slot(), "starving with nothing else");
	}

	@Test
	void goldenAppleBeforeRottenFleshWhenStarving() {
		var list = List.of(c(0, "rotten_flesh", 4, 0.8f), c(1, "golden_apple", 4, 9.6f));
		assertEquals(1, FoodChooser.choose(list, 3, false).slot());
	}

	@Test
	void emptyAndNull() {
		assertNull(FoodChooser.choose(List.of(), 0, true));
		assertNull(FoodChooser.choose(null, 0, true));
	}

	@Test
	void moddedFoodIsNormal() {
		var list = List.of(new FoodChooser.Candidate(3, "othermod:pie", 6, 5f));
		assertEquals(3, FoodChooser.choose(list, 10, false).slot());
	}
}
