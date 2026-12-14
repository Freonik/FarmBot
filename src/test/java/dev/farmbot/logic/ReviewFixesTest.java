package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewFixesTest {
	@Test
	void namedAcceptRewrite() {
		assertEquals("tpaccept Freonik", OutgoingGuard.withOwnerName("tpaccept"));
		assertEquals("tpyes Freonik", OutgoingGuard.withOwnerName("/tpyes"));
		assertEquals("trade accept Freonik", OutgoingGuard.withOwnerName("trade accept"));
		assertEquals("essentials:tpaccept Freonik", OutgoingGuard.withOwnerName("essentials:tpaccept"));
		assertEquals("tpaccept Freonik", OutgoingGuard.withOwnerName("tpaccept Freonik"));
		assertEquals("trade accept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc",
				OutgoingGuard.withOwnerName("trade accept 3f2b8c1e-1a2b-4c3d-9e8f-123456789abc"));
		assertTrue(OutgoingGuard.checkCommand(OutgoingGuard.withOwnerName("tpaccept")).allowed());
		assertTrue(OutgoingGuard.namesOwner("tpaccept Freonik"));
		assertFalse(OutgoingGuard.namesOwner("tpaccept"));
		assertFalse(OutgoingGuard.namesOwner("Freonik"), "the verb itself is not an argument");
	}

	@Test
	void raceAgainstLaterRequest() {
		OfferRace race = new OfferRace();
		long owner = race.record(OfferMatcher.Type.TPA, true);
		assertFalse(race.raced(OfferMatcher.Type.TPA, owner));
		race.record(OfferMatcher.Type.TRADE, false);
		assertFalse(race.raced(OfferMatcher.Type.TPA, owner), "other type does not count");
		race.record(OfferMatcher.Type.TPA, false);
		assertTrue(race.raced(OfferMatcher.Type.TPA, owner));
		long newer = race.record(OfferMatcher.Type.TPA, true);
		assertFalse(race.raced(OfferMatcher.Type.TPA, newer), "a resent owner request is fine again");
	}

	@Test
	void acceptGate() {
		OfferRace race = new OfferRace();
		long seq = race.record(OfferMatcher.Type.TPA, true);
		var a = new AcceptGate.PendingAccept(OfferMatcher.Type.TPA, "tpaccept Freonik", seq, 1000);
		assertEquals(AcceptGate.Verdict.SEND, AcceptGate.check(a, 5000, race, true));
		assertEquals(AcceptGate.Verdict.DROP_STALE, AcceptGate.check(a, 11_001, race, true));
		assertEquals(AcceptGate.Verdict.DROP_OWNER_OFFLINE, AcceptGate.check(a, 5000, race, false));
		var bad = new AcceptGate.PendingAccept(OfferMatcher.Type.TPA, "tpaccept Mallory", seq, 1000);
		assertEquals(AcceptGate.Verdict.DROP_GUARD, AcceptGate.check(bad, 5000, race, true));
		race.record(OfferMatcher.Type.TPA, false);
		assertEquals(AcceptGate.Verdict.DROP_RACE, AcceptGate.check(a, 5000, race, true));
	}

	@Test
	void partnerCheck() {
		assertTrue(PartnerCheck.namesOwner("Obchod s hráčem Freonik"));
		assertTrue(PartnerCheck.namesOwner("§eFreonik"));
		assertFalse(PartnerCheck.namesOwner("Obchod s FreonikFan"));
		assertFalse(PartnerCheck.namesOwner("Fre§aonik"));
		assertFalse(PartnerCheck.namesOwner("freonik"));
		assertFalse(PartnerCheck.namesOwner(null));
		assertTrue(PartnerCheck.anyNamesOwner(List.of("Trade", "Freonik's offer")), "apostrophe ends the token");
		assertTrue(PartnerCheck.anyNamesOwner(List.of("Trade", "Freonik")));
		assertFalse(PartnerCheck.anyNamesOwner(List.of("Trade", "Mallory")));
	}

	@Test
	void baritoneThresholdMixedInventory() {
		var limits = new ToolPolicy.Limits(10, 5, 30);
		var tools = List.of(
				new ToolPolicy.Tool(0, "minecraft:netherite_pickaxe", 1500, 2031, true), // threshold 102, healthy
				new ToolPolicy.Tool(1, "minecraft:stone_pickaxe", 50, 131, false),
				new ToolPolicy.Tool(2, "minecraft:golden_pickaxe", 20, 32, false),
				new ToolPolicy.Tool(3, "minecraft:iron_axe", 12, 250, false), // retired (threshold 13)
				new ToolPolicy.Tool(4, "minecraft:bow", 5, 384, false), // not a breaking tool
				new ToolPolicy.Tool(5, "minecraft:elytra", 1, 432, false));
		int t = ToolPolicy.baritoneThreshold(tools, limits);
		assertEquals(12, t, "only the retired breaking tool matters");
		assertTrue(50 > t && 20 > t, "stone and gold pickaxes stay usable for Baritone");
		assertTrue(12 <= t, "the retired axe is skipped (remaining <= threshold)");
		assertEquals(10, ToolPolicy.baritoneThreshold(List.of(tools.get(0)), limits));
	}

	@Test
	void noSwordsWhenAsked() {
		var limits = new ToolPolicy.Limits(10, 5, 30);
		var tools = List.of(new ToolPolicy.Tool(0, "minecraft:diamond_sword", 1000, 1561, false),
				new ToolPolicy.Tool(1, "minecraft:stone_axe", 100, 131, false));
		assertEquals(0, ToolPolicy.chooseWeapon(tools, limits, true));
		assertEquals(1, ToolPolicy.chooseWeapon(tools, limits, false));
		assertEquals(-1, ToolPolicy.chooseWeapon(List.of(tools.get(0)), limits, false), "bare hands");
	}

	@Test
	void boxIndexing() {
		Box b = new Box(0, 60, 0, 2, 61, 3, "d");
		assertEquals(3L * 2 * 4, b.volume());
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (long i = 0; i < b.volume(); i++) {
			int[] c = b.at(i);
			assertTrue(b.contains(c[0], c[1], c[2]));
			assertTrue(seen.add(c[0] + "," + c[1] + "," + c[2]));
		}
		assertEquals(b.volume(), seen.size());
	}
}
