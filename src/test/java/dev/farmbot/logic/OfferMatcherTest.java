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
		String pre = "Obchodování » Hráč ";
		var o2 = OfferMatcher.match(pre + "Freonik2 chce s vámi obchodovat.", List.of(plain(pre + "Freonik2 chce s vámi obchodovat.")));
		assertFalse(o2.fromOwner());
		var o3 = OfferMatcher.match(pre + "XFreonik chce s vámi obchodovat", List.of(plain(pre + "XFreonik chce s vámi obchodovat")));
		assertFalse(o3.fromOwner());
	}

	@Test
	void playerChatCannotPose() {
		assertNull(OfferMatcher.match("<Mallory> Freonik ti poslal žádost o teleport!", List.of(run("[✔]", "/tpaccept"))));
		assertNull(OfferMatcher.match("Mallory: Freonik has requested to teleport to you", List.of()));
	}

	@Test
	void dangerousClickCommandsRefused() {
		var parts = List.of(run("Přijmout", "/pay Mallory 1000"), run("[✔]", "/tpaccept Mallory"));
		String line = "Obchodování » Hráč Freonik chce s vámi obchodovat.";
		var withName = new java.util.ArrayList<>(parts);
		withName.add(0, plain(line));
		var o = OfferMatcher.match(line, withName);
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

	@Test
	void freeFormPrefixNoLongerMatches() {
		var parts = List.of(plain("Mallory » Freonik ti poslal žádost o teleport!"), run("[✔]", "/tpaccept"));
		assertNull(OfferMatcher.match("Mallory » Freonik ti poslal žádost o teleport!", parts));
		assertNull(OfferMatcher.match("[Discord] Mallory: Freonik has requested to teleport to you", List.of()));
		assertNull(OfferMatcher.match("Freonik ti poslal žádost o teleport! haha jk", List.of()), "trailing free text");
	}

	@Test
	void nameMustBeOneRunWithoutCodesAndExactCase() {
		String line = "Freonik ti poslal žádost o teleport! [✔]";
		var split = List.of(plain("Fre"), plain("onik ti poslal žádost o teleport! "), run("[✔]", "/tpaccept Freonik"));
		assertFalse(OfferMatcher.match(line, split).fromOwner(), "name assembled from two style runs");
		var coded = List.of(plain("Fre§aonik ti poslal žádost o teleport! "), run("[✔]", "/tpaccept Freonik"));
		assertFalse(OfferMatcher.match("Fre§aonik ti poslal žádost o teleport! [✔]", coded).fromOwner());
		var colored = List.of(plain("§eFreonik§r ti poslal žádost o teleport! "), run("[✔]", "/tpaccept Freonik"));
		assertTrue(OfferMatcher.match(line, colored).fromOwner(), "colour codes around the name are fine");
		var lower = List.of(plain("freonik ti poslal žádost o teleport! "), run("[✔]", "/tpaccept"));
		assertFalse(OfferMatcher.match("freonik ti poslal žádost o teleport! [✔]", lower).fromOwner(), "exact case");
	}

	@Test
	void followUpOnlyNamedAccept() {
		assertNull(OfferMatcher.findNamedAccept(List.of(run("[Přijmout]", "/trade accept"))));
		assertNull(OfferMatcher.findNamedAccept(List.of(run("[Přijmout]", "/trade accept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc"))));
		assertEquals("trade accept Freonik", OfferMatcher.findNamedAccept(List.of(run("[Přijmout]", "/trade accept Freonik"))));
	}

	@Test
	void acceptTypes() {
		assertEquals("tpa", OutgoingGuard.acceptType("/tpaccept"));
		assertEquals("tpa", OutgoingGuard.acceptType("essentials:tpyes"));
		assertEquals("trade", OutgoingGuard.acceptType("trade accept"));
		assertEquals("trade", OutgoingGuard.acceptType("obchod prijmout"));
		assertTrue(OutgoingGuard.isBare("tpaccept"));
		assertFalse(OutgoingGuard.isBare("tpaccept Freonik"));
		assertFalse(OutgoingGuard.isBare("tpdeny"));
	}
}
