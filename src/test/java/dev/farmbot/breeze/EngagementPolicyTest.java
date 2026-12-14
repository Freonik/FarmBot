package dev.farmbot.breeze;

import dev.farmbot.breeze.EngagementPolicy.CooldownAction;
import dev.farmbot.breeze.EngagementPolicy.Input;
import dev.farmbot.breeze.EngagementPolicy.Verdict;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EngagementPolicyTest {
	private static Input ok() {
		return new Input(20f, 14, 15, 10, true, true, false, true, 0, 0, false);
	}

	private static Input with(float hp, int armor, boolean chest, boolean weapon, boolean edge, boolean ground, int deaths, boolean timeUp) {
		return new Input(hp, 14, armor, 10, chest, weapon, edge, ground, deaths, 0, timeUp);
	}

	@Test
	void healthyArmedOnSafeGroundEngages() {
		assertEquals(Verdict.ENGAGE, EngagementPolicy.decide(ok()));
		assertEquals(Verdict.ENGAGE, EngagementPolicy.decide(with(14f, 10, true, true, false, true, 0, false)), "limits are inclusive");
	}

	@Test
	void lowHealthDoesNotFight() {
		assertEquals(Verdict.LOW_HEALTH, EngagementPolicy.decide(with(13.5f, 15, true, true, false, true, 0, false)));
		assertEquals(Verdict.LOW_HEALTH, EngagementPolicy.decide(with(Float.NaN, 15, true, true, false, true, 0, false)));
		assertFalse(Verdict.LOW_HEALTH.endsRun(), "only pauses fighting");
	}

	@Test
	void armorRules() {
		assertEquals(Verdict.NO_CHESTPLATE, EngagementPolicy.decide(with(20f, 20, false, true, false, true, 0, false)));
		assertEquals(Verdict.LOW_ARMOR, EngagementPolicy.decide(with(20f, 9, true, true, false, true, 0, false)));
		assertEquals(Verdict.NO_WEAPON, EngagementPolicy.decide(with(20f, 15, true, false, false, true, 0, false)));
		assertTrue(Verdict.NO_CHESTPLATE.endsRun());
		assertEquals(Verdict.NO_CHESTPLATE, EngagementPolicy.gear(false, 30, 0, true), "chestplate always required");
		assertEquals(Verdict.ENGAGE, EngagementPolicy.gear(true, 6, 0, true));
	}

	@Test
	void edgeAndAirborne() {
		assertEquals(Verdict.NEAR_EDGE, EngagementPolicy.decide(with(20f, 15, true, true, true, true, 0, false)));
		assertEquals(Verdict.NOT_ON_GROUND, EngagementPolicy.decide(with(20f, 15, true, true, false, false, 0, false)));
		assertFalse(Verdict.NEAR_EDGE.endsRun());
	}

	@Test
	void deathsAndTimeEndTheRun() {
		assertEquals(Verdict.TOO_MANY_DEATHS, EngagementPolicy.decide(with(20f, 15, true, true, false, true, 1, false)),
				"maxDeaths 0: any death stops");
		assertEquals(Verdict.ENGAGE, EngagementPolicy.decide(new Input(20f, 14, 15, 10, true, true, false, true, 1, 1, false)));
		assertEquals(Verdict.TIME_UP, EngagementPolicy.decide(with(5f, 0, false, false, true, false, 0, true)), "time first");
	}

	@Test
	void cooldownWaitOnlyIfConfiguredAndItFits() {
		var exact10 = new SpawnerStates.Estimate(12_000, 12_000, true);
		var upTo30 = new SpawnerStates.Estimate(0, 36_000, false);
		assertEquals(CooldownAction.LEAVE, EngagementPolicy.onCooldown(false, exact10, 1_000_000));
		assertEquals(CooldownAction.WAIT, EngagementPolicy.onCooldown(true, exact10, 12_000));
		assertEquals(CooldownAction.LEAVE, EngagementPolicy.onCooldown(true, exact10, 11_999));
		assertEquals(CooldownAction.LEAVE, EngagementPolicy.onCooldown(true, upTo30, 30_000), "upper bound must fit");
		assertEquals(CooldownAction.LEAVE, EngagementPolicy.onCooldown(true, null, 30_000));
	}
}
