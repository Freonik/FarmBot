package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Accept buttons that arrive in a separate follow-up message ("[Přijmout | Odmítnout]"). */
class OfferFollowUpTest {
	private static OfferMatcher.Part run(String text, String cmd) {
		return new OfferMatcher.Part(text, "run_command", cmd);
	}

	private static OfferMatcher.Part plain(String text) {
		return new OfferMatcher.Part(text, null, null);
	}

	/** "[Přijmout | Odmítnout]" as the server sends it: brackets and separator plain, both labels clickable. */
	private static List<OfferMatcher.Part> tradeButtons(String accept, String deny) {
		return List.of(plain("["), run("Přijmout", accept), plain(" | "), run("Odmítnout", deny), plain("]"));
	}

	@Test
	void bareTradeFollowUpIsSentNamed() {
		assertEquals("trade accept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				tradeButtons("/trade accept", "/trade deny"), true));
	}

	@Test
	void namedTradeFollowUp() {
		assertEquals("trade accept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				tradeButtons("/trade accept Freonik", "/trade deny Freonik"), true));
		assertEquals("trade accept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				tradeButtons("/trade accept Freonik", "/trade deny Freonik"), false), "a named accept needs no rewrite");
	}

	@Test
	void bareTpaFollowUpIsSentNamed() {
		var parts = List.of(run("[✔]", "/tpaccept"), plain(" "), run("[✘]", "/tpdeny"));
		assertEquals("tpaccept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA, parts, true));
	}

	@Test
	void bareFollowUpNeedsNamedAccept() {
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, tradeButtons("/trade accept", "/trade deny"), false));
	}

	@Test
	void denyButtonNeverChosen() {
		// only the deny button is clickable
		var denyOnly = List.of(plain("[Přijmout | "), run("Odmítnout", "/trade deny"), plain("]"));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, denyOnly, true));
		// a deny-labelled button whose command looks like an accept is not used either
		var mislabelled = List.of(plain("[Přijmout | "), run("Odmítnout", "/trade accept"), plain("]"));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, mislabelled, true));
		assertNull(OfferMatcher.findAccept(mislabelled));
		var tpaMislabelled = List.of(plain("[✔] "), run("[✘]", "/tpaccept"));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA, tpaMislabelled, true));
	}

	@Test
	void impostorAndTokenFollowUpsRejected() {
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				tradeButtons("/trade accept Mallory", "/trade deny Mallory"), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				tradeButtons("/trade accept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc", "/trade deny"), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA,
				List.of(run("[✔]", "/tpaccept Mallory"), plain(" "), run("[✘]", "/tpdeny")), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA,
				List.of(run("[✔]", "/tpaccept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc")), true));
	}

	@Test
	void followUpMustMatchPendingType() {
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA, tradeButtons("/trade accept", "/trade deny"), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, List.of(run("[✔]", "/tpaccept")), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, List.of(run("[✔]", "/tpaccept Freonik")), true));
		assertNull(OfferMatcher.findFollowUpAccept(null, tradeButtons("/trade accept", "/trade deny"), true));
	}

	@Test
	void bareFollowUpOnlyFromButtonsOnlyMessage() {
		var chatty = List.of(plain("Klikni pro odměnu: "), run("[Přijmout]", "/trade accept"));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, chatty, true));
		// a named accept from such a message is still taken (unchanged behaviour)
		var chattyNamed = List.of(plain("Klikni: "), run("[Přijmout]", "/trade accept Freonik"));
		assertEquals("trade accept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, chattyNamed, true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, List.of(), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, null, true));
	}

	@Test
	void buttonsOnlyVariants() {
		assertTrue(OfferMatcher.buttonsOnly(List.of(plain("[Přijmout | Odmítnout]"))));
		assertTrue(OfferMatcher.buttonsOnly(List.of(plain("[✔] [✘]"))));
		assertTrue(OfferMatcher.buttonsOnly(List.of(plain("§a[Přijmout]§r §c[Odmítnout]"))));
		assertTrue(OfferMatcher.buttonsOnly(List.of(plain("[✔️] [✘]"))));
		assertFalse(OfferMatcher.buttonsOnly(List.of(plain("[Přijmout] Mallory"))));
		assertFalse(OfferMatcher.buttonsOnly(List.of(plain("[ ]"))));
	}

	@Test
	void commandTypes() {
		assertEquals(OfferMatcher.Type.TRADE, OfferMatcher.commandType("trade accept"));
		assertEquals(OfferMatcher.Type.TRADE, OfferMatcher.commandType("/trade accept Freonik"));
		assertEquals(OfferMatcher.Type.TRADE, OfferMatcher.commandType("plugin:tradeaccept"));
		assertEquals(OfferMatcher.Type.TRADE, OfferMatcher.commandType("obchod prijmout"));
		assertEquals(OfferMatcher.Type.TPA, OfferMatcher.commandType("tpaccept"));
		assertEquals(OfferMatcher.Type.TPA, OfferMatcher.commandType("essentials:tpyes Freonik"));
		assertEquals(OfferMatcher.Type.TPA, OfferMatcher.commandType("tpa accept"));
		assertNull(OfferMatcher.commandType("pay Mallory 1"));
		assertNull(OfferMatcher.commandType(null));
	}

	@Test
	void bareAcceptDetection() {
		assertTrue(OutgoingGuard.isBareAccept("trade accept"));
		assertTrue(OutgoingGuard.isBareAccept("/tpaccept"));
		assertTrue(OutgoingGuard.isBareAccept("essentials:tpaccept"));
		assertFalse(OutgoingGuard.isBareAccept("trade accept Freonik"));
		assertFalse(OutgoingGuard.isBareAccept("tpaccept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc"));
		assertEquals("trade accept Freonik", OutgoingGuard.withOwnerName("trade accept"));
		assertEquals("tpaccept Freonik", OutgoingGuard.withOwnerName("/tpaccept"));
		assertEquals("trade accept Freonik", OutgoingGuard.withOwnerName("trade accept Freonik"));
	}

	@Test
	void followUpAcceptKeepsRaceCheck() {
		OfferRace race = new OfferRace();
		long ownerSeq = race.record(OfferMatcher.Type.TRADE, true);
		String cmd = OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, tradeButtons("/trade accept", "/trade deny"), true);
		var a = new AcceptGate.PendingAccept(OfferMatcher.Type.TRADE, cmd, ownerSeq, 1_000);
		assertEquals(AcceptGate.Verdict.SEND, AcceptGate.check(a, 1_500, race, true));
		race.record(OfferMatcher.Type.TPA, false); // other type: no race
		assertEquals(AcceptGate.Verdict.SEND, AcceptGate.check(a, 1_500, race, true));
		race.record(OfferMatcher.Type.TRADE, false); // Mallory's trade request after Freonik's
		assertEquals(AcceptGate.Verdict.DROP_RACE, AcceptGate.check(a, 1_500, race, true));
	}

	@Test
	void sameLineDenyNotChosen() {
		String line = "Obchodování » Hráč Freonik chce s vámi obchodovat. [Přijmout | Odmítnout]";
		var parts = List.of(plain("Obchodování » Hráč Freonik chce s vámi obchodovat. "), plain("["),
				run("Přijmout", "/trade accept"), plain(" | "), run("Odmítnout", "/trade deny"), plain("]"));
		var o = OfferMatcher.match(line, parts);
		assertTrue(o.fromOwner());
		assertEquals("trade accept", o.acceptCommand());
		assertEquals("trade accept Freonik", OutgoingGuard.withOwnerName(o.acceptCommand()));
	}
}
