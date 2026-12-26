package dev.farmbot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.farmbot.raid.RaidCommandParser;
import org.junit.jupiter.api.Test;

class CommandNormalizeTest {
	@Test
	void commasAreSeparators() {
		String l = CommandHandler.normalize("setraidspot 381427.7, 62, -1232582.3");
		var p = RaidCommandParser.parse(l);
		assertEquals(RaidCommandParser.Kind.SET_SPOT_AT, p.kind());
		assertEquals(381427, p.x());
		assertEquals(62, p.y());
		assertEquals(-1232583, p.z());
		var k = RaidCommandParser.parse(CommandHandler.normalize("setraidkill 381425 63,50 1232582"));
		assertEquals(RaidCommandParser.Kind.SET_KILL_AT, k.kind());
		assertEquals(63, k.y());
		var m = RaidCommandParser.parse(CommandHandler.normalize("setraidspot 381425,7, 63,5, -2,5"));
		assertEquals(381425, m.x());
		assertEquals(63, m.y());
		assertEquals(-3, m.z());
	}
}
