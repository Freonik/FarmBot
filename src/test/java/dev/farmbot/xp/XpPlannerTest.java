package dev.farmbot.xp;

import dev.farmbot.logic.BlockAliases;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.OreTable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class XpPlannerTest {
	private static final String OW = XpPlanner.OVERWORLD;
	private static final String NETHER = XpPlanner.NETHER;
	private static final String END = "minecraft:the_end";

	// ------------------------------------------------------------------ mode selection

	@Test
	void autoUsesMobFarmOnlyWhenSpotIsInThisDimension() {
		assertEquals(XpPlanner.Mode.MOBFARM, XpPlanner.chooseMode(XpPlanner.Mode.AUTO, OW, OW).mode());
		assertEquals(XpPlanner.Mode.ORES, XpPlanner.chooseMode(XpPlanner.Mode.AUTO, NETHER, OW).mode());
		assertEquals(XpPlanner.Mode.ORES, XpPlanner.chooseMode(XpPlanner.Mode.AUTO, null, OW).mode());
		assertEquals(XpPlanner.Mode.ORES, XpPlanner.chooseMode(null, null, NETHER).mode(), "no mode = auto");
	}

	@Test
	void explicitModes() {
		assertEquals(XpPlanner.Mode.ORES, XpPlanner.chooseMode(XpPlanner.Mode.ORES, OW, OW).mode(), "ores even with a spot");
		assertEquals(XpPlanner.Mode.MOBFARM, XpPlanner.chooseMode(XpPlanner.Mode.MOBFARM, NETHER, NETHER).mode());
		XpPlanner.Choice none = XpPlanner.chooseMode(XpPlanner.Mode.MOBFARM, null, OW);
		assertFalse(none.ok());
		assertTrue(none.error().contains("setxpspot"));
		XpPlanner.Choice elsewhere = XpPlanner.chooseMode(XpPlanner.Mode.MOBFARM, NETHER, OW);
		assertFalse(elsewhere.ok());
		assertTrue(elsewhere.error().contains(NETHER));
	}

	@Test
	void modeParsing() {
		assertEquals(XpPlanner.Mode.ORES, XpPlanner.Mode.parse("ORES"));
		assertEquals(XpPlanner.Mode.MOBFARM, XpPlanner.Mode.parse("mobfarm"));
		assertEquals(XpPlanner.Mode.AUTO, XpPlanner.Mode.parse("auto"));
		assertNull(XpPlanner.Mode.parse("fishing"));
		assertNull(XpPlanner.Mode.parse(null));
	}

	// ------------------------------------------------------------------ ore priority

	@Test
	void woodenPickaxeOnlyCoalInOverworld() {
		XpPlanner.OrePlan p = XpPlanner.planOres(OW, ItemRanks.TIER_WOOD);
		assertEquals(List.of("coal"), p.keys());
		assertEquals("coal", p.anchor().key());
		assertEquals(48, p.anchorY());
		assertEquals(List.of("minecraft:coal_ore", "minecraft:deepslate_coal_ore"), p.blockIds());
	}

	@Test
	void stonePickaxeAddsLapisButNotIronTierOres() {
		XpPlanner.OrePlan p = XpPlanner.planOres(OW, ItemRanks.TIER_STONE);
		assertEquals(2, p.keys().size());
		assertTrue(p.keys().containsAll(List.of("coal", "lapis")));
		assertFalse(p.keys().contains("redstone"));
		assertFalse(p.keys().contains("diamond"));
		assertEquals(ItemRanks.TIER_STONE, p.requiredTier());
		// coal at Y 48 gives more XP per mined layer than lapis at Y 0
		assertEquals("coal", p.anchor().key());
		assertTrue(XpPlanner.layerXp(XpPlanner.allowed(OW, 2), 48) > XpPlanner.layerXp(XpPlanner.allowed(OW, 2), 0));
	}

	@Test
	void ironPickaxeMinesEveryOverworldXpOreAnchoredAtDiamonds() {
		for (int tier : new int[] {ItemRanks.TIER_IRON, ItemRanks.TIER_DIAMOND}) {
			XpPlanner.OrePlan p = XpPlanner.planOres(OW, tier);
			assertEquals(List.of("diamond", "emerald", "lapis", "redstone", "coal"), p.keys(), "anchor first, then by average XP");
			assertEquals("diamond", p.anchor().key());
			assertEquals(-53, p.anchorY(), "deep redstone layer (-58) is not 15 % better: stay above the lava level");
			assertEquals(10, p.blockIds().size(), "normal + deepslate variant of each ore");
			assertEquals("minecraft:diamond_ore", p.blockIds().get(0), "MineTask takes the strip-mining Y from the first block");
			assertEquals(ItemRanks.TIER_IRON, p.requiredTier());
			assertEquals(List.of("minecraft:diamond", "minecraft:emerald", "minecraft:lapis_lazuli", "minecraft:redstone",
					"minecraft:coal"), p.dropIds());
		}
	}

	@Test
	void emeraldNeverAnchors() {
		for (int tier = 1; tier <= 4; tier++) {
			XpPlanner.OrePlan p = XpPlanner.planOres(OW, tier);
			assertNotEquals("emerald", p.anchor().key(), "biome-limited: MineTask would refuse outside emerald biomes");
			assertNull(OreTable.layer(p.anchor().key()).biomes());
		}
	}

	@Test
	void netherQuartzAndGold() {
		XpPlanner.OrePlan p = XpPlanner.planOres(NETHER, ItemRanks.TIER_WOOD);
		assertEquals(List.of("quartz", "nether_gold"), p.keys(), "quartz (2-5) before nether gold (0-1)");
		assertEquals(77, p.anchorY());
		assertEquals(List.of("minecraft:nether_quartz_ore", "minecraft:nether_gold_ore"), p.blockIds());
		for (XpPlanner.XpOre o : p.ores()) {
			assertEquals(NETHER, o.dimension());
		}
	}

	@Test
	void noXpOresInTheEndOrWithoutPickaxe() {
		assertNull(XpPlanner.planOres(END, ItemRanks.TIER_DIAMOND));
		assertNull(XpPlanner.planOres(OW, 0));
	}

	@Test
	void xpValuesAndTiersMatchTheGame() {
		for (XpPlanner.XpOre o : XpPlanner.ORES) {
			assertNotNull(OreTable.layer(o.key()), o.key());
			assertEquals(OreTable.layer(o.key()).dimension(), o.dimension(), o.key());
			for (String block : o.blockIds()) {
				assertEquals(o.key(), OreTable.oreKey(block), block);
				assertEquals(o.tier(), BlockAliases.resolve(block).requiredPickTier(), block + " tier like 'mine'");
				assertEquals(List.of(o.dropId()), BlockAliases.resolve(block).dropItemIds(), block + " drop like 'mine'");
			}
			assertTrue(o.minXp() >= 0 && o.minXp() < o.maxXp());
		}
		assertEquals(5.0, byKey("diamond").avgXp());
		assertEquals(1.0, byKey("coal").avgXp());
		assertEquals(0.5, byKey("nether_gold").avgXp());
	}

	@Test
	void densityIsZeroOutsideTheOreRange() {
		assertEquals(0.0, byKey("diamond").xpPerLayer(40));
		assertEquals(0.0, byKey("redstone").xpPerLayer(20));
		assertTrue(byKey("diamond").xpPerLayer(-53) > 0);
	}

	private static XpPlanner.XpOre byKey(String key) {
		return XpPlanner.ORES.stream().filter(o -> o.key().equals(key)).findFirst().orElseThrow();
	}

	// ------------------------------------------------------------------ silk touch

	@Test
	void onlySilkTouchPickaxeIsRefused() {
		XpPlanner.PickCheck c = XpPlanner.checkPicks(List.of(new XpPlanner.Pick(ItemRanks.TIER_DIAMOND, true, true)));
		assertFalse(c.ok());
		assertFalse(c.noTool(), "not 'no tool': the bot must not walk home, the owner has to give it another pickaxe");
		assertEquals(XpPlanner.SILK_REFUSAL, c.refusal());
	}

	@Test
	void silkTouchPlusPlainPickaxeUsesThePlainOneManually() {
		XpPlanner.PickCheck c = XpPlanner.checkPicks(List.of(new XpPlanner.Pick(ItemRanks.TIER_DIAMOND, true, true),
				new XpPlanner.Pick(ItemRanks.TIER_STONE, false, true)));
		assertTrue(c.ok());
		assertEquals(ItemRanks.TIER_STONE, c.tier(), "the tier of the plain pickaxe decides the ores");
		assertTrue(c.manualTool(), "Baritone would pick the faster Silk Touch pickaxe");
	}

	@Test
	void retiredPlainPickaxeDoesNotCount() {
		XpPlanner.PickCheck c = XpPlanner.checkPicks(List.of(new XpPlanner.Pick(ItemRanks.TIER_IRON, true, true),
				new XpPlanner.Pick(ItemRanks.TIER_IRON, false, false)));
		assertFalse(c.ok());
		assertEquals(XpPlanner.SILK_REFUSAL, c.refusal());
		XpPlanner.PickCheck retiredSilk = XpPlanner.checkPicks(List.of(new XpPlanner.Pick(ItemRanks.TIER_DIAMOND, true, false),
				new XpPlanner.Pick(ItemRanks.TIER_IRON, false, true)));
		assertTrue(retiredSilk.ok());
		assertFalse(retiredSilk.manualTool(), "a retired Silk Touch pickaxe is never used by Baritone (itemSaver)");
	}

	@Test
	void noPickaxeIsNoTool() {
		XpPlanner.PickCheck c = XpPlanner.checkPicks(List.of());
		assertFalse(c.ok());
		assertTrue(c.noTool());
		XpPlanner.PickCheck plain = XpPlanner.checkPicks(List.of(new XpPlanner.Pick(ItemRanks.TIER_IRON, false, true)));
		assertTrue(plain.ok());
		assertFalse(plain.manualTool());
		assertEquals(ItemRanks.TIER_IRON, plain.tier());
	}

	// ------------------------------------------------------------------ target level

	@Test
	void targetLevelCompletion() {
		assertFalse(XpPlanner.reached(0, 1));
		assertFalse(XpPlanner.reached(29, 30));
		assertTrue(XpPlanner.reached(30, 30));
		assertTrue(XpPlanner.reached(31, 30));
	}

	@Test
	void levelText() {
		assertEquals("level 12 (45%) of 30", XpPlanner.levelText(12, 0.4567f, 30));
		assertEquals("level 0 (0%) of 5", XpPlanner.levelText(0, Float.NaN, 5));
		assertEquals("level 3 (99%) of 5", XpPlanner.levelText(3, 1.0f, 5));
	}
}
