package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommandParserTest {
	private static BotCommand ok(String s) {
		CommandParser.Result r = CommandParser.parse(s);
		assertTrue(r.ok(), () -> "expected ok for '" + s + "' but got: " + r.error());
		return r.command();
	}

	private static String err(String s) {
		CommandParser.Result r = CommandParser.parse(s);
		assertFalse(r.ok(), () -> "expected error for '" + s + "'");
		assertNotNull(r.error());
		return r.error();
	}

	@Test
	void mineWithCount() {
		BotCommand c = ok("mine diamond_ore 5");
		assertEquals(BotCommand.Type.MINE, c.type());
		assertEquals("diamond_ore", c.target());
		assertEquals(5, c.count());
	}

	@Test
	void mineDefaultsCountAndLowercases() {
		BotCommand c = ok("  MINE   Minecraft:Iron_Ore ");
		assertEquals("minecraft:iron_ore", c.target());
		assertEquals(CommandParser.DEFAULT_MINE_COUNT, c.count());
	}

	@Test
	void mineErrors() {
		err("mine");
		err("mine diamonds 0");
		err("mine diamonds -3");
		err("mine diamonds abc");
		err("mine diamonds 1000001");
		err("mine diamonds 5 extra");
		err("mine dia$monds");
		err("mine diamonds ١٢");
	}

	@Test
	void wood() {
		assertEquals(CommandParser.DEFAULT_WOOD_COUNT, ok("wood").count());
		assertEquals(12, ok("wood 12").count());
		assertEquals(BotCommand.Type.WOOD, ok("logs 3").type());
		err("wood x");
		err("wood 1 2");
	}

	@Test
	void simpleCommands() {
		assertEquals(BotCommand.Type.STOP, ok("stop").type());
		assertEquals(BotCommand.Type.STOP, ok("STOP").type());
		assertEquals(BotCommand.Type.STATUS, ok("status").type());
		assertEquals(BotCommand.Type.SETHOME, ok("sethome").type());
		assertEquals(BotCommand.Type.HOME, ok("home").type());
		assertEquals(BotCommand.Type.DEPOSIT, ok("deposit").type());
		assertEquals(BotCommand.Type.COME, ok("come").type());
		assertEquals(BotCommand.Type.HELP, ok("help").type());
		assertEquals(BotCommand.Type.HUD, ok("hud").type());
		assertEquals(BotCommand.Type.PAUSE, ok("pause").type());
		assertEquals(BotCommand.Type.RESUME, ok("resume").type());
		err("stop now");
	}

	@Test
	void follow() {
		BotCommand c = ok("follow Steve_1");
		assertEquals(BotCommand.Type.FOLLOW, c.type());
		assertEquals("Steve_1", c.target());
		err("follow");
		err("follow a b");
		err("follow this-name-is-way-too-long");
	}

	@Test
	void unknownAndEmpty() {
		assertTrue(err("dance").contains("unknown command"));
		err("");
		err("   ");
		err(null);
	}

	@Test
	void describeRoundTrips() {
		BotCommand c = ok("mine diamonds 7");
		assertEquals("mine diamonds 7", c.describe());
		assertEquals(c, ok(c.describe()));
		assertEquals("wood 4", ok("wood 4").describe());
		assertEquals("follow Alex", ok("follow Alex").describe());
	}
}
