package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OreTableTest {
	private static final List<String> ORE_ALIASES = List.of("diamonds", "diamond", "iron", "gold", "coal", "copper", "lapis",
			"redstone", "emerald", "emeralds", "quartz", "debris", "netherite", "ancient_debris", "nether_gold_ore",
			"deepslate_diamond_ore", "diamond_ore", "deepslate_iron_ore", "coal_ore");

	@Test
	void everyOreAliasHasALayer() {
		for (String alias : ORE_ALIASES) {
			MiningTarget t = BlockAliases.resolve(alias);
			for (String block : t.blockIds()) {
				String key = OreTable.oreKey(block);
				assertNotNull(key, alias + " / " + block);
				assertNotNull(OreTable.layer(key), key);
			}
		}
	}

	@Test
	void bestYInsideRange() {
		assertFalse(OreTable.all().isEmpty());
		for (OreTable.Layer l : OreTable.all()) {
			assertTrue(l.minY() <= l.bestY() && l.bestY() <= l.maxY(), l.toString());
			assertTrue(l.minY() <= l.peakY() && l.peakY() <= l.maxY(), l.toString());
		}
	}

	@Test
	void diamondsDeepButAboveBedrock() {
		OreTable.Layer d = OreTable.layer("diamond");
		assertEquals("minecraft:overworld", d.dimension());
		assertTrue(d.bestY() > -64 && d.bestY() <= -50, "got " + d.bestY());
		assertEquals("minecraft:the_nether", OreTable.layer("ancient_debris").dimension());
		assertEquals("minecraft:the_nether", OreTable.layer("quartz").dimension());
		assertNotNull(OreTable.layer("emerald").biomeTag());
	}

	@Test
	void clamp() {
		OreTable.Layer d = OreTable.layer("diamond");
		assertEquals(6, OreTable.clampedBestY(d, 0, 255), "custom world without negative Y");
		assertEquals(OreTable.clampedBestY(d, -64, 319), d.bestY());
	}

	@Test
	void nonOres() {
		assertNull(OreTable.oreKey("minecraft:stone"));
		assertNull(OreTable.oreKey("minecraft:oak_log"));
	}
}
