package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OfferMatcherTest {
	private static OfferMatcher.Part run(String text, String cmd) {
		return new OfferMatcher.Part(text, "run_command", cmd);
	}

	private static OfferMatcher.Part plain(String text) {
		return new OfferMatcher.Part(text, null, null);
	}

	@Test
	void czechTrade() {
		var parts = List.of(plain("Obchodování » Hráč Freonik chce s vámi obchodovat. "),
				plain("["), run("Přijmout", "/trade accept Freonik"), plain(" | "), run("Odmítnout", "/trade deny Freonik"), plain("]"));
		var o = OfferMatcher.match("Obchodování » Hráč Freonik chce s vámi obchodovat. [Přijmout | Odmítnout]", parts);
		assertNotNull(o);
		assertEquals(OfferMatcher.Type.TRADE, o.type());
		assertTrue(o.fromOwner());
		assertEquals("trade accept Freonik", o.acceptCommand());
	}

	@Test
	void czechTpa() {
		var parts = List.of(plain("Freonik ti poslal žádost o teleport! "), run("[✔]", "/tpaccept"), plain(" "), run("[✘]", "/tpdeny"));
		var o = OfferMatcher.match("Freonik ti poslal žádost o teleport! [✔] [✘]", parts);
		assertEquals(OfferMatcher.Type.TPA, o.type());
		assertEquals("tpaccept", o.acceptCommand());
	}

	@Test
	void essentialsEnglish() {
		assertEquals(OfferMatcher.Type.TPA, OfferMatcher.match("Freonik has requested to teleport to you.", List.of()).type());
		assertEquals(OfferMatcher.Type.TPA, OfferMatcher.match("Freonik has requested that you teleport to them.", List.of()).type());
		assertNull(OfferMatcher.match("Freonik has requested to teleport to you.", List.of()).acceptCommand());
	}

	@Test
	void otherPlayerNeverAccepted() {
		var parts = List.of(run("[✔]", "/tpaccept"));
		var o = OfferMatcher.match("Mallory ti poslal žádost o teleport! [✔]", parts);
		assertNotNull(o);
		assertFalse(o.fromOwner());
		assertNull(o.acceptCommand());
		assertFalse(OfferMatcher.match("Hráč Freonik2 chce s vámi obchodovat.", List.of()).fromOwner());
		assertNull(OfferMatcher.match("Hráč XFreonik chce s vámi obchodovat", List.of()) == null ? null
				: (OfferMatcher.match("Hráč XFreonik chce s vámi obchodovat", List.of()).fromOwner() ? "bad" : null));
	}

	@Test
	void playerChatCannotPose() {
		assertNull(OfferMatcher.match("<Mallory> Freonik ti poslal žádost o teleport!", List.of(run("[✔]", "/tpaccept"))));
		assertNull(OfferMatcher.match("Mallory: Freonik has requested to teleport to you", List.of()));
	}

	@Test
	void dangerousClickCommandsRefused() {
		var parts = List.of(run("Přijmout", "/pay Mallory 1000"), run("[✔]", "/tpaccept Mallory"));
		var o = OfferMatcher.match("Hráč Freonik chce s vámi obchodovat.", parts);
		assertTrue(o.fromOwner());
		assertNull(o.acceptCommand());
	}

	@Test
	void fallbackToSingleGuardApprovedCommand() {
		var parts = List.of(run("klikni sem", "/tpaccept Freonik"), run("ne", "/tpdeny"));
		assertEquals("tpaccept Freonik", OfferMatcher.findAccept(parts));
	}

	@Test
	void notAnOffer() {
		assertNull(OfferMatcher.match("Freonik joined the game", List.of()));
	}
}
