package dev.farmbot.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class CoordParseTest {
	@Test
	void wholeAndDecimal() {
		assertEquals(123L, CoordParse.block("123"));
		assertEquals(123L, CoordParse.block("123.32"));
		assertEquals(2312L, CoordParse.block("2312.213"));
		assertEquals(-5L, CoordParse.block("-5"));
		assertEquals(-1L, CoordParse.block("-0.5"));
		assertEquals(-124L, CoordParse.block("-123.22"));
		assertEquals(12L, CoordParse.block("12,7"));
		assertEquals(45L, CoordParse.block("+45"));
	}

	@Test
	void rejectsJunk() {
		for (String s : new String[] {"", "-", ".", "1.", ".5", "-.5", "1.2.3", "abc", "1e5", "~", "12a", "+", "+-1"}) {
			assertNull(CoordParse.block(s), s);
		}
	}
}
