package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static dev.farmbot.logic.ChatTrust.Source.*;
import static dev.farmbot.logic.InboundMessage.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class ChatTrustTest {
	@Test
	void signedPlayerChatAlwaysTrusted() {
		assertTrue(ChatTrust.accept(SIGNED_PLAYER_CHAT, PUBLIC, false, false));
		assertTrue(ChatTrust.accept(SIGNED_PLAYER_CHAT, WHISPER, false, false));
	}

	@Test
	void unsignedAndTextOnlyWithOptIn() {
		for (ChatTrust.Source s : new ChatTrust.Source[] {UNSIGNED_PLAYER_CHAT, UNVERIFIED_TEXT}) {
			for (InboundMessage.Kind k : new InboundMessage.Kind[] {PUBLIC, WHISPER}) {
				assertFalse(ChatTrust.accept(s, k, false, true), s + " " + k);
				assertTrue(ChatTrust.accept(s, k, true, false), s + " " + k);
			}
		}
	}

	@Test
	void consoleOnlyFromServerTextAndWithAllowConsole() {
		assertTrue(ChatTrust.accept(UNVERIFIED_TEXT, CONSOLE, false, true));
		assertFalse(ChatTrust.accept(UNVERIFIED_TEXT, CONSOLE, true, false));
		assertFalse(ChatTrust.accept(SIGNED_PLAYER_CHAT, CONSOLE, true, true), "a player cannot be the console");
		for (ChatTrust.Source s : ChatTrust.Source.values()) {
			assertFalse(ChatTrust.accept(s, CONSOLE_PUBLIC, true, true), "public [Server] lines never");
		}
	}
}
