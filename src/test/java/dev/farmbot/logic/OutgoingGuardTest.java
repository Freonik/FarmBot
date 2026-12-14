package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutgoingGuardTest {
	private static boolean ok(String cmd) {
		return OutgoingGuard.checkCommand(cmd).allowed();
	}

	@Test
	void publicChatNeverAllowed() {
		assertFalse(OutgoingGuard.checkChat("hello").allowed());
		assertFalse(OutgoingGuard.checkChat("").allowed());
		assertFalse(OutgoingGuard.checkChat(null).allowed());
	}

	@Test
	void repliesOnlyToOwnerViaMsg() {
		assertTrue(ok("msg Freonik Done: mine diamonds 3"));
		assertTrue(ok("/msg Freonik hi"));
		assertFalse(ok("msg freonik hi"), "exact name only");
		assertFalse(ok("msg Mallory hi"));
		assertFalse(ok("msg Freonik"));
		assertFalse(ok("msg Freonik  "));
		assertFalse(ok("tell Freonik hi"));
		assertFalse(ok("w Freonik hi"));
		assertFalse(ok("msg @a hi"));
		assertFalse(ok("msg Freonik hi\nsay pwned"));
		assertFalse(ok("msg Freonik §chi"));
	}

	@Test
	void acceptCommands() {
		assertTrue(ok("tpaccept"));
		assertTrue(ok("/tpaccept Freonik"));
		assertTrue(ok("tpyes"));
		assertTrue(ok("essentials:tpaccept Freonik"));
		assertTrue(ok("trade accept"));
		assertTrue(ok("trade accept Freonik"));
		assertTrue(ok("obchod prijmout Freonik"));
		assertTrue(ok("trade accept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc"));
		assertTrue(ok("tpaccept a1b2c3d4e5f6a7b8c9d0"));
	}

	@Test
	void everythingElseRefused() {
		for (String c : new String[] {
				"tpdeny", "tpaccept Mallory", "tpaccept Mallory123", "tpaccept 12345", "trade deny", "trade accept Mallory",
				"trade Freonik", "trade", "tpa Freonik", "tpahere Freonik", "say hi", "me waves", "pay Freonik 100",
				"tpaccept Freonik deny", "trade accept no", "home", "spawn", "op Mallory", "give Freonik diamond",
				"tpaccept Freonik;say hi", "tpaccept Freonik && say", "tpaccept  Freonik", "", "/", "kill",
				"trade accept " + "x".repeat(120), "obchod odmitnout", "tpaccept Freonik extra-arg-xx" + "!" }) {
			assertFalse(ok(c), c);
		}
		assertFalse(ok(null));
	}

	@Test
	void tokens() {
		assertTrue(OutgoingGuard.isToken("3f2b8c1e-1a2b-4c3d-9e8f-123456789abc"));
		assertTrue(OutgoingGuard.isToken("abcdefgh12345678x"));
		assertFalse(OutgoingGuard.isToken("Mallory_1234"), "a possible player name");
		assertFalse(OutgoingGuard.isToken("1234567890123456"), "16 chars could be a name");
	}
}
