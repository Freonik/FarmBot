package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DepositPolicyTest {
	@Test
	void keepsEquipmentAndFood() {
		assertTrue(DepositPolicy.keep("minecraft:diamond_pickaxe", false, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:iron_sword", false, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:stone_axe", false, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:iron_chestplate", false, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:shield", false, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:bread", true, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:oak_sapling", false, List.of()));
		assertTrue(DepositPolicy.keep("minecraft:torch", false, List.of()));
	}

	@Test
	void depositsLoot() {
		assertFalse(DepositPolicy.keep("minecraft:diamond", false, List.of()));
		assertFalse(DepositPolicy.keep("minecraft:raw_iron", false, List.of()));
		assertFalse(DepositPolicy.keep("minecraft:cobblestone", false, List.of()));
		assertFalse(DepositPolicy.keep("minecraft:oak_log", false, List.of()));
		assertFalse(DepositPolicy.keep("minecraft:rotten_flesh", true, List.of()), "bad food is deposited");
		assertFalse(DepositPolicy.keep("othermod:ruby", false, List.of()));
	}

	@Test
	void extraKeeps() {
		assertTrue(DepositPolicy.keep("minecraft:cobblestone", false, List.of("cobblestone")));
		assertTrue(DepositPolicy.keep("othermod:ruby", false, List.of("othermod:ruby")));
	}

	@Test
	void keepsLargestThrowawayStack() {
		var throwaway = List.of("minecraft:cobblestone", "minecraft:dirt", "minecraft:netherrack");
		var stacks = List.of(
				new DepositPolicy.Stack(3, "minecraft:dirt", 20),
				new DepositPolicy.Stack(5, "minecraft:diamond", 64),
				new DepositPolicy.Stack(7, "minecraft:cobblestone", 64),
				new DepositPolicy.Stack(9, "minecraft:cobblestone", 64));
		assertEquals(7, DepositPolicy.throwawayToKeep(stacks, throwaway));
		assertEquals(-1, DepositPolicy.throwawayToKeep(List.of(new DepositPolicy.Stack(1, "minecraft:diamond", 3)), throwaway));
		assertEquals(-1, DepositPolicy.throwawayToKeep(null, throwaway));
		assertEquals(3, DepositPolicy.throwawayToKeep(List.of(new DepositPolicy.Stack(3, "minecraft:dirt", 1)), throwaway));
	}
}
