package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatSanitizerTest {
	@Test
	void removesIllegalCharacters() {
		assertEquals("a b &cred", ChatSanitizer.sanitize("a\nb §cred"));
		assertEquals("x y", ChatSanitizer.sanitize("x\u0007\u007f y"));
		assertEquals("", ChatSanitizer.sanitize(null));
	}

	@Test
	void splitsAtSpaces() {
		String s = "aaaa bbbb cccc dddd";
		List<String> parts = ChatSanitizer.split(s, 10);
		assertEquals(List.of("aaaa bbbb", "cccc dddd"), parts);
		for (String p : parts) {
			assertTrue(p.length() <= 10);
		}
	}

	@Test
	void splitsLongWords() {
		List<String> parts = ChatSanitizer.split("x".repeat(25), 10);
		assertEquals(3, parts.size());
		assertEquals(25, String.join("", parts).length());
	}

	@Test
	void shortStaysWhole() {
		assertEquals(List.of("hello"), ChatSanitizer.split("hello", 200));
		assertEquals(List.of(), ChatSanitizer.split("   ", 200));
	}
}
