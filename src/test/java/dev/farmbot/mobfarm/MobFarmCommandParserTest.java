package dev.farmbot.mobfarm;

import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.config.Home;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.CommandParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MobFarmCommandParserTest {
	@Test
	void otherVerbsAreNotOurs() {
		assertNull(MobFarmCommandParser.parse("mine diamonds 5"));
		assertNull(MobFarmCommandParser.parse("xp 30 mobfarm"));
		assertNull(MobFarmCommandParser.parse(""));
		assertNull(MobFarmCommandParser.parse(null));
		assertNull(MobFarmCommandParser.parse("mobfarms"));
	}

	@Test
	void start() {
		MobFarmCommandParser.Parsed p = MobFarmCommandParser.parse("mobfarm");
		assertEquals(MobFarmCommandParser.Kind.START, p.kind());
		assertEquals(0, p.minutes());
		assertNull(p.item());
		assertEquals("mobfarm", p.describe());
		p = MobFarmCommandParser.parse("  MobFarm   120 ");
		assertEquals(120, p.minutes());
		assertEquals("mobfarm 120", p.describe());
		p = MobFarmCommandParser.parse("mobfarm gunpowder 640");
		assertEquals("minecraft:gunpowder", p.item());
		assertEquals(640, p.count());
		assertEquals("mobfarm minecraft:gunpowder 640", p.describe());
		assertEquals(p, MobFarmCommandParser.parse(p.describe()), "canonical form re-parses to the same command");
		assertEquals("othermod:ruby", MobFarmCommandParser.parse("mobfarm OtherMod:Ruby 3").item());
	}

	@Test
	void badStart() {
		for (String bad : new String[] {"mobfarm 0", "mobfarm -5", "mobfarm 10081", "mobfarm gunpowder", "mobfarm gunpowder 0",
				"mobfarm gunpowder ten", "mobfarm 64 gunpowder", "mobfarm gunpowder 64 extra", "mobfarm g?n 5", "mobfarm 1.5"}) {
			MobFarmCommandParser.Parsed p = MobFarmCommandParser.parse(bad);
			assertNotNull(p, bad);
			assertEquals(MobFarmCommandParser.Kind.ERROR, p.kind(), bad);
			assertFalse(p.error().isBlank(), bad);
		}
	}

	@Test
	void spotAndChest() {
		assertEquals(MobFarmCommandParser.Kind.SET_SPOT_HERE, MobFarmCommandParser.parse("setmobspot").kind());
		MobFarmCommandParser.Parsed p = MobFarmCommandParser.parse("setmobspot 10 -60 -3000");
		assertEquals(MobFarmCommandParser.Kind.SET_SPOT_AT, p.kind());
		assertEquals(10, p.x());
		assertEquals(-60, p.y());
		assertEquals(-3000, p.z());
		assertEquals(MobFarmCommandParser.Kind.CLEAR_SPOT, MobFarmCommandParser.parse("setmobspot clear").kind());
		assertEquals(MobFarmCommandParser.Kind.ERROR, MobFarmCommandParser.parse("setmobspot 1 2").kind());
		assertEquals(MobFarmCommandParser.Kind.ERROR, MobFarmCommandParser.parse("setmobspot 1 2 x").kind());
		assertEquals(MobFarmCommandParser.Kind.ERROR, MobFarmCommandParser.parse("setmobspot 1 5000 3").kind());
		assertEquals(MobFarmCommandParser.Kind.ERROR, MobFarmCommandParser.parse("setmobspot - 5 3").kind());
		assertEquals(MobFarmCommandParser.Kind.SET_CHEST, MobFarmCommandParser.parse("setmobchest").kind());
		assertEquals(MobFarmCommandParser.Kind.CLEAR_CHEST, MobFarmCommandParser.parse("setmobchest clear").kind());
		assertEquals(MobFarmCommandParser.Kind.ERROR, MobFarmCommandParser.parse("setmobchest 1 2 3").kind());
	}

	@Test
	void mainParserDoesNotKnowOurVerbs() {
		assertFalse(CommandParser.parse("mobfarm").ok());
		assertFalse(CommandParser.parse("setmobspot").ok());
		assertFalse(CommandParser.parse("setmobchest").ok());
	}

	@Test
	void botCommandCarriesTheCanonicalLine() {
		BotCommand c = new BotCommand(BotCommand.Type.MOBFARM, "mobfarm minecraft:gunpowder 640", 640);
		assertTrue(c.isWork());
		assertEquals("mobfarm minecraft:gunpowder 640", c.describe());
		assertTrue(MobFarmCommandParser.handles(c.describe()));
	}

	@Test
	void config() {
		List<String> warnings = new ArrayList<>();
		FarmBotConfig c = FarmBotConfig.fromJson("{\"owners\":[\"Freonik\"]}", warnings::add);
		assertNull(c.mobfarm.spot);
		assertNull(c.mobfarm.chest);
		assertEquals(3, c.mobfarm.depositAtFreeSlots);
		assertFalse(c.mobfarm.attackEndermen);
		assertFalse(c.mobfarm.goldFarm);
		assertEquals(24, c.mobfarm.protectRadius);
		assertEquals(16, c.mobfarm.protectHeight);
		assertTrue(warnings.isEmpty());

		c.mobfarm.spot = new Home(1, 64, -2, "minecraft:overworld");
		c.mobfarm.chest = new Home(3, 64, -2, "minecraft:overworld");
		c.mobfarm.depositAtFreeSlots = 5;
		c.mobfarm.goldFarm = true;
		c.mobfarm.attackEndermen = true;
		c.mobfarm.protectRadius = 32;
		FarmBotConfig back = FarmBotConfig.fromJson(c.toJson(), warnings::add);
		assertEquals(c.mobfarm.spot, back.mobfarm.spot);
		assertEquals(c.mobfarm.chest, back.mobfarm.chest);
		assertEquals(5, back.mobfarm.depositAtFreeSlots);
		assertTrue(back.mobfarm.goldFarm);
		assertTrue(back.mobfarm.attackEndermen);
		assertEquals(32, back.mobfarm.protectRadius);
		assertTrue(warnings.isEmpty(), warnings.toString());

		FarmBotConfig bad = FarmBotConfig.fromJson("{\"mobfarm\":{\"depositAtFreeSlots\":99,\"goldFarm\":\"yes\",\"spot\":{\"x\":1},"
				+ "\"protectRadius\":2}}", warnings::add);
		assertEquals(3, bad.mobfarm.depositAtFreeSlots);
		assertFalse(bad.mobfarm.goldFarm);
		assertNull(bad.mobfarm.spot);
		assertEquals(24, bad.mobfarm.protectRadius);
		assertEquals(4, warnings.size(), warnings.toString());
		warnings.clear();
		assertNotNull(FarmBotConfig.fromJson("{\"mobfarm\":[1]}", warnings::add).mobfarm);
		assertEquals(1, warnings.size());
	}
}
