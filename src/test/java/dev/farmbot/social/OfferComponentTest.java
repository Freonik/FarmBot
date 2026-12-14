package dev.farmbot.social;

import dev.farmbot.logic.AcceptGate;
import dev.farmbot.logic.OfferMatcher;
import dev.farmbot.logic.OfferRace;
import dev.farmbot.logic.OutgoingGuard;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Real Component trees through the handler's extraction path ({@link OfferHandler#parts}). */
class OfferComponentTest {
	private static MutableComponent button(String label, String command) {
		return Component.literal(label).withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand(command)));
	}

	private static Component tradeButtons(String accept, String deny) {
		return Component.literal("[").append(button("Přijmout", accept)).append(" | ").append(button("Odmítnout", deny))
				.append("]");
	}

	private static OfferMatcher.Offer match(Component c) {
		return OfferMatcher.match(c.getString(), OfferHandler.parts(c));
	}

	@Test
	void inlineTpa() {
		Component c = Component.literal("Freonik").append(" ti poslal žádost o teleport! ")
				.append(button("[✔]", "/tpaccept Freonik")).append(" ").append(button("[✘]", "/tpdeny Freonik"));
		var o = match(c);
		assertNotNull(o);
		assertEquals(OfferMatcher.Type.TPA, o.type());
		assertTrue(o.fromOwner());
		assertEquals("tpaccept Freonik", o.acceptCommand());
	}

	@Test
	void inlineTradeWithBareAccept() {
		Component c = Component.literal("Obchodování » Hráč Freonik chce s vámi obchodovat. ")
				.append(tradeButtons("/trade accept", "/trade deny"));
		var o = match(c);
		assertEquals(OfferMatcher.Type.TRADE, o.type());
		assertEquals("trade accept", o.acceptCommand());
		assertEquals("trade accept Freonik", OutgoingGuard.withOwnerName(o.acceptCommand()));
	}

	@Test
	void followUpTradeAndTpa() {
		Component trade = Component.literal("Obchodování » Hráč Freonik chce s vámi obchodovat.");
		var o = match(trade);
		assertTrue(o.fromOwner());
		assertNull(o.acceptCommand(), "buttons come in the next message");
		var buttons = OfferHandler.parts(tradeButtons("/trade accept", "/trade deny"));
		assertNull(OfferMatcher.match(tradeButtons("/trade accept", "/trade deny").getString(), buttons));
		assertEquals("trade accept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, buttons, true));
		var tpaButtons = OfferHandler.parts(button("[✔]", "/tpaccept").append(" ").append(button("[✘]", "/tpdeny")));
		assertEquals("tpaccept Freonik", OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA, tpaButtons, true));
	}

	@Test
	void followUpRejections() {
		// deny only clickable
		var denyOnly = OfferHandler.parts(Component.literal("[Přijmout | ").append(button("Odmítnout", "/trade accept")).append("]"));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, denyOnly, true));
		// impostor and token
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				OfferHandler.parts(tradeButtons("/trade accept Mallory", "/trade deny Mallory")), true));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE,
				OfferHandler.parts(tradeButtons("/trade accept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc", "/trade deny")), true));
		// type mismatch
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TPA, OfferHandler.parts(tradeButtons("/trade accept", "/trade deny")), true));
		// namedAccept off: a bare follow-up is not used
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, OfferHandler.parts(tradeButtons("/trade accept", "/trade deny")), false));
		// chatty message with a bare accept
		var chatty = OfferHandler.parts(Component.literal("Klikni pro odměnu: ").append(button("[Přijmout]", "/trade accept")));
		assertNull(OfferMatcher.findFollowUpAccept(OfferMatcher.Type.TRADE, chatty, true));
	}

	@Test
	void inheritedClickEventsAreSeen() {
		Component parent = Component.literal("").withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand("/tpaccept Freonik")))
				.append(Component.literal("[✔]"));
		List<OfferMatcher.Part> parts = OfferHandler.parts(parent);
		assertEquals("tpaccept Freonik", OfferMatcher.findAccept(parts));
	}

	@Test
	void raceFreonikThenMallory() {
		OfferRace race = new OfferRace();
		var fre = match(Component.literal("Freonik").append(" ti poslal žádost o teleport! ").append(button("[✔]", "/tpaccept")));
		long seq = race.record(fre.type(), fre.fromOwner());
		var mal = match(Component.literal("Mallory").append(" ti poslal žádost o teleport! ").append(button("[✔]", "/tpaccept")));
		assertFalse(mal.fromOwner());
		race.record(mal.type(), mal.fromOwner());
		var a = new AcceptGate.PendingAccept(fre.type(), OutgoingGuard.withOwnerName(fre.acceptCommand()), seq, 0);
		assertEquals(AcceptGate.Verdict.DROP_RACE, AcceptGate.check(a, 100, race, true));
	}
}
