package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ItemRanksTest {
	@Test
	void pickaxes() {
		assertEquals(ItemRanks.TIER_DIAMOND, ItemRanks.pickaxeTier("minecraft:netherite_pickaxe"));
		assertEquals(ItemRanks.TIER_IRON, ItemRanks.pickaxeTier("iron_pickaxe"));
		assertEquals(ItemRanks.TIER_WOOD, ItemRanks.pickaxeTier("minecraft:golden_pickaxe"));
		assertEquals(0, ItemRanks.pickaxeTier("minecraft:iron_axe"));
		assertEquals(0, ItemRanks.pickaxeTier("othermod:iron_pickaxe"));
	}

	@Test
	void swordBeatsAxeOfSameMaterial() {
		for (String m : new String[] {"wooden", "stone", "iron", "diamond", "netherite"}) {
			assertTrue(ItemRanks.weaponScore(m + "_sword") > ItemRanks.weaponScore(m + "_axe"), m);
		}
		assertTrue(ItemRanks.weaponScore("diamond_axe") > ItemRanks.weaponScore("stone_sword"));
		assertEquals(0, ItemRanks.weaponScore("minecraft:diamond_pickaxe"));
		assertTrue(ItemRanks.isAxe("minecraft:iron_axe"));
		assertFalse(ItemRanks.isAxe("minecraft:iron_pickaxe"));
	}

	@Test
	void goodWeapon() {
		assertTrue(ItemRanks.isGoodWeapon("minecraft:stone_sword"));
		assertFalse(ItemRanks.isGoodWeapon("minecraft:wooden_sword"));
		assertFalse(ItemRanks.isGoodWeapon(""));
	}

	@Test
	void armor() {
		assertEquals(ItemRanks.ArmorSlot.HEAD, ItemRanks.armorSlot("minecraft:turtle_helmet"));
		assertEquals(ItemRanks.ArmorSlot.CHEST, ItemRanks.armorSlot("diamond_chestplate"));
		assertEquals(ItemRanks.ArmorSlot.FEET, ItemRanks.armorSlot("leather_boots"));
		assertNull(ItemRanks.armorSlot("minecraft:elytra"));
		assertNull(ItemRanks.armorSlot("minecraft:diamond_horse_armor"));
		assertTrue(ItemRanks.armorScore("netherite_leggings") > ItemRanks.armorScore("diamond_leggings"));
		assertTrue(ItemRanks.armorScore("iron_helmet") > ItemRanks.armorScore("chainmail_helmet"));
		assertTrue(ItemRanks.armorScore("chainmail_helmet") > ItemRanks.armorScore("leather_helmet"));
		assertEquals(0, ItemRanks.armorScore("minecraft:carved_pumpkin"));
	}
}
