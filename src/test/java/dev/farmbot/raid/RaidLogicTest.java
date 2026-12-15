package dev.farmbot.raid;

import dev.farmbot.raid.RaidLogic.Bar;
import dev.farmbot.raid.RaidLogic.Inputs;
import dev.farmbot.raid.RaidLogic.Omen;
import dev.farmbot.raid.RaidLogic.Phase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RaidLogicTest {
	/** Baseline: at the spot, quiet, no omen, 3 bottles. */
	private static Inputs in(boolean atSpot, Omen omen, Bar bar, int raiders, long ticks) {
		return new Inputs(atSpot, omen, bar, raiders, false, 3, ticks, 1200, 900, 100, false, false, false, false);
	}

	@Test
	void fullCycle() {
		assertEquals(Phase.TRAVEL, RaidLogic.next(Phase.TRAVEL, in(false, Omen.NONE, Bar.NONE, 0, 5)).next());
		assertEquals(Phase.SETTLE, RaidLogic.next(Phase.TRAVEL, in(true, Omen.NONE, Bar.NONE, 0, 5)).next());
		assertEquals(Phase.DRINK, RaidLogic.next(Phase.SETTLE, in(true, Omen.NONE, Bar.NONE, 0, 5)).next());
		var drank = RaidLogic.next(Phase.DRINK, in(true, Omen.BAD, Bar.NONE, 0, 30));
		assertEquals(Phase.TRIGGER, drank.next());
		assertEquals(RaidEvents.Type.RAID_DRINK, drank.event());
		assertEquals(Phase.ARMED, RaidLogic.next(Phase.TRIGGER, in(true, Omen.RAID, Bar.NONE, 0, 100)).next(), "Raid Omen: stop jumping");
		var started = RaidLogic.next(Phase.ARMED, in(true, Omen.NONE, Bar.ACTIVE, 0, 300));
		assertEquals(Phase.FIGHT, started.next());
		assertEquals(RaidEvents.Type.RAID_STARTED, started.event());
		var won = RaidLogic.next(Phase.FIGHT, in(true, Omen.NONE, Bar.VICTORY, 0, 2000));
		assertEquals(Phase.LOOT, won.next());
		assertEquals(RaidEvents.Type.RAID_WON, won.event());
		Inputs looted = new Inputs(true, Omen.NONE, Bar.NONE, 0, true, 2, 10, 1200, 900, 100, false, true, false, false);
		assertEquals(Phase.COOLDOWN, RaidLogic.next(Phase.LOOT, looted).next());
		Inputs full = new Inputs(true, Omen.NONE, Bar.NONE, 0, true, 2, 10, 1200, 900, 100, false, true, true, false);
		assertEquals(Phase.DEPOSIT, RaidLogic.next(Phase.LOOT, full).next());
		Inputs deposited = new Inputs(false, Omen.NONE, Bar.NONE, 0, true, 2, 10, 1200, 900, 100, false, true, true, true);
		assertEquals(Phase.TRAVEL, RaidLogic.next(Phase.DEPOSIT, deposited).next(), "walk back after depositing");
		assertEquals(Phase.COOLDOWN, RaidLogic.next(Phase.COOLDOWN, in(true, Omen.NONE, Bar.NONE, 0, 99)).next());
		assertEquals(Phase.SETTLE, RaidLogic.next(Phase.COOLDOWN, in(true, Omen.NONE, Bar.NONE, 0, 100)).next());
	}

	@Test
	void settleWaitsForQuietAndUsesAnExistingOmen() {
		assertEquals(Phase.SETTLE, RaidLogic.next(Phase.SETTLE, in(true, Omen.NONE, Bar.NONE, 2, 5)).next(), "raiders near: wait");
		assertEquals(Phase.SETTLE, RaidLogic.next(Phase.SETTLE, in(true, Omen.NONE, Bar.VICTORY, 0, 5)).next(), "old bar still shown");
		assertEquals(Phase.FIGHT, RaidLogic.next(Phase.SETTLE, in(true, Omen.NONE, Bar.ACTIVE, 3, 5)).next(), "a raid already here");
		assertEquals(Phase.TRIGGER, RaidLogic.next(Phase.SETTLE, in(true, Omen.BAD, Bar.NONE, 0, 5)).next(), "no bottle wasted");
		assertEquals(Phase.ARMED, RaidLogic.next(Phase.SETTLE, in(true, Omen.RAID, Bar.NONE, 0, 5)).next());
		assertEquals(Phase.TRAVEL, RaidLogic.next(Phase.SETTLE, in(false, Omen.NONE, Bar.NONE, 0, 5)).next());
		Inputs noBottles = new Inputs(true, Omen.NONE, Bar.NONE, 0, false, 0, 5, 1200, 900, 100, false, false, false, false);
		var done = RaidLogic.next(Phase.SETTLE, noBottles);
		assertEquals(Phase.DONE, done.next());
		assertTrue(done.reason().contains("no ominous bottles"));
	}

	@Test
	void triggerTimeoutAndFailures() {
		var t = RaidLogic.next(Phase.TRIGGER, in(true, Omen.BAD, Bar.NONE, 0, 1200));
		assertEquals(Phase.DONE, t.next());
		assertEquals(RaidEvents.Type.RAID_TRIGGER_TIMEOUT, t.event());
		assertEquals(Phase.TRIGGER, RaidLogic.next(Phase.TRIGGER, in(true, Omen.BAD, Bar.NONE, 0, 1199)).next());
		assertEquals(Phase.FIGHT, RaidLogic.next(Phase.TRIGGER, in(true, Omen.BAD, Bar.NONE, 4, 10)).next(), "raiders appeared");
		assertEquals(Phase.DONE, RaidLogic.next(Phase.TRIGGER, in(true, Omen.NONE, Bar.NONE, 0, 10)).next(), "omen gone, no raid");
		assertEquals(RaidEvents.Type.RAID_TRIGGER_TIMEOUT, RaidLogic.next(Phase.ARMED, in(true, Omen.NONE, Bar.NONE, 0, 900)).event());
		Inputs failed = new Inputs(true, Omen.NONE, Bar.NONE, 0, false, 3, 200, 1200, 900, 100, true, false, false, false);
		assertEquals(Phase.DONE, RaidLogic.next(Phase.DRINK, failed).next());
		assertEquals(Phase.DRINK, RaidLogic.next(Phase.DRINK, in(true, Omen.NONE, Bar.NONE, 0, 20)).next(), "still drinking");
	}

	@Test
	void fightEnds() {
		var lost = RaidLogic.next(Phase.FIGHT, in(true, Omen.NONE, Bar.DEFEAT, 3, 10));
		assertEquals(RaidEvents.Type.RAID_LOST, lost.event());
		assertEquals(Phase.FIGHT, RaidLogic.next(Phase.FIGHT, in(true, Omen.NONE, Bar.ACTIVE, 0, 5000)).next(), "between waves");
		assertEquals(Phase.FIGHT, RaidLogic.next(Phase.FIGHT, in(true, Omen.NONE, Bar.NONE, 0, 99)).next());
		var quietHero = RaidLogic.next(Phase.FIGHT, new Inputs(true, Omen.NONE, Bar.NONE, 0, true, 3, 100, 1200, 900, 100, false, false,
				false, false));
		assertEquals(RaidEvents.Type.RAID_WON, quietHero.event());
		assertEquals(RaidEvents.Type.RAID_LOST, RaidLogic.next(Phase.FIGHT, in(true, Omen.NONE, Bar.NONE, 0, 100)).event());
	}

	@Test
	void stopConditions() {
		assertNull(RaidLogic.stopReason(2, 3, 100, 0));
		assertNotNull(RaidLogic.stopReason(3, 3, 100, 0));
		assertNull(RaidLogic.stopReason(100, 0, 100, 0), "no limits: until the bottles run out");
		assertNotNull(RaidLogic.stopReason(0, 0, 1200 * 30, 1200 * 30));
		assertNull(RaidLogic.stopReason(0, 0, 1200 * 30 - 1, 1200 * 30));
	}

	@Test
	void raidBar() {
		assertEquals(Bar.NONE, RaidLogic.bar(List.of()));
		assertEquals(Bar.NONE, RaidLogic.bar(List.of("entity.minecraft.wither")));
		assertEquals(Bar.ACTIVE, RaidLogic.bar(List.of("event.minecraft.raid")));
		assertEquals(Bar.ACTIVE, RaidLogic.bar(List.of("event.minecraft.raid", "event.minecraft.raid.raiders_remaining")));
		assertEquals(Bar.VICTORY, RaidLogic.bar(List.of("event.minecraft.raid", "event.minecraft.raid.victory")));
		assertEquals(Bar.VICTORY, RaidLogic.bar(List.of("event.minecraft.raid.victory.full")));
		assertEquals(Bar.DEFEAT, RaidLogic.bar(List.of("event.minecraft.raid", "event.minecraft.raid.defeat")));
	}

	@Test
	void targetsRaidersOnly() {
		List<RaidLogic.Candidate> c = List.of(
				new RaidLogic.Candidate(1, RaidLogic.Kind.VILLAGER, false, false, true, 1),
				new RaidLogic.Candidate(2, RaidLogic.Kind.GOLEM, false, false, true, 2),
				new RaidLogic.Candidate(3, RaidLogic.Kind.PLAYER, false, false, true, 3),
				new RaidLogic.Candidate(4, RaidLogic.Kind.RAIDER, true, false, true, 4),
				new RaidLogic.Candidate(5, RaidLogic.Kind.RAIDER, false, false, false, 5),
				new RaidLogic.Candidate(6, RaidLogic.Kind.VEX, false, false, true, 9),
				new RaidLogic.Candidate(7, RaidLogic.Kind.RAIDER, false, false, true, 8),
				new RaidLogic.Candidate(8, RaidLogic.Kind.OTHER, false, false, true, 0.5));
		assertEquals(7, RaidLogic.target(c), "nearest raider in reach; named (4) and out of reach (5) skipped");
		assertEquals(6, RaidLogic.target(List.of(c.get(5), c.get(0))));
		assertEquals(-1, RaidLogic.target(List.of(c.get(0), c.get(1), c.get(2), c.get(7))));
		assertFalse(RaidLogic.attackable(new RaidLogic.Candidate(9, RaidLogic.Kind.RAIDER, false, true, true, 1)), "tamed/owned");
	}

	@Test
	void bottleChoice() {
		List<RaidLogic.Bottle> b = List.of(new RaidLogic.Bottle(3, 4), new RaidLogic.Bottle(7, 1), new RaidLogic.Bottle(9, 2));
		assertEquals(7, RaidLogic.chooseBottle(b, 0), "lowest level by default");
		assertEquals(9, RaidLogic.chooseBottle(b, 2), "preferred level");
		assertEquals(7, RaidLogic.chooseBottle(b, 5), "preferred missing: lowest");
		assertEquals(-1, RaidLogic.chooseBottle(List.of(), 0));
	}

	@Test
	void wavesDepositAndLoot() {
		var w = new RaidLogic.WaveCounter();
		assertTrue(w.update(3, 100));
		assertFalse(w.update(2, 110));
		assertFalse(w.update(0, 120));
		assertFalse(w.update(1, 150), "only 40 ticks without raiders");
		assertFalse(w.update(0, 160));
		assertTrue(w.update(5, 250));
		assertEquals(2, w.waves());
		assertTrue(RaidLogic.needDeposit(29, 36, 80));
		assertFalse(RaidLogic.needDeposit(28, 36, 80));
		assertTrue(RaidLogic.wantedLoot("minecraft:emerald", false));
		assertTrue(RaidLogic.wantedLoot("minecraft:totem_of_undying", false));
		assertTrue(RaidLogic.wantedLoot("minecraft:saddle", false));
		assertTrue(RaidLogic.wantedLoot("minecraft:ominous_bottle", false));
		assertFalse(RaidLogic.wantedLoot("minecraft:crossbow", false));
		assertTrue(RaidLogic.wantedLoot("minecraft:crossbow", true));
		assertFalse(RaidLogic.wantedLoot("minecraft:arrow", true));
	}

	@Test
	void parserAndConfig() {
		assertEquals(RaidCommandParser.Kind.RAID, RaidCommandParser.parse("raid").kind());
		assertEquals(5, RaidCommandParser.parse("raid 5").raids());
		assertEquals(30, RaidCommandParser.parse("raid 30m").minutes());
		assertEquals(30, RaidCommandParser.parse("raid 30 min").minutes());
		assertEquals("raid 30m", RaidCommandParser.parse("raid 30 min").describe());
		assertEquals("raid 5", RaidCommandParser.parse("RAID 5").describe());
		assertEquals(RaidCommandParser.Kind.ERROR, RaidCommandParser.parse("raid 0").kind());
		assertEquals(RaidCommandParser.Kind.ERROR, RaidCommandParser.parse("raid x").kind());
		assertEquals(RaidCommandParser.Kind.SET_SPOT, RaidCommandParser.parse("setraidspot").kind());
		var at = RaidCommandParser.parse("setraidspot 10 -5 300");
		assertEquals(RaidCommandParser.Kind.SET_SPOT_AT, at.kind());
		assertEquals(-5, at.y());
		assertEquals(RaidCommandParser.Kind.ERROR, RaidCommandParser.parse("setraidspot 1 2").kind());
		assertEquals(RaidCommandParser.Kind.SET_CHEST, RaidCommandParser.parse("setraidchest").kind());
		assertNull(RaidCommandParser.parse("mine diamonds"));
		assertNull(RaidCommandParser.parse("raiding"));

		var warnings = new java.util.ArrayList<String>();
		RaidConfig d = RaidConfig.fromJson(null, warnings::add);
		assertEquals(32, d.protectRadius);
		assertEquals(16, d.protectRadiusY);
		assertEquals(80, d.depositAt);
		assertEquals(60, d.triggerSeconds);
		assertTrue(d.equipTotem);
		assertFalse(d.resumeAfterDeath);
		d.spot = new RaidConfig.Pos(1, 64, -2, "minecraft:overworld");
		d.preferredLevel = 3;
		RaidConfig r = RaidConfig.fromJson(d.toJson(), warnings::add);
		assertEquals(d.spot, r.spot);
		assertEquals(3, r.preferredLevel);
		assertTrue(warnings.isEmpty());
		RaidConfig bad = RaidConfig.fromJson(com.google.gson.JsonParser.parseString("{\"preferredLevel\":9,\"spot\":{\"x\":1}}"),
				warnings::add);
		assertEquals(0, bad.preferredLevel);
		assertNull(bad.spot);
		assertEquals(2, warnings.size());
	}
}
