package dev.farmbot.breeze;

import dev.farmbot.breeze.SpawnerStates.Entry;
import dev.farmbot.breeze.SpawnerStates.Mob;
import dev.farmbot.breeze.SpawnerStates.Phase;
import dev.farmbot.breeze.SpawnerStates.Situation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpawnerStatesTest {
	@Test
	void parsesAll26_4StateNames() {
		assertEquals(Phase.INACTIVE, SpawnerStates.parse("inactive"));
		assertEquals(Phase.WAITING_FOR_PLAYERS, SpawnerStates.parse("waiting_for_players"));
		assertEquals(Phase.ACTIVE, SpawnerStates.parse("active"));
		assertEquals(Phase.WAITING_FOR_REWARD_EJECTION, SpawnerStates.parse("waiting_for_reward_ejection"));
		assertEquals(Phase.EJECTING_REWARD, SpawnerStates.parse("ejecting_reward"));
		assertEquals(Phase.COOLDOWN, SpawnerStates.parse("COOLDOWN"));
		assertEquals(Phase.UNKNOWN, SpawnerStates.parse("something_new"));
		assertEquals(Phase.UNKNOWN, SpawnerStates.parse(null));
	}

	@Test
	void phaseMeaning() {
		assertTrue(Phase.WAITING_FOR_PLAYERS.fightable());
		assertTrue(Phase.ACTIVE.fightable());
		assertFalse(Phase.COOLDOWN.fightable());
		assertTrue(Phase.EJECTING_REWARD.rewarding());
		assertTrue(Phase.WAITING_FOR_REWARD_EJECTION.rewarding());
		assertFalse(Phase.INACTIVE.rewarding());
	}

	@Test
	void mobFromSpawnData() {
		assertEquals(Mob.BREEZE, SpawnerStates.mob("minecraft:breeze"));
		assertEquals(Mob.OTHER, SpawnerStates.mob("minecraft:zombie"));
		assertEquals(Mob.UNKNOWN, SpawnerStates.mob(""));
		assertEquals(Mob.UNKNOWN, SpawnerStates.mob(null));
		assertEquals(Mob.BREEZE, SpawnerStates.merge(Mob.BREEZE, Mob.UNKNOWN), "known mob is kept");
		assertEquals(Mob.OTHER, SpawnerStates.merge(Mob.UNKNOWN, Mob.OTHER));
	}

	@Test
	void situationOnlyCountsBreezeOrUnknownSpawners() {
		assertEquals(Situation.NO_SPAWNERS, SpawnerStates.assess(List.of()));
		assertEquals(Situation.ONLY_OTHER_MOBS, SpawnerStates.assess(List.of(new Entry(Phase.ACTIVE, Mob.OTHER))));
		assertEquals(Situation.ENGAGE, SpawnerStates.assess(List.of(new Entry(Phase.ACTIVE, Mob.OTHER),
				new Entry(Phase.WAITING_FOR_PLAYERS, Mob.BREEZE))));
		assertEquals(Situation.ENGAGE, SpawnerStates.assess(List.of(new Entry(Phase.WAITING_FOR_PLAYERS, Mob.UNKNOWN))),
				"unknown mob: engage (only breezes are fought)");
		assertEquals(Situation.COOLDOWN, SpawnerStates.assess(List.of(new Entry(Phase.COOLDOWN, Mob.BREEZE),
				new Entry(Phase.WAITING_FOR_PLAYERS, Mob.OTHER))), "an active zombie spawner is not a reason to stay");
		assertEquals(Situation.REWARD, SpawnerStates.assess(List.of(new Entry(Phase.COOLDOWN, Mob.BREEZE),
				new Entry(Phase.EJECTING_REWARD, Mob.BREEZE))));
		assertEquals(Situation.INACTIVE, SpawnerStates.assess(List.of(new Entry(Phase.INACTIVE, Mob.BREEZE))));
	}

	@Test
	void cooldownEstimate() {
		var exact = SpawnerStates.remaining(1000, 1000 - 12_000, true, SpawnerStates.VANILLA_COOLDOWN_TICKS);
		assertTrue(exact.exact());
		assertEquals(24_000, exact.maxTicks());
		assertEquals("about 20 min", exact.describe());
		var bound = SpawnerStates.remaining(5000, 5000, false, SpawnerStates.VANILLA_COOLDOWN_TICKS);
		assertFalse(bound.exact());
		assertEquals(0, bound.minTicks());
		assertEquals(36_000, bound.maxTicks());
		assertEquals("up to 30 min", bound.describe());
		assertEquals(0, SpawnerStates.remaining(100_000, 0, true, 36_000).maxTicks(), "never negative");
		assertEquals(24_000, SpawnerStates.soonest(List.of(bound, exact)).maxTicks());
		assertEquals(36_000, SpawnerStates.soonest(List.of()).maxTicks());
	}
}
