package dev.farmbot.breeze;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BreezeEventsTest {
	@Test
	void prefixedAndSingleLine() {
		for (BreezeEvents.Type t : BreezeEvents.Type.values()) {
			assertTrue(t.name().startsWith("BREEZE_"));
		}
		assertEquals("FARMBOT_EVENT BREEZE_DONE rods=3", BreezeEvents.format(BreezeEvents.Type.BREEZE_DONE, " rods=3\n"));
		assertEquals("FARMBOT_EVENT BREEZE_EDGE", BreezeEvents.format(BreezeEvents.Type.BREEZE_EDGE, null));
	}
}
