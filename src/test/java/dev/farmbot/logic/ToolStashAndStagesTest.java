package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ToolStashAndStagesTest {
	private static final ToolPolicy.Limits L = new ToolPolicy.Limits(10, 5, 30);

	@Test
	void s14bWornDiamondFreshIron() {
		// diamond pickaxe damage 1549/1561 (12 left, retired), iron pickaxe damage 0/250 (fresh)
		var tools = List.of(new ToolPolicy.Tool(0, "minecraft:diamond_pickaxe", 12, 1561, false),
				new ToolPolicy.Tool(1, "minecraft:iron_pickaxe", 250, 250, false));
		int t = ToolPolicy.baritoneThreshold(tools, L);
		assertEquals(12, t);
		assertTrue(250 > t, "iron usable by Baritone");
		assertTrue(12 <= t, "diamond skipped by Baritone");
		assertEquals(List.of(0), ToolPolicy.stashFromHotbar(tools, L));
		assertTrue(ToolPolicy.anyRetired(tools, L));
	}

	@Test
	void noRetiredTools() {
		var tools = List.of(new ToolPolicy.Tool(0, "minecraft:iron_pickaxe", 200, 250, false),
				new ToolPolicy.Tool(1, "minecraft:bow", 1, 384, false), // ignored: not a breaking tool
				new ToolPolicy.Tool(40, "minecraft:shield", 2, 336, false));
		assertEquals(10, ToolPolicy.baritoneThreshold(tools, L));
		assertFalse(ToolPolicy.anyRetired(tools, L));
		assertTrue(ToolPolicy.stashFromHotbar(tools, L).isEmpty());
	}

	@Test
	void retiredToolWithMoreUsesNeverBlocksHealthyTool() {
		// enchanted diamond retired at 79 (threshold max(30, 79)); healthy stone pickaxe 50/131
		var before = List.of(new ToolPolicy.Tool(0, "minecraft:diamond_pickaxe", 79, 1561, true),
				new ToolPolicy.Tool(1, "minecraft:stone_pickaxe", 50, 131, false));
		assertEquals(List.of(0), ToolPolicy.stashFromHotbar(before, L), "the retired diamond leaves the hotbar");
		// after the move the diamond sits in the main inventory and no longer raises the threshold
		var after = List.of(new ToolPolicy.Tool(20, "minecraft:diamond_pickaxe", 79, 1561, true),
				new ToolPolicy.Tool(1, "minecraft:stone_pickaxe", 50, 131, false));
		int t = ToolPolicy.baritoneThreshold(after, L);
		assertEquals(10, t);
		assertTrue(50 > t, "stone pickaxe is not blocked");
		assertTrue(ToolPolicy.bringToHotbar(after, L).isEmpty(), "a usable pickaxe is already in the hotbar");
	}

	@Test
	void bringBestHealthyToolIntoHotbar() {
		var tools = List.of(new ToolPolicy.Tool(2, "minecraft:diamond_pickaxe", 10, 1561, false), // retired, hotbar
				new ToolPolicy.Tool(14, "minecraft:stone_pickaxe", 100, 131, false),
				new ToolPolicy.Tool(15, "minecraft:iron_pickaxe", 200, 250, false),
				new ToolPolicy.Tool(16, "minecraft:iron_axe", 5, 250, false)); // retired axe: not brought
		assertEquals(List.of(15), ToolPolicy.bringToHotbar(tools, L), "best tier first");
	}

	@Test
	void stageOrder() {
		assertEquals(MineStages.Stage.NEARBY, MineStages.first("auto"));
		assertEquals(MineStages.Stage.CAVES, MineStages.next("auto", MineStages.Stage.NEARBY));
		assertEquals(MineStages.Stage.STRIP, MineStages.next("auto", MineStages.Stage.CAVES));
		assertEquals(MineStages.Stage.DONE, MineStages.next("auto", MineStages.Stage.STRIP));
		assertEquals(MineStages.Stage.CAVES, MineStages.first("caves"));
		assertEquals(MineStages.Stage.DONE, MineStages.next("caves", MineStages.Stage.CAVES));
		assertEquals(MineStages.Stage.STRIP, MineStages.first("strip"));
		assertEquals(MineStages.Stage.STRIP, MineStages.first(""));
		assertEquals(MineStages.Stage.DONE, MineStages.next("strip", MineStages.Stage.STRIP));
	}
}
