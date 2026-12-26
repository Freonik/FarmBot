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
		assertEquals(RaidCommandParser.Kind.SET_SPOT_AT, RaidCommandParser.parse(CommandHandler.normalize("setraidspot 1,2,3")).kind());
	}
}
