package dev.farmbot.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MineYRangeTest {
	@Test
	void parsesRange() {
		BotCommand c = CommandParser.parse("mine netherite 10 y10-20").command();
		assertEquals(BotCommand.Type.MINE, c.type());
		assertEquals(10, c.count());
		assertTrue(c.hasYRange());
		assertEquals(10, c.minY());
		assertEquals(20, c.maxY());
		BotCommand d = CommandParser.parse("mine diamonds y-60..-50 strip 5").command();
		assertEquals(-60, d.minY());
		assertEquals(-50, d.maxY());
		assertEquals("strip", d.mode());
		assertEquals(5, d.count());
		assertEquals(20, CommandParser.parse("mine debris y20-10").command().maxY());
	}

	@Test
	void noRangeAndErrors() {
		assertFalse(CommandParser.parse("mine diamonds 5").command().hasYRange());
		assertNull(CommandParser.parse("mine diamonds yabc").command());
		assertNull(CommandParser.parse("mine diamonds y1-9999").command());
	}
}
