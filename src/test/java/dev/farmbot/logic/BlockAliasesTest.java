package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlockAliasesTest {
	@Test
	void diamondsAliasCoversBothOres() {
		MiningTarget t = BlockAliases.resolve("diamonds");
		assertEquals(List.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"), t.blockIds());
		assertEquals(List.of("minecraft:diamond"), t.dropItemIds());
		assertEquals(ItemRanks.TIER_IRON, t.requiredPickTier());
		assertEquals(t.blockIds(), BlockAliases.resolve("diamond").blockIds());
		assertEquals(t.dropItemIds(), BlockAliases.resolve("diamond").dropItemIds());
	}

	@Test
	void iron() {
		MiningTarget t = BlockAliases.resolve("iron");
		assertTrue(t.blockIds().contains("minecraft:iron_ore"));
		assertTrue(t.blockIds().contains("minecraft:deepslate_iron_ore"));
		assertEquals(List.of("minecraft:raw_iron"), t.dropItemIds());
		assertEquals(ItemRanks.TIER_STONE, t.requiredPickTier());
	}

	@Test
	void singleOreIdsWithAndWithoutNamespace() {
		MiningTarget a = BlockAliases.resolve("deepslate_diamond_ore");
		MiningTarget b = BlockAliases.resolve("minecraft:deepslate_diamond_ore");
		assertEquals(a.blockIds(), b.blockIds());
		assertEquals(List.of("minecraft:deepslate_diamond_ore"), a.blockIds());
		assertEquals(List.of("minecraft:diamond"), a.dropItemIds());
	}

	@Test
	void coalAndDebris() {
		assertEquals(List.of("minecraft:coal"), BlockAliases.resolve("coal_ore").dropItemIds());
		MiningTarget d = BlockAliases.resolve("ancient_debris");
		assertEquals(List.of("minecraft:ancient_debris"), d.blockIds());
		assertEquals(ItemRanks.TIER_DIAMOND, d.requiredPickTier());
		assertEquals(d.blockIds(), BlockAliases.resolve("netherite").blockIds());
	}

	@Test
	void unknownBlockPassesThroughWithoutDrops() {
		MiningTarget t = BlockAliases.resolve("sandstone");
		assertEquals(List.of("minecraft:sandstone"), t.blockIds());
		assertTrue(t.dropItemIds().isEmpty());
		assertEquals(0, t.requiredPickTier());
	}

	@Test
	void foreignNamespaceKept() {
		MiningTarget t = BlockAliases.resolve("othermod:ruby_ore");
		assertEquals(List.of("othermod:ruby_ore"), t.blockIds());
	}

	@Test
	void logs() {
		assertTrue(BlockAliases.isLogAlias("logs"));
		assertTrue(BlockAliases.isLogAlias("minecraft:wood"));
		assertFalse(BlockAliases.isLogAlias("oak_log"));
		MiningTarget t = BlockAliases.resolve("logs");
		assertTrue(t.blockIds().contains("minecraft:oak_log"));
		assertTrue(t.dropItemIds().isEmpty(), "logs count their own block items");
	}
}
