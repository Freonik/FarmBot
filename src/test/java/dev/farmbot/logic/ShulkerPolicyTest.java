package dev.farmbot.logic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ShulkerPolicyTest {
	@Test
	void stashesLootOnly() {
		assertTrue(ShulkerPolicy.stash("minecraft:ancient_debris", false, List.of()));
		assertTrue(ShulkerPolicy.stash("minecraft:diamond", false, List.of()));
		assertTrue(ShulkerPolicy.stash("minecraft:gold_nugget", false, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:netherrack", false, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:red_shulker_box", false, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:diamond_pickaxe", false, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:cooked_beef", true, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:totem_of_undying", false, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:ominous_bottle", false, List.of()));
		assertFalse(ShulkerPolicy.stash("minecraft:diamond", false, List.of("diamond")));
	}
}
