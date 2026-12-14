package dev.farmbot.craft;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CraftPlannerTest {
	private static List<String> outputs(CraftPlanner.Plan p) {
		return p.steps().stream().map(s -> s.recipe().output().replace("minecraft:", "") + "x" + s.times()).toList();
	}

	@Test
	void woodenPickaxeFromTwoLogs() {
		var p = CraftPlanner.plan(Map.of("minecraft:oak_log", 2), "wooden_pickaxe", 1, true);
		assertTrue(p.ok(), p.describeMissing());
		// 3 planks for the head + 2 planks for 4 sticks = 5 planks = 2 logs
		assertEquals(List.of("oak_planksx2", "stickx1", "wooden_pickaxex1"), outputs(p));
		assertTrue(p.needsTable());
	}

	@Test
	void oneLogIsNotEnough() {
		var p = CraftPlanner.plan(Map.of("minecraft:oak_log", 1), "wooden_pickaxe", 1, true);
		assertFalse(p.ok());
		assertEquals(Map.of("#logs", 1), p.missing());
	}

	@Test
	void ironPickaxeNeedsIngots() {
		var p = CraftPlanner.plan(Map.of("minecraft:stick", 2, "minecraft:iron_ingot", 2), "iron_pickaxe", 1, true);
		assertFalse(p.ok());
		assertEquals(1, p.missing().get("minecraft:iron_ingot"));
		var ok = CraftPlanner.plan(Map.of("minecraft:stick", 2, "minecraft:iron_ingot", 3), "iron_pickaxe", 1, true);
		assertTrue(ok.ok());
		assertEquals(List.of("iron_pickaxex1"), outputs(ok));
	}

	@Test
	void sticksAndPlanksFit2x2() {
		var p = CraftPlanner.plan(Map.of("minecraft:birch_log", 1), "stick", 8, false);
		assertTrue(p.ok());
		assertFalse(p.needsTable());
		assertEquals(List.of("birch_planksx1", "stickx2"), outputs(p));
		var planks = CraftPlanner.plan(Map.of("minecraft:spruce_log", 3), "planks", 10, false);
		assertEquals(List.of("spruce_planksx3"), outputs(planks));
	}

	@Test
	void carriesATableWhenNoneIsNearby() {
		var p = CraftPlanner.plan(Map.of("minecraft:oak_log", 3), "wooden_pickaxe", 1, false);
		assertTrue(p.ok(), p.describeMissing());
		assertTrue(outputs(p).contains("crafting_tablex1"));
		assertEquals("crafting_table", outputs(p).get(1).replace("x1", ""), "table made from planks first");
		var fromInv = CraftPlanner.plan(Map.of("minecraft:oak_log", 2, "minecraft:crafting_table", 1), "wooden_pickaxe", 1, false);
		assertFalse(outputs(fromInv).contains("crafting_tablex1"), "uses the carried table");
		assertFalse(CraftPlanner.plan(Map.of("minecraft:oak_log", 2), "wooden_pickaxe", 1, false).ok(), "2 logs: not enough for the table too");
	}

	@Test
	void mixedPlankTypesAndStoneVariants() {
		var p = CraftPlanner.plan(Map.of("minecraft:oak_planks", 1, "minecraft:birch_planks", 1, "minecraft:cobbled_deepslate", 2,
				"minecraft:cobblestone", 1), "stone_pickaxe", 1, true);
		assertTrue(p.ok(), p.describeMissing());
		assertEquals(List.of("stickx1", "stone_pickaxex1"), outputs(p));
	}

	@Test
	void bestToolRespectsMaxTier() {
		Map<String, Integer> inv = Map.of("minecraft:diamond", 3, "minecraft:iron_ingot", 3, "minecraft:stick", 2);
		assertEquals("minecraft:iron_pickaxe", CraftPlanner.bestTool(inv, "pickaxe", 0, 2, true).target(), "maxTier iron: no diamonds spent");
		assertEquals("minecraft:diamond_pickaxe", CraftPlanner.bestTool(inv, "pickaxe", 0, 3, true).target());
		assertNull(CraftPlanner.bestTool(Map.of("minecraft:stick", 2), "pickaxe", 0, 2, true));
		assertEquals("minecraft:stone_pickaxe", CraftPlanner.bestTool(Map.of("minecraft:cobblestone", 3, "minecraft:oak_log", 1), "pickaxe", 1, 2, true).target());
		assertNull(CraftPlanner.bestTool(Map.of("minecraft:oak_log", 4), "pickaxe", 1, 2, true), "minTier stone: wood is not enough");
	}

	@Test
	void misc() {
		assertTrue(CraftPlanner.plan(Map.of("minecraft:coal", 1, "minecraft:stick", 1), "torch", 4, false).ok());
		assertTrue(CraftPlanner.plan(Map.of("minecraft:charcoal", 1, "minecraft:oak_planks", 2), "torch", 4, false).ok());
		assertTrue(CraftPlanner.plan(Map.of("minecraft:iron_ingot", 2), "shears", 1, false).ok());
		assertTrue(CraftPlanner.plan(Map.of("minecraft:wheat", 3), "bread", 1, true).ok());
		assertTrue(CraftPlanner.plan(Map.of("minecraft:cobblestone", 8), "furnace", 1, true).ok());
		assertTrue(CraftPlanner.plan(Map.of("minecraft:oak_log", 2), "chest", 1, true).ok());
		assertTrue(CraftPlanner.plan(Map.of("minecraft:iron_ingot", 3), "bucket", 1, true).ok());
		assertFalse(CraftPlanner.plan(Map.of(), "netherite_pickaxe", 1, true).ok());
		assertEquals("minecraft:crimson_planks", Ingredient.planksFor("minecraft:stripped_crimson_stem"));
		assertEquals("minecraft:oak_planks", Ingredient.planksFor("minecraft:oak_wood"));
		assertNull(Ingredient.planksFor("minecraft:oak_planks"));
	}

	@Test
	void gridIndex() {
		Recipe pick = Recipes.get("minecraft:iron_pickaxe");
		assertEquals(List.of(0, 1, 2, 4, 7), java.util.stream.IntStream.range(0, 9).filter(i -> pick.cells().get(i) != null)
				.map(i -> pick.gridIndex(i, 3)).boxed().toList());
		Recipe sticks = Recipes.get("minecraft:stick");
		assertEquals(2, sticks.gridIndex(1, 2), "second row in a 2x2 grid");
		assertTrue(sticks.fits2x2());
		assertFalse(pick.fits2x2());
	}

	@Test
	void usedListsWhatAWithdrawalMustProvide() {
		// inventory + chest combined: the plan says which base items it consumes
		var p = CraftPlanner.plan(Map.of("minecraft:oak_log", 5, "minecraft:iron_ingot", 10), "iron_pickaxe", 1, true);
		assertTrue(p.ok());
		assertEquals(Map.of("minecraft:oak_log", 1, "minecraft:iron_ingot", 3), p.used());
		var sticks = CraftPlanner.plan(Map.of("minecraft:stick", 1, "minecraft:oak_planks", 4, "minecraft:diamond", 3), "diamond_sword", 1, true);
		assertEquals(Map.of("minecraft:stick", 1, "minecraft:diamond", 2), sticks.used());
	}

	@Test
	void specificPlanksUseMatchingLogsOnly() {
		var p = CraftPlanner.plan(Map.of("minecraft:oak_log", 4, "minecraft:birch_log", 1), "birch_planks", 8, false);
		assertFalse(p.ok());
		var ok = CraftPlanner.plan(Map.of("minecraft:oak_log", 4, "minecraft:stripped_birch_log", 2), "birch_planks", 8, false);
		assertTrue(ok.ok(), ok.describeMissing());
		assertEquals(List.of("birch_planksx2"), outputs(ok));
		var crimson = CraftPlanner.plan(Map.of("minecraft:crimson_stem", 1), "crimson_planks", 4, false);
		assertTrue(crimson.ok());
	}

	@Test
	void countZeroAndUnknown() {
		assertFalse(CraftPlanner.plan(Map.of("minecraft:oak_log", 4), "stick", 0, true).ok());
		assertTrue(CraftPlanner.plan(Map.of(), "dirt", 1, true).missing().containsKey("recipe:minecraft:dirt"));
	}

	@Test
	void bulkPlanksAndTorches() {
		var p = CraftPlanner.plan(Map.of("minecraft:oak_log", 64), "planks", 256, false);
		assertTrue(p.ok());
		assertEquals(List.of("oak_planksx64"), outputs(p));
		var t = CraftPlanner.plan(Map.of("minecraft:coal", 16, "minecraft:oak_log", 2), "torch", 64, false);
		assertTrue(t.ok(), t.describeMissing());
		assertEquals(List.of("oak_planksx2", "stickx4", "torchx16"), outputs(t));
		var short1 = CraftPlanner.plan(Map.of("minecraft:coal", 16, "minecraft:oak_log", 1), "torch", 64, false);
		assertEquals(Map.of("#logs", 1), short1.missing(), "only the base material is reported");
		assertEquals("1 logs", short1.describeMissing());
	}

	@Test
	void autoReplaceSkipsTiersThatWouldRetireAtOnce() {
		var defaults = new dev.farmbot.logic.ToolPolicy.Limits(10, 5, 30);
		assertTrue(Recipes.worthCrafting("minecraft:wooden_pickaxe", defaults), "59 - 10 = 49 uses");
		var strict = new dev.farmbot.logic.ToolPolicy.Limits(58, 5, 30);
		assertFalse(Recipes.worthCrafting("minecraft:wooden_pickaxe", strict), "59 - 58 = 1 use");
		assertTrue(Recipes.worthCrafting("minecraft:stone_pickaxe", strict), "131 - 58 = 73 uses");
		var border = new dev.farmbot.logic.ToolPolicy.Limits(49, 0, 30);
		assertTrue(Recipes.worthCrafting("minecraft:wooden_sword", border), "exactly 10 uses");
		assertFalse(Recipes.worthCrafting("minecraft:wooden_sword", new dev.farmbot.logic.ToolPolicy.Limits(50, 0, 30)));
		assertTrue(Recipes.worthCrafting("minecraft:stick", strict), "not a tool");
		assertEquals(238, Recipes.maxDurability("minecraft:shears"));
		assertEquals(1561, Recipes.maxDurability("minecraft:diamond_axe"));

		Map<String, Integer> inv = Map.of("minecraft:oak_log", 8, "minecraft:cobblestone", 3);
		assertEquals("minecraft:stone_pickaxe", CraftPlanner.bestTool(inv, "pickaxe", 0, 2, true).target());
		var woodOnly = Map.of("minecraft:oak_log", 8);
		assertEquals("minecraft:wooden_pickaxe", CraftPlanner.bestTool(woodOnly, "pickaxe", 0, 2, true).target());
		assertNull(CraftPlanner.bestTool(woodOnly, "pickaxe", 0, 2, true,
				t -> Recipes.worthCrafting("minecraft:" + Recipes.TIERS.get(t) + "_pickaxe", strict)), "wooden skipped");
	}
}
