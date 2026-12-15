package dev.farmbot.mobfarm;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MobFarmRulesTest {
	/** Hostile, not neutral, alive, not aggressive, no flags. */
	private static MobFarmRules.Candidate mob(String id) {
		return new MobFarmRules.Candidate(id, true, true, false, false, false, false, false, false);
	}

	private static MobFarmRules.Candidate neutral(String id, boolean aggressive) {
		return new MobFarmRules.Candidate(id, true, true, true, aggressive, false, false, false, false);
	}

	private static boolean ok(MobFarmRules.Candidate c) {
		return MobFarmRules.attackable(c, false, false);
	}

	@Test
	void plainHostilesAreAttacked() {
		for (String id : new String[] {"minecraft:zombie", "minecraft:skeleton", "minecraft:creeper", "minecraft:witch", "minecraft:husk",
				"minecraft:drowned", "minecraft:blaze", "minecraft:slime", "minecraft:magma_cube", "minecraft:wither_skeleton"}) {
			assertTrue(ok(mob(id)), id);
		}
	}

	@Test
	void flagsExclude() {
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:zombie", false, true, false, true, false, false, false, false)), "dead");
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:zombie", true, true, false, true, true, false, false, false)), "player");
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:zombie", true, true, false, true, false, true, false, false)), "named");
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:zombie", true, true, false, true, false, false, true, false)), "owned");
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:zombie", true, true, false, true, false, false, false, true)), "leashed");
		assertFalse(ok(null));
		// named / tamed are excluded even with every farm switch on
		assertFalse(MobFarmRules.attackable(new MobFarmRules.Candidate("minecraft:enderman", true, true, true, true, false, true, false, false),
				true, true));
	}

	@Test
	void passiveAnimalsAreNotTargets() {
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:cow", true, false, false, false, false, false, false, false)));
		assertFalse(ok(new MobFarmRules.Candidate("minecraft:wolf", true, false, true, true, false, false, false, false)), "angry wolf: not Enemy");
	}

	@Test
	void golemsAndVillagersNever() {
		for (String id : new String[] {"minecraft:iron_golem", "minecraft:snow_golem", "minecraft:copper_golem", "minecraft:villager",
				"minecraft:wandering_trader"}) {
			// even if something claims they are hostile and aggressive, and with every farm switch on
			assertFalse(MobFarmRules.attackable(new MobFarmRules.Candidate(id, true, true, false, true, false, false, false, false), true, true), id);
		}
	}

	@Test
	void endermen() {
		assertFalse(ok(neutral("minecraft:enderman", false)), "calm enderman");
		assertTrue(ok(neutral("minecraft:enderman", true)), "angry enderman");
		assertTrue(MobFarmRules.attackable(neutral("minecraft:enderman", false), true, false), "enderman farm");
		assertFalse(MobFarmRules.attackable(neutral("minecraft:enderman", false), false, true), "goldFarm does not cover endermen");
	}

	@Test
	void zombifiedPiglins() {
		assertFalse(ok(neutral("minecraft:zombified_piglin", false)));
		assertTrue(ok(neutral("minecraft:zombified_piglin", true)));
		assertTrue(MobFarmRules.attackable(neutral("minecraft:zombified_piglin", false), false, true), "gold farm");
		assertFalse(MobFarmRules.attackable(neutral("minecraft:zombified_piglin", false), true, false), "attackEndermen does not cover them");
	}

	@Test
	void piglinsOnlyWhenAggressiveEvenOnGoldFarms() {
		for (String id : new String[] {"minecraft:piglin", "minecraft:piglin_brute"}) {
			assertFalse(MobFarmRules.attackable(neutral(id, false), true, true), id);
			assertTrue(MobFarmRules.attackable(neutral(id, true), false, false), id);
		}
	}

	@Test
	void otherNeutralsOnlyWhenAggressive() {
		assertFalse(ok(neutral("minecraft:spider", false)));
		assertTrue(ok(neutral("minecraft:spider", true)));
		// neutral by id even if the class flag was not set
		assertFalse(ok(mob("minecraft:cave_spider")));
		assertFalse(ok(mob("minecraft:enderman")));
	}

	@Test
	void stopConditions() {
		assertNull(MobFarmRules.stopReason(0, 0, null, 0, 0), "until stopped");
		assertNull(MobFarmRules.stopReason(1_000_000, 0, null, 0, 0), "until stopped, long");
		assertNull(MobFarmRules.stopReason(120 * 1200L - 1, 120, null, 0, 0));
		assertNotNull(MobFarmRules.stopReason(120 * 1200L, 120, null, 0, 0));
		assertNull(MobFarmRules.stopReason(10, 0, "minecraft:gunpowder", 640, 639));
		String r = MobFarmRules.stopReason(10, 0, "minecraft:gunpowder", 640, 640);
		assertNotNull(r);
		assertTrue(r.contains("gunpowder"), r);
		assertNotNull(MobFarmRules.stopReason(10, 0, "minecraft:gunpowder", 640, 700));
	}

	@Test
	void depositThreshold() {
		assertTrue(MobFarmRules.shouldDeposit(3, 3, true, false));
		assertTrue(MobFarmRules.shouldDeposit(0, 3, true, false));
		assertFalse(MobFarmRules.shouldDeposit(4, 3, true, false));
		assertFalse(MobFarmRules.shouldDeposit(0, 3, false, false), "nothing to deposit");
		assertFalse(MobFarmRules.shouldDeposit(1, 0, true, false), "threshold 0: only when full");
		assertTrue(MobFarmRules.shouldDeposit(0, 0, true, false));
		assertFalse(MobFarmRules.shouldDeposit(2, 3, true, true), "after an ineffective deposit: only when full");
		assertTrue(MobFarmRules.shouldDeposit(0, 3, true, true));
		assertEquals(MobFarmRules.AfterDeposit.STOP, MobFarmRules.afterDeposit(0, 3));
		assertEquals(MobFarmRules.AfterDeposit.ONLY_WHEN_FULL, MobFarmRules.afterDeposit(3, 3));
		assertEquals(MobFarmRules.AfterDeposit.CONTINUE, MobFarmRules.afterDeposit(4, 3));
		assertEquals(MobFarmRules.AfterDeposit.CONTINUE, MobFarmRules.afterDeposit(1, 0));
	}

	@Test
	void tallyAndTop() {
		Map<String, Integer> before = new LinkedHashMap<>(Map.of("minecraft:bone", 5, "minecraft:bread", 10));
		Map<String, Integer> now = new LinkedHashMap<>(Map.of("minecraft:bone", 8, "minecraft:bread", 9, "minecraft:gunpowder", 2));
		Map<String, Integer> inc = MobFarmRules.increases(before, now);
		assertEquals(Map.of("minecraft:bone", 3, "minecraft:gunpowder", 2), inc);
		Map<String, Integer> c = new LinkedHashMap<>();
		c.put("minecraft:a", 1);
		c.put("minecraft:b", 7);
		c.put("minecraft:c", 7);
		c.put("minecraft:d", 3);
		c.put("minecraft:e", 2);
		c.put("minecraft:f", 9);
		c.put("mod:x", 0);
		assertEquals("f 9, b 7, c 7, d 3, e 2", MobFarmRules.top(c, 5));
		assertEquals("", MobFarmRules.top(Map.of(), 5));
		assertEquals("12 min (108 left)", MobFarmRules.minutesText(12 * 1200L, 120));
		assertEquals("0 min (120 left)", MobFarmRules.minutesText(0, 120));
		assertEquals("5 min", MobFarmRules.minutesText(5 * 1200L + 30, 0));
	}
}
