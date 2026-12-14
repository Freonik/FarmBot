package dev.farmbot.craft;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CraftCommandTest {
	@Test
	void parsesItemsAliasesAndCounts() {
		var r = CraftCommand.parse("craft stone_pickaxe");
		assertTrue(r.ok());
		assertEquals(new CraftCommand.Request("minecraft:stone_pickaxe", 1, false), r.request());
		assertEquals("minecraft:stick", CraftCommand.parse("craft sticks 8").request().item());
		assertEquals(8, CraftCommand.parse("craft sticks 8").request().count());
		assertEquals("minecraft:crafting_table", CraftCommand.parse("CRAFT Table").request().item());
		assertEquals("minecraft:wooden_axe", CraftCommand.parse("craft wood_axe").request().item());
		assertEquals("minecraft:iron_sword", CraftCommand.parse("craft minecraft:iron_sword 2").request().item());
		assertEquals("minecraft:planks", CraftCommand.parse("craft planks 16").request().item());
		assertEquals("minecraft:spruce_planks", CraftCommand.parse("craft spruce_planks 4").request().item());
		var best = CraftCommand.parse("craft pickaxe");
		assertTrue(best.request().bestTier());
		assertEquals("pickaxe", best.request().item());
		assertEquals("craft pickaxe 1", best.request().describe());
		assertEquals("craft stone_pickaxe 1", r.request().describe());
	}

	@Test
	void rejectsBadInput() {
		assertFalse(CraftCommand.parse("craft").ok());
		assertFalse(CraftCommand.parse("craft diamond_block").ok());
		assertFalse(CraftCommand.parse("craft netherite_pickaxe").ok());
		assertFalse(CraftCommand.parse("craft stick 0").ok());
		assertFalse(CraftCommand.parse("craft stick 257").ok());
		assertFalse(CraftCommand.parse("craft stick x").ok());
		assertFalse(CraftCommand.parse("craft stick 2 3").ok());
		assertFalse(CraftCommand.parse("craft foo_planks").ok());
		assertFalse(CraftCommand.parse("craft ../x").ok());
		assertTrue(CraftCommand.matches("craft"));
		assertTrue(CraftCommand.matches("  Craft torch"));
		assertFalse(CraftCommand.matches("crafting torch"));
		assertFalse(CraftCommand.matches("mine diamonds"));
		assertFalse(CraftCommand.matches(null));
	}

	@Test
	void everyCraftableItemParses() {
		for (String item : Recipes.craftable()) {
			assertTrue(CraftCommand.parse("craft " + item).ok(), item);
		}
		for (String tier : Recipes.TIERS) {
			for (String tool : List.of("pickaxe", "axe", "shovel", "sword")) {
				assertNotNull(Recipes.get("minecraft:" + tier + "_" + tool), tier + "_" + tool);
			}
		}
	}

	@Test
	void config() {
		List<String> warnings = new ArrayList<>();
		CraftConfig d = CraftConfig.fromJson(null, warnings::add);
		assertTrue(d.autoReplace);
		assertEquals("iron", d.maxTier);
		assertEquals(2, d.maxTierIndex());
		CraftConfig c = CraftConfig.fromJson(JsonParser.parseString("{\"autoReplace\":false,\"maxTier\":\"Diamond\"}"), warnings::add);
		assertFalse(c.autoReplace);
		assertEquals("diamond", c.maxTier);
		assertEquals(3, c.maxTierIndex());
		assertTrue(warnings.isEmpty());
		CraftConfig bad = CraftConfig.fromJson(JsonParser.parseString("{\"autoReplace\":1,\"maxTier\":\"netherite\"}"), warnings::add);
		assertTrue(bad.autoReplace);
		assertEquals("iron", bad.maxTier);
		assertEquals(2, warnings.size());
		CraftConfig round = CraftConfig.fromJson(c.toJson(), w -> fail(w));
		assertFalse(round.autoReplace);
		assertEquals("diamond", round.maxTier);
		var full = dev.farmbot.config.FarmBotConfig.fromJson("{\"craft\":{\"maxTier\":\"stone\"}}", w -> fail(w));
		assertEquals("stone", full.craft.maxTier);
		assertEquals("stone", dev.farmbot.config.FarmBotConfig.fromJson(full.toJson(), w -> fail(w)).craft.maxTier);
	}
}
