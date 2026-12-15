package dev.farmbot.raid;

import dev.farmbot.raid.RaidCombatLogic.Kind;
import dev.farmbot.raid.RaidCombatLogic.Target;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RaidTargetPriorityTest {
	private static Target t(int id, Kind k, float hp, boolean inReach, double dist) {
		return new Target(id, k, hp, false, inReach, true, dist);
	}

	@Test
	void evokerFirstThenWitchThenTheRest() {
		var list = List.of(t(1, Kind.PILLAGER, 2, true, 1), t(2, Kind.RAVAGER, 100, true, 1), t(3, Kind.VINDICATOR, 24, true, 1),
				t(4, Kind.WITCH, 26, true, 2), t(5, Kind.EVOKER, 24, true, 3), t(6, Kind.ILLUSIONER, 32, true, 1));
		assertEquals(5, RaidCombatLogic.pickTarget(list, 6));
		assertEquals(4, RaidCombatLogic.pickTarget(list.subList(0, 4), 6), "witch (healer) before the others");
		assertEquals(6, RaidCombatLogic.pickTarget(List.of(list.get(0), list.get(1), list.get(2), list.get(5)), 6));
		assertEquals(3, RaidCombatLogic.pickTarget(list.subList(0, 3), 6));
		assertEquals(2, RaidCombatLogic.pickTarget(list.subList(0, 2), 6), "ravager before pillager");
		assertEquals(-1, RaidCombatLogic.pickTarget(List.of(t(1, Kind.EVOKER, 24, false, 4)), 6), "only in reach");
		assertEquals(-1, RaidCombatLogic.pickTarget(List.of(new Target(1, Kind.EVOKER, 24, false, true, false, 1)), 6), "not attackable");
	}

	@Test
	void vexes() {
		var evoker = t(1, Kind.EVOKER, 24, true, 2);
		var vex = t(2, Kind.VEX, 14, true, 1);
		var attackingVex = new Target(3, Kind.VEX, 14, true, true, true, 3);
		assertEquals(1, RaidCombatLogic.pickTarget(List.of(evoker, vex), 6), "a vex right after the evoker");
		assertEquals(2, RaidCombatLogic.pickTarget(List.of(vex, t(4, Kind.WITCH, 26, true, 1)), 6), "a vex before the witch");
		assertEquals(3, RaidCombatLogic.pickTarget(List.of(evoker, attackingVex), 6), "a vex attacking the bot before the evoker");
	}

	@Test
	void fewestHitsWithinAPriority() {
		var a = t(1, Kind.VINDICATOR, 24, true, 1);
		var b = t(2, Kind.VINDICATOR, 5, true, 3);
		assertEquals(2, RaidCombatLogic.pickTarget(List.of(a, b), 6), "one hit kills the hurt one");
		var c = t(3, Kind.VINDICATOR, 11, true, 2);
		assertEquals(3, RaidCombatLogic.pickTarget(List.of(a, c), 6), "2 hits vs 4");
		var d = t(4, Kind.VINDICATOR, 12, true, 1);
		assertEquals(4, RaidCombatLogic.pickTarget(List.of(c, d), 6), "same hits: nearest");
	}

	@Test
	void hitsToKillAndDamage() {
		assertEquals(4, RaidCombatLogic.hitsToKill(24, 6));
		assertEquals(1, RaidCombatLogic.hitsToKill(6, 6));
		assertEquals(2, RaidCombatLogic.hitsToKill(6.5f, 6));
		assertEquals(1, RaidCombatLogic.hitsToKill(0.5f, 6));
		assertEquals(Integer.MAX_VALUE, RaidCombatLogic.hitsToKill(5, 0));
		assertEquals(6, RaidCombatLogic.damage("minecraft:iron_sword", 0));
		assertEquals(9, RaidCombatLogic.damage("minecraft:iron_axe", 0));
		assertEquals(10, RaidCombatLogic.damage("minecraft:diamond_sword", 5), 1e-9, "7 + 0.5*5 + 0.5");
		assertEquals(1, RaidCombatLogic.damage("minecraft:stick", 0));
	}

	@Test
	void weaponForOneTapping() {
		var sword = new RaidCombatLogic.Weapon(0, "minecraft:diamond_sword", 0, true, true);
		var axe = new RaidCombatLogic.Weapon(1, "minecraft:iron_axe", 0, true, false);
		var sharpSword = new RaidCombatLogic.Weapon(2, "minecraft:diamond_sword", 5, true, true);
		var retiredAxe = new RaidCombatLogic.Weapon(3, "minecraft:netherite_axe", 0, false, false);
		assertEquals(1, RaidCombatLogic.bestWeapon(List.of(sword, axe), true), "axe 9 > sword 7");
		assertEquals(2, RaidCombatLogic.bestWeapon(List.of(sword, axe, sharpSword), true), "sharpness V sword 10");
		assertEquals(1, RaidCombatLogic.bestWeapon(List.of(sword, axe, sharpSword, retiredAxe), true), "never retired");
		assertEquals(1, RaidCombatLogic.bestWeapon(List.of(sharpSword, axe), false), "no swords while sweeping hits bystanders");
		assertEquals(-1, RaidCombatLogic.bestWeapon(List.of(retiredAxe), true));
	}

	@Test
	void criticalHitTiming() {
		assertEquals(RaidCombatLogic.CritStep.JUMP, RaidCombatLogic.crit(true, true, true, 0, false, true, false));
		assertEquals(RaidCombatLogic.CritStep.WAIT, RaidCombatLogic.crit(true, true, false, 0.3, false, true, true));
		assertEquals(RaidCombatLogic.CritStep.STRIKE, RaidCombatLogic.crit(true, true, false, -0.1, false, true, true));
		assertEquals(RaidCombatLogic.CritStep.NORMAL, RaidCombatLogic.crit(true, true, true, 0, true, true, false), "low ceiling");
		assertEquals(RaidCombatLogic.CritStep.NORMAL, RaidCombatLogic.crit(true, true, true, 0, false, false, false), "moving");
		assertEquals(RaidCombatLogic.CritStep.NORMAL, RaidCombatLogic.crit(false, true, true, 0, false, true, false), "disabled");
		assertEquals(RaidCombatLogic.CritStep.NORMAL, RaidCombatLogic.crit(true, true, true, 0, false, true, true), "landed: strike now");
	}
}
