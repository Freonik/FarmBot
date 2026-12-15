package dev.farmbot.raid;

import dev.farmbot.raid.RaidCombatLogic.Kind;
import dev.farmbot.raid.RaidCombatLogic.SweepTarget;
import dev.farmbot.raid.RaidCombatLogic.Target;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RaidSweepTest {
	private static final double WALK = 0.1; // player movement speed attribute

	@Test
	void vanillaSweepConditions() {
		assertTrue(RaidCombatLogic.sweepConditions(true, 1.0f, true, false, 0, WALK, false));
		assertFalse(RaidCombatLogic.sweepConditions(false, 1.0f, true, false, 0, WALK, false), "not a sword");
		assertFalse(RaidCombatLogic.sweepConditions(true, 0.9f, true, false, 0, WALK, false), "needs strength > 0.9");
		assertTrue(RaidCombatLogic.sweepConditions(true, 0.91f, true, false, 0, WALK, false));
		assertFalse(RaidCombatLogic.sweepConditions(true, 1.0f, false, false, 0, WALK, false), "in the air");
		assertFalse(RaidCombatLogic.sweepConditions(true, 1.0f, true, true, 0, WALK, false), "sprinting: knockback hit");
		assertFalse(RaidCombatLogic.sweepConditions(true, 1.0f, true, false, 0, WALK, true), "a crit never sweeps");
		assertTrue(RaidCombatLogic.sweepConditions(true, 1.0f, true, false, 0.06, WALK, false), "0.06 < 0.25^2");
		assertFalse(RaidCombatLogic.sweepConditions(true, 1.0f, true, false, 0.0625, WALK, false), "moving too fast");
		assertEquals(1.0, RaidCombatLogic.SWEEP_XZ);
		assertEquals(0.25, RaidCombatLogic.SWEEP_Y);
		assertEquals(9.0, RaidCombatLogic.SWEEP_PLAYER_DIST_SQ);
	}

	private static SweepTarget st(int id, Kind k, int others, boolean bystander) {
		return new SweepTarget(new Target(id, k, 24, false, true, true, 2), others, bystander);
	}

	@Test
	void clusterTargetChoice() {
		assertEquals(2, RaidCombatLogic.pickSweepTarget(List.of(st(1, Kind.EVOKER, 0, false), st(2, Kind.PILLAGER, 3, false)), 7),
				"most raiders hit by the sweep");
		assertEquals(1, RaidCombatLogic.pickSweepTarget(List.of(st(1, Kind.EVOKER, 2, false), st(2, Kind.PILLAGER, 2, false)), 7),
				"tie: evoker priority");
		assertEquals(3, RaidCombatLogic.pickSweepTarget(List.of(st(1, Kind.VINDICATOR, 1, false), st(3, Kind.WITCH, 1, false)), 7));
		assertEquals(1, RaidCombatLogic.pickSweepTarget(List.of(st(1, Kind.EVOKER, 0, false), st(2, Kind.PILLAGER, 4, true)), 7),
				"an area with a villager/golem/player is never swept");
		assertEquals(-1, RaidCombatLogic.pickSweepTarget(List.of(st(1, Kind.EVOKER, 0, true)), 7), "fall back to a non-sweep hit");
		assertEquals(-1, RaidCombatLogic.pickSweepTarget(List.of(new SweepTarget(new Target(1, Kind.EVOKER, 24, false, false, true, 5), 3,
				false)), 7), "only in reach");
	}

	@Test
	void sweepSwordPreference() {
		assertTrue(RaidCombatLogic.preferSweepSword(2, 7, 9), "two raiders hit: sword even against an iron axe");
		assertTrue(RaidCombatLogic.preferSweepSword(1, 7, 9), "difference of 2: small");
		assertFalse(RaidCombatLogic.preferSweepSword(1, 4, 9), "wooden sword vs iron axe on a single target");
		assertTrue(RaidCombatLogic.preferSweepSword(1, 8, 8));
	}
}
