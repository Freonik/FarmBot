package dev.farmbot.breeze;

import dev.farmbot.breeze.SpawnerStates.Situation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpawnerEndAndRetreatTest {
	private static final int Q = EngagementPolicy.QUIET_TICKS;

	@Test
	void breezesNearbyKeepTheRunGoingWhateverTheSpawnersShow() {
		for (Situation s : Situation.values()) {
			assertFalse(EngagementPolicy.endForSpawners(s, 0, 100_000), s + ": a breeze was just here");
			assertFalse(EngagementPolicy.endForSpawners(s, Q - 1, 100_000), s + ": not quiet for 30 s yet");
		}
	}

	@Test
	void spawnerProblemsEndOnlyAfterThirtyQuietSeconds() {
		assertTrue(EngagementPolicy.endForSpawners(Situation.NO_SPAWNERS, Q, 0));
		assertTrue(EngagementPolicy.endForSpawners(Situation.ONLY_OTHER_MOBS, Q, 0));
		assertFalse(EngagementPolicy.endForSpawners(Situation.INACTIVE, Q, Q - 1), "inactive for less than 30 s");
		assertTrue(EngagementPolicy.endForSpawners(Situation.INACTIVE, Q, Q));
		assertFalse(EngagementPolicy.endForSpawners(Situation.ENGAGE, 10 * Q, 10 * Q), "an active spawner never ends it");
		assertFalse(EngagementPolicy.endForSpawners(Situation.REWARD, 10 * Q, 10 * Q));
		assertFalse(EngagementPolicy.endForSpawners(Situation.COOLDOWN, 10 * Q, 10 * Q), "cooldown has its own rule");
		assertEquals(600, Q);
	}

	@Test
	void retreatPicksTheSafeCellFarthestFromThreats() {
		int[] me = {0, 64, 0};
		List<int[]> threats = List.of(new int[] {3, 64, 0});
		List<int[]> cells = List.of(new int[] {1, 64, 0}, new int[] {-6, 64, 0}, new int[] {-10, 64, 2}, new int[] {-30, 64, 0});
		// -30 is too far from the bot (limit 16); -10,2 is the farthest from the threat within reach
		assertEquals(2, SafeRetreat.choose(cells, me, threats, 16, 2));
		// a cell closer to the threat than the bot is never chosen; nothing better than here: stay (-1)
		assertEquals(-1, SafeRetreat.choose(List.of(new int[] {1, 64, 0}, new int[] {2, 64, 0}), me, threats, 16, 2));
		assertEquals(-1, SafeRetreat.choose(List.of(), me, threats, 16, 2));
		// the gain must be at least minGain blocks
		assertEquals(-1, SafeRetreat.choose(List.of(new int[] {-1, 64, 0}), me, threats, 16, 2));
		assertEquals(0, SafeRetreat.choose(List.of(new int[] {-2, 64, 0}), me, threats, 16, 2));
	}

	@Test
	void retreatTiesGoToTheCloserCell() {
		int[] me = {0, 64, 0};
		List<int[]> threats = List.of(new int[] {0, 64, 10}, new int[] {0, 64, -10});
		List<int[]> cells = List.of(new int[] {-8, 64, 0}, new int[] {8, 64, 0});
		int i = SafeRetreat.choose(cells, me, threats, 16, 2);
		assertEquals(0, i, "equal threat distance and equal distance to me: first one");
		List<int[]> tie = List.of(new int[] {6, 64, 0}, new int[] {-6, 64, 0}, new int[] {9, 64, 0});
		assertEquals(2, SafeRetreat.choose(tie, me, threats, 16, 2), "farther from the threats wins");
		List<int[]> sameThreat = List.of(new int[] {9, 64, 1}, new int[] {9, 64, -1});
		assertEquals(0, SafeRetreat.choose(sameThreat, me, threats, 16, 2));
		List<int[]> closer = List.of(new int[] {12, 70, 0}, new int[] {12, 64, 0});
		// the higher cell is farther from both threats (and still within 16 blocks of the bot)
		assertEquals(0, SafeRetreat.choose(closer, me, threats, 16, 2));
	}

	@Test
	void edgeAndAirborneComeBeforeLowHealth() {
		// low health at a ledge: first away from the drop, never a back-off right there
		var lowAtEdge = new EngagementPolicy.Input(5f, 14, 15, 10, true, true, true, true, 0, 0, false);
		assertEquals(EngagementPolicy.Verdict.NEAR_EDGE, EngagementPolicy.decide(lowAtEdge));
		var lowInAir = new EngagementPolicy.Input(5f, 14, 15, 10, true, true, false, false, 0, 0, false);
		assertEquals(EngagementPolicy.Verdict.NOT_ON_GROUND, EngagementPolicy.decide(lowInAir));
		var lowSafe = new EngagementPolicy.Input(5f, 14, 15, 10, true, true, false, true, 0, 0, false);
		assertEquals(EngagementPolicy.Verdict.LOW_HEALTH, EngagementPolicy.decide(lowSafe));
	}
}
