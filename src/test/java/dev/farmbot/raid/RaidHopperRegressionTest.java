package dev.farmbot.raid;

import dev.farmbot.raid.RaidCombatLogic.Kind;
import dev.farmbot.raid.RaidCombatLogic.Strike;
import dev.farmbot.raid.RaidCombatLogic.SweepTarget;
import dev.farmbot.raid.RaidCombatLogic.Target;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * E2E 50255e7: three 1-HP pillagers on the hopper next to the bot (feet level, adjacent), Sweeping Edge III diamond
 * sword, attack strength ramping from 0 - the bot never struck. Root causes: the sweep cluster pick flapped between
 * equal raiders (distance jitter), so the "aimed one tick before" condition never held; and a full-strength sweep
 * could wait forever for its conditions. This replays the per-tick decision chain.
 */
class RaidHopperRegressionTest {
	private static final float DELAY = 12.5f; // sword: 1.6 attacks per second
	private static final double SWORD = 7; // diamond sword (Sweeping Edge adds no main-target damage)

	private record Result(int firstStrike, int allDead) {
	}

	private static Result replay(boolean sweepConditionsHold, long seed) {
		Random rnd = new Random(seed);
		List<Integer> alive = new ArrayList<>(List.of(48, 49, 50));
		float strength = 0f;
		int aimedId = -1;
		int aimedSince = -1;
		int sweepWaited = 0;
		int first = -1;
		for (int tick = 0; tick < 200 && !alive.isEmpty(); tick++) {
			List<SweepTarget> st = new ArrayList<>();
			for (int id : alive) {
				// all in reach, same sweep count, equal priority; distance jitters every tick (they shuffle on the hopper)
				st.add(new SweepTarget(new Target(id, Kind.PILLAGER, 1f, false, true, true, 1.5 + rnd.nextDouble() * 0.05),
						alive.size() - 1, false));
			}
			int target = RaidCombatLogic.pickSweepTarget(st, SWORD, aimedId);
			assertTrue(target >= 0);
			if (target != aimedId) {
				aimedId = target;
				aimedSince = tick;
			}
			boolean killsNow = RaidCombatLogic.strikeNow(1f, RaidCombatLogic.damageAt(SWORD, 0, strength));
			sweepWaited = strength >= 0.95f && !sweepConditionsHold ? sweepWaited + 1 : 0;
			var gate = RaidCombatLogic.strikeGate(tick > aimedSince, strength, killsNow, true, true, alive.size(),
					RaidCombatLogic.ticksToFull(strength, DELAY), sweepConditionsHold, sweepWaited);
			if (gate.strike() == Strike.NOW) {
				if (first < 0) {
					first = tick;
				}
				boolean sweep = strength > 0.9f && sweepConditionsHold;
				if (sweep) {
					alive.clear(); // a full-strength sweep kills every 1-HP raider in the area
				} else {
					alive.remove(Integer.valueOf(target));
				}
				strength = 0f; // the swing resets the cooldown
			} else {
				strength = Math.min(1f, strength + 1f / DELAY);
			}
		}
		return new Result(first, alive.isEmpty() ? 1 : -1);
	}

	@Test
	void hopperPillagersAreStruckQuickly() {
		for (long seed = 1; seed <= 20; seed++) {
			Result r = replay(true, seed);
			assertTrue(r.firstStrike() >= 0 && r.firstStrike() <= 3, "first strike within 3 ticks, seed " + seed + ": " + r.firstStrike());
			assertEquals(1, r.allDead(), "all three dead, seed " + seed);
		}
	}

	@Test
	void sweepConditionsNeverHoldingDoNotBlockTheStrike() {
		Result r = replay(false, 7);
		assertTrue(r.firstStrike() >= 0 && r.firstStrike() <= 3, "weak killing hits do not wait for a sweep");
		assertEquals(1, r.allDead());
	}

	@Test
	void stickyTargetAndGateDetails() {
		var a = new SweepTarget(new Target(1, Kind.PILLAGER, 1, false, true, true, 1.50), 2, false);
		var b = new SweepTarget(new Target(2, Kind.PILLAGER, 1, false, true, true, 1.49), 2, false);
		assertEquals(2, RaidCombatLogic.pickSweepTarget(List.of(a, b), SWORD), "no sticky: nearest");
		assertEquals(1, RaidCombatLogic.pickSweepTarget(List.of(a, b), SWORD, 1), "sticky: distance jitter does not switch");
		var evoker = new SweepTarget(new Target(3, Kind.EVOKER, 24, false, true, true, 2.0), 2, false);
		assertEquals(3, RaidCombatLogic.pickSweepTarget(List.of(a, evoker), SWORD, 1), "a strictly better target still wins");
		var cluster = new SweepTarget(new Target(4, Kind.PILLAGER, 1, false, true, true, 2.0), 3, false);
		assertEquals(4, RaidCombatLogic.pickSweepTarget(List.of(a, cluster), SWORD, 1), "more raiders in the sweep wins");
		assertEquals(1, RaidCombatLogic.pickTarget(List.of(a.target(), b.target()), SWORD, 1));

		assertEquals(Strike.WAIT, RaidCombatLogic.strikeGate(false, 1f, true, true, true, 3, 0, true, 0).strike(), "not aimed yet");
		assertEquals(Strike.NOW, RaidCombatLogic.strikeGate(true, 0.1f, true, true, true, 3, 12, true, 0).strike(), "1 HP: strike now");
		assertEquals(Strike.SHIELD, RaidCombatLogic.strikeGate(true, 0.1f, false, true, true, 1, 12, true, 0).strike(), "24 HP: wait");
		assertEquals(Strike.SHIELD, RaidCombatLogic.strikeGate(true, 0.85f, true, true, true, 5, 2, true, 0).strike(), "a sweep is 2 ticks away");
		assertEquals(Strike.WAIT, RaidCombatLogic.strikeGate(true, 1f, true, true, true, 3, 0, false, 3).strike(), "sweep conditions");
		assertEquals(Strike.NOW, RaidCombatLogic.strikeGate(true, 1f, true, true, true, 3, 0, false, RaidCombatLogic.MAX_SWEEP_WAIT).strike(),
				"never waits forever for a sweep");
		assertEquals(Strike.NOW, RaidCombatLogic.strikeGate(true, 1f, false, true, true, 3, 0, true, 0).strike());
	}
}
