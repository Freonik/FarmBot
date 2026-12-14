package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ToolPolicyTest {
	private static final ToolPolicy.Limits L = new ToolPolicy.Limits(10, 5, 30);

	@Test
	void absoluteVsPercentVsEnchanted() {
		assertEquals(10, ToolPolicy.threshold(59, false, L), "wooden: 5% = 3 < 10");
		assertEquals(79, ToolPolicy.threshold(1561, false, L), "diamond: 5% = 78.05 -> 79");
		assertEquals(79, ToolPolicy.threshold(1561, true, L), "enchanted: max(30, 79)");
		assertEquals(30, ToolPolicy.threshold(250, true, L), "enchanted iron: 30 > 13");
		assertEquals(13, ToolPolicy.threshold(250, false, L));
		assertEquals(0, ToolPolicy.threshold(0, false, L));
		assertEquals(4, ToolPolicy.threshold(5, true, L), "never more than max-1");
	}

	@Test
	void usableAtThreshold() {
		assertFalse(ToolPolicy.usable(10, 59, false, L), "at threshold = retired");
		assertTrue(ToolPolicy.usable(11, 59, false, L));
		assertFalse(ToolPolicy.usable(30, 250, true, L));
		assertTrue(ToolPolicy.usable(31, 250, true, L));
		assertTrue(ToolPolicy.usable(1, 0, false, L), "not damageable");
		assertTrue(ToolPolicy.usable(5, 5, true, L), "new tool always usable");
	}

	@Test
	void lowWarning() {
		assertTrue(ToolPolicy.low(390, 1561));
		assertFalse(ToolPolicy.low(391, 1561));
		assertFalse(ToolPolicy.low(1, 0));
	}

	@Test
	void weaponChoiceSkipsRetired() {
		var tools = List.of(
				new ToolPolicy.Tool(0, "minecraft:diamond_sword", 50, 1561, false),
				new ToolPolicy.Tool(1, "minecraft:stone_sword", 100, 131, false),
				new ToolPolicy.Tool(2, "minecraft:iron_axe", 10, 250, false));
		assertEquals(1, ToolPolicy.chooseWeapon(tools, L), "diamond (50<=79) and axe retired");
		assertEquals(-1, ToolPolicy.chooseWeapon(List.of(new ToolPolicy.Tool(0, "minecraft:iron_sword", 5, 250, false)), L),
				"only weapon retired -> bare hands");
		assertEquals(0, ToolPolicy.chooseWeapon(List.of(new ToolPolicy.Tool(0, "minecraft:iron_sword", 200, 250, false),
				new ToolPolicy.Tool(1, "minecraft:diamond_pickaxe", 1000, 1561, false)), L));
		assertEquals(-1, ToolPolicy.chooseWeapon(null, L));
	}

	@Test
	void strictest() {
		var tools = List.of(new ToolPolicy.Tool(0, "minecraft:diamond_pickaxe", 1000, 1561, false),
				new ToolPolicy.Tool(1, "minecraft:shears", 200, 238, true));
		assertEquals(79, ToolPolicy.strictestThreshold(tools, L));
		assertEquals(10, ToolPolicy.strictestThreshold(List.of(), L));
	}
}
