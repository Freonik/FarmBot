package dev.farmbot.raid;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RaidStrikeNowTest {
	@Test
	void damageAtStrengthMatchesVanilla() {
		// 26.4 Player.attack: base * (0.2 + 0.8 s^2) + enchantment bonus * s
		assertEquals(6.0, RaidCombatLogic.damageAt(6, 0, 1f), 1e-6);
		assertEquals(1.2, RaidCombatLogic.damageAt(6, 0, 0f), 1e-6);
		assertEquals(6 * (0.2 + 0.8 * 0.25) + 3 * 0.5, RaidCombatLogic.damageAt(6, 3, 0.5f), 1e-6);
	}

	@Test
	void oneHpRaiderAtLowStrengthStrikesHighHpWaits() {
		double weak = RaidCombatLogic.damageAt(6, 0, 0.1f); // iron sword right after a swing: ~1.25
		assertTrue(RaidCombatLogic.strikeNow(1f, weak), "1 HP after the fall: strike now");
		assertFalse(RaidCombatLogic.strikeNow(24f, weak), "a healed evoker: wait for full strength");
		assertFalse(RaidCombatLogic.strikeNow(0f, weak), "already dead");
		assertTrue(RaidCombatLogic.strikeNow(6f, RaidCombatLogic.damageAt(6, 0, 1f)));
	}

	@Test
	void sweepVersusSpam() {
		assertEquals(12, RaidCombatLogic.ticksToFull(0f, 12f));
		assertEquals(6, RaidCombatLogic.ticksToFull(0.5f, 12f));
		assertEquals(0, RaidCombatLogic.ticksToFull(1f, 12f));
		assertTrue(RaidCombatLogic.sweepBeatsSpam(5, 3), "5 raiders, full sweep in 3 ticks: wait for it");
		assertFalse(RaidCombatLogic.sweepBeatsSpam(3, 6), "3 weak hits (3 ticks) beat waiting 6");
		assertFalse(RaidCombatLogic.sweepBeatsSpam(1, 0), "a single raider: just hit it");
		assertFalse(RaidCombatLogic.sweepBeatsSpam(2, 2));
	}

	@Test
	void parserAndConfig() {
		assertEquals(RaidCommandParser.Kind.SET_KILL, RaidCommandParser.parse("setraidkill").kind());
		assertEquals(RaidCommandParser.Kind.CLEAR_KILL, RaidCommandParser.parse("setraidkill clear").kind());
		var c = new RaidConfig();
		c.killCell = new RaidConfig.Pos(3, 60, -4, "minecraft:overworld");
		assertEquals(c.killCell, RaidConfig.fromJson(c.toJson(), w -> fail(w)).killCell);
	}
}
