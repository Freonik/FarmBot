package dev.farmbot.breeze;

import dev.farmbot.breeze.BreezeCommandParser.Kind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BreezeCommandParserTest {
	@Test
	void notOurs() {
		assertNull(BreezeCommandParser.parse("mine diamonds 5"));
		assertNull(BreezeCommandParser.parse(""));
		assertNull(BreezeCommandParser.parse(null));
		assertNull(BreezeCommandParser.parse("breezy"));
	}

	@Test
	void breezeCount() {
		var p = BreezeCommandParser.parse("breeze");
		assertEquals(Kind.START, p.kind());
		assertEquals(16, p.count());
		assertEquals(40, BreezeCommandParser.parse("  BREEZE   40 ").count());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("breeze 0").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("breeze -3").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("breeze lots").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("breeze 3 4").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("breeze 99999").kind());
		assertEquals(BreezeCommandParser.MAX_RODS, BreezeCommandParser.parse("breeze " + BreezeCommandParser.MAX_RODS).count());
	}

	@Test
	void setBreeze() {
		assertEquals(Kind.SET_HERE, BreezeCommandParser.parse("setbreeze").kind());
		var p = BreezeCommandParser.parse("setbreeze -120 -20 +45");
		assertEquals(Kind.SET_AT, p.kind());
		assertEquals(-120, p.x());
		assertEquals(-20, p.y());
		assertEquals(45, p.z());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("setbreeze 1 2").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("setbreeze 1 2 x").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("setbreeze 1 5000 2").kind());
		assertEquals(Kind.ERROR, BreezeCommandParser.parse("setbreeze - 1 2").kind());
	}

	@Test
	void verb() {
		assertEquals("status", BreezeCommandParser.verb(" Status x"));
		assertEquals("", BreezeCommandParser.verb("  "));
	}
}
