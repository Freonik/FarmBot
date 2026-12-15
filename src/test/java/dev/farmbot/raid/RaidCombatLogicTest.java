package dev.farmbot.raid;

import dev.farmbot.raid.RaidCombatLogic.Action;
import dev.farmbot.raid.RaidCombatLogic.Threat;
import dev.farmbot.raid.RaidCombatLogic.TotemMove;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RaidCombatLogicTest {
	private static Threat pillager(int id, double dist, boolean los, boolean charging) {
		return new Threat(id, true, charging, los, dist, dist, false, true);
	}

	private static Threat vindicator(int id, double dist, boolean inReach) {
		return new Threat(id, false, false, true, dist, dist, inReach, true);
	}

	@Test
	void meleeInReachFirstThenShieldWhileRecharging() {
		var t = List.of(pillager(1, 8, true, true), vindicator(2, 2.5, true));
		assertEquals(new RaidCombatLogic.Decision(Action.ATTACK, 2), RaidCombatLogic.decide(t, true, 20, true, true, 0));
		assertEquals(new RaidCombatLogic.Decision(Action.BLOCK, 2), RaidCombatLogic.decide(t, false, 20, true, true, 0),
				"recharging: shield up, aimed at the melee target");
	}

	@Test
	void shieldAgainstShootersFacingTheChargingOne() {
		var t = List.of(pillager(1, 6, true, false), pillager(2, 15, true, true), pillager(3, 4, false, true));
		var d = RaidCombatLogic.decide(t, false, 20, true, true, 0);
		assertEquals(Action.BLOCK, d.action());
		assertEquals(2, d.faceId(), "the one charging its crossbow in sight; 3 has no line of sight");
		var noCharging = List.of(pillager(1, 12, true, false), pillager(2, 7, true, false));
		assertEquals(2, RaidCombatLogic.decide(noCharging, false, 20, true, true, 0).faceId(), "nearest shooter");
		assertNull(RaidCombatLogic.shooter(List.of(pillager(1, 25, true, true))), "beyond 20 blocks");
		assertNull(RaidCombatLogic.shooter(List.of(vindicator(1, 5, false))), "melee raiders are not shooters");
	}

	@Test
	void eatOnlyWhenNobodyAimsOrIsInReach() {
		assertEquals(Action.EAT, RaidCombatLogic.decide(List.of(), false, 20, true, true, 0).action());
		assertEquals(Action.EAT, RaidCombatLogic.decide(List.of(vindicator(1, 10, false)), false, 8, true, true, 0).action(),
				"a melee raider far away: eat");
		assertEquals(Action.BLOCK, RaidCombatLogic.decide(List.of(pillager(1, 10, true, false)), false, 8, true, true, 0).action());
		assertEquals(Action.IDLE, RaidCombatLogic.decide(List.of(), false, 20, false, true, 0).action());
		assertEquals(Action.BLOCK, RaidCombatLogic.decide(List.of(vindicator(1, 10, false)), false, 8, false, true, 0).action(),
				"hurt, nothing to eat: never unshielded");
	}

	@Test
	void chaseOnlyWithARadiusAndNotWhenHurtOrShotAt() {
		var far = List.of(vindicator(1, 4, false));
		assertNotEquals(Action.CHASE, RaidCombatLogic.decide(far, false, 20, false, true, 0).action(), "chaseRadius 0: never leave");
		assertEquals(new RaidCombatLogic.Decision(Action.CHASE, 1), RaidCombatLogic.decide(far, false, 20, false, true, 6));
		assertNotEquals(Action.CHASE, RaidCombatLogic.decide(far, false, 8, false, true, 6).action(), "low health");
		assertNotEquals(Action.CHASE, RaidCombatLogic.decide(List.of(new Threat(1, false, false, true, 9, 9, false, true)), false, 20,
				false, true, 6).action(), "outside the radius");
		assertEquals(Action.BLOCK, RaidCombatLogic.decide(List.of(vindicator(1, 4, false), pillager(2, 10, true, false)), false, 20,
				false, true, 6).action(), "a shooter aims: block instead of chasing");
		assertNotEquals(Action.CHASE, RaidCombatLogic.decide(List.of(new Threat(1, false, false, true, 4, 4, false, false)), false, 20,
				false, true, 6).action(), "never a non-target");
	}

	@Test
	void totemSwap() {
		assertEquals(TotemMove.NONE, RaidCombatLogic.totem(false, 3, true, false, true, false, false));
		assertEquals(TotemMove.TO_HOTBAR, RaidCombatLogic.totem(true, 20, true, false, false, true, false));
		assertEquals(TotemMove.NONE, RaidCombatLogic.totem(true, 20, true, false, true, false, false), "already in the hotbar");
		assertEquals(TotemMove.TO_OFFHAND, RaidCombatLogic.totem(true, 6, true, false, true, false, false));
		assertEquals(TotemMove.TO_OFFHAND, RaidCombatLogic.totem(true, 4, true, false, false, true, false));
		assertEquals(TotemMove.NONE, RaidCombatLogic.totem(true, 10, false, true, false, false, true), "not healed yet");
		assertEquals(TotemMove.SHIELD_BACK, RaidCombatLogic.totem(true, 14, false, true, false, false, true));
		assertEquals(TotemMove.NONE, RaidCombatLogic.totem(true, 4, false, false, true, false, false), "no shield: looting equips it");
	}

	@Test
	void leaveTheFarmWhenUnarmoured() {
		assertTrue(RaidCombatLogic.leaveFarm(0, true, false, 2));
		assertFalse(RaidCombatLogic.leaveFarm(15, true, false, 2));
		assertFalse(RaidCombatLogic.leaveFarm(0, false, false, 2));
		assertFalse(RaidCombatLogic.leaveFarm(0, true, true, 2), "a farm task runs: it decides");
		assertFalse(RaidCombatLogic.leaveFarm(0, true, false, 0));
	}
}
