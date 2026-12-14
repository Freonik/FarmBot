package dev.farmbot.logic;

import dev.farmbot.breeze.BreezeCommandParser;
import dev.farmbot.craft.CraftCommand;
import dev.farmbot.smelt.SmeltParser;
import dev.farmbot.xp.XpCommandParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase-3 command types: their describe() is a command line the feature parsers accept again (resume after death). */
class Phase3IntegrationTest {
	@Test
	void featureCommandTypesRoundTrip() {
		BotCommand xp = new BotCommand(BotCommand.Type.XP, "xp 30 ores", 30, "ores");
		assertEquals("xp 30 ores", xp.describe());
		assertTrue(xp.isWork());
		assertTrue(XpCommandParser.parse(xp.describe()).ok());

		BotCommand breeze = new BotCommand(BotCommand.Type.BREEZE, "breeze 16", 16);
		assertEquals("breeze 16", breeze.describe());
		assertTrue(breeze.isWork());
		assertEquals(BreezeCommandParser.Kind.START, BreezeCommandParser.parse(breeze.describe()).kind());

		BotCommand craft = new BotCommand(BotCommand.Type.CRAFT, "minecraft:stone_pickaxe", 2);
		assertEquals("craft stone_pickaxe 2", craft.describe());
		assertTrue(CraftCommand.parse(craft.describe()).ok());

		assertTrue(SmeltParser.isSmelt(new BotCommand(BotCommand.Type.SMELT, "smelt iron 5", 5).describe()));
		assertTrue(new BotCommand(BotCommand.Type.SMELT, "smelt iron 5", 5).isWork());
	}

	@Test
	void helpListsPhase3Commands() {
		for (String c : new String[] {"craft", "smelt", "xp <levels>", "setxpspot", "breeze", "setbreeze"}) {
			assertTrue(CommandParser.USAGE.contains(c), c);
		}
	}
}
