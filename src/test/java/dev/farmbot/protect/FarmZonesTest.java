package dev.farmbot.protect;

import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.craft.CraftTask;
import dev.farmbot.raid.RaidConfig;
import dev.farmbot.raid.RaidLogic;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FarmZonesTest {
	private static final String OW = "minecraft:overworld";

	@Test
	void zonesComeFromTheConfigAndStayUntilUnset() {
		FarmBotConfig cfg = new FarmBotConfig();
		assertTrue(FarmZones.fromConfig(cfg).get(FarmZones.RAID).isEmpty());
		assertTrue(FarmZones.fromConfig(cfg).get(FarmZones.MOBFARM).isEmpty());
		cfg.raid.spot = new RaidConfig.Pos(100, 64, -200, OW);
		cfg.raid.chest = new RaidConfig.Pos(120, 64, -200, OW);
		cfg.mobfarm.spot = new dev.farmbot.config.Home(0, 70, 0, OW);
		var zones = FarmZones.fromConfig(cfg);
		assertEquals(2, zones.get(FarmZones.RAID).size());
		assertEquals(1, zones.get(FarmZones.MOBFARM).size());
		FarmZone spot = zones.get(FarmZones.RAID).get(0);
		assertEquals("raid", spot.owner());
		assertEquals(32, spot.radiusXZ());
		assertEquals(16, spot.radiusY());
		assertEquals("mobfarm", zones.get(FarmZones.MOBFARM).get(0).owner());

		// registered without any task: active while idle
		FarmZones.sync(cfg);
		assertNotNull(FarmProtection.zoneAt(FarmProtection.zones(), OW, 100, 64, -200), "idle: zone active");
		assertNotNull(FarmProtection.zoneAt(FarmProtection.zones(), OW, 0, 70, 0));
		// unset (setraidspot clear): only the raid spot goes away
		cfg.raid.spot = null;
		FarmZones.sync(cfg);
		assertNull(FarmProtection.zoneAt(FarmProtection.zones(), OW, 100, 64, -200));
		assertNotNull(FarmProtection.zoneAt(FarmProtection.zones(), OW, 120, 64, -200), "raid chest stays");
		cfg.raid.chest = null;
		cfg.mobfarm.spot = null;
		FarmZones.sync(cfg);
		assertTrue(FarmProtection.zones().stream().noneMatch(z -> z.owner().equals("raid") || z.owner().equals("mobfarm")));
	}

	@Test
	void craftTableNeverNearAZone() {
		List<FarmZone> zones = List.of(new FarmZone("mobfarm", "spot", OW, 0, 64, 0, 24, 16));
		assertTrue(CraftTask.tableSpotForbidden(zones, OW, 1, 64, 1), "inside");
		assertTrue(CraftTask.tableSpotForbidden(zones, OW, 35, 64, 0), "within the 16-block margin");
		assertFalse(CraftTask.tableSpotForbidden(zones, OW, 60, 64, 0));
		assertFalse(CraftTask.tableSpotForbidden(zones, "minecraft:the_nether", 1, 64, 1));
		assertFalse(CraftTask.tableSpotForbidden(List.of(), OW, 1, 64, 1));
	}

	@Test
	void mixinHandlerCheck() {
		List<String> all = List.of("handler$zza000$farmbot$startDestroy", "handler$zza001$farmbot$continueDestroy",
				"handler$zza002$farmbot$destroy", "handler$zza003$farmbot$useItemOn", "handler$zza004$farmbot$useItem", "tick");
		assertTrue(FarmProtection.missingHandlers(all).isEmpty());
		assertEquals(List.of("farmbot$useItem"), FarmProtection.missingHandlers(List.of("a$farmbot$startDestroy",
				"a$farmbot$continueDestroy", "a$farmbot$destroy", "a$farmbot$useItemOn")), "useItemOn does not count as useItem");
		assertEquals(List.of("farmbot$destroy"), FarmProtection.missingHandlers(List.of("x$farmbot$startDestroy",
				"x$farmbot$continueDestroy", "x$farmbot$useItemOn", "x$farmbot$useItem")), "startDestroy does not count as destroy");
		assertEquals(5, FarmProtection.missingHandlers(List.of("tick", "useItemOn")).size(), "no mixin: everything missing");
	}

	@Test
	void menuExceptionOnlyChestsAndBarrelsWithoutABlockInHand() {
		assertTrue(FarmProtection.menuExceptionAllowed(true, false));
		assertFalse(FarmProtection.menuExceptionAllowed(true, true), "a block item in hand would be placed against it");
		assertFalse(FarmProtection.menuExceptionAllowed(false, false), "lectern, furnace, crafting table ...: not allowed");
	}

	@Test
	void spotValidation() {
		assertNull(SpotRules.forbidden(List.of("minecraft:stone", "minecraft:air", "minecraft:glass")));
		for (String bad : List.of("minecraft:farmland", "minecraft:turtle_egg", "minecraft:stone_pressure_plate",
				"minecraft:heavy_weighted_pressure_plate", "minecraft:tripwire", "minecraft:tripwire_hook", "minecraft:big_dripleaf",
				"minecraft:small_dripleaf")) {
			assertEquals(bad, SpotRules.forbidden(List.of("minecraft:stone", bad)), bad);
		}
		assertFalse(SpotRules.triggerSensitive("minecraft:oak_trapdoor"));
	}

	@Test
	void raidWithAnUnreadableBar() {
		// bar unreadable (NONE) but raiders in reach while holding the spot: fight from any holding phase
		for (RaidLogic.Phase p : List.of(RaidLogic.Phase.SETTLE, RaidLogic.Phase.DRINK, RaidLogic.Phase.TRIGGER, RaidLogic.Phase.ARMED)) {
			var s = RaidLogic.next(p, inputs(RaidLogic.Bar.NONE, 3, 10, true, 0, false));
			assertEquals(RaidLogic.Phase.FIGHT, s.next(), p.name());
			assertEquals(dev.farmbot.raid.RaidEvents.Type.RAID_STARTED, s.event());
		}
		var resumed = RaidLogic.next(RaidLogic.Phase.COOLDOWN, inputs(RaidLogic.Bar.NONE, 2, 10, true, 0, false));
		assertEquals(RaidLogic.Phase.FIGHT, resumed.next(), "wave 2 after a premature end");
		assertEquals("resumed", resumed.reason());
		assertEquals(RaidLogic.Phase.FIGHT, RaidLogic.next(RaidLogic.Phase.LOOT, inputs(RaidLogic.Bar.NONE, 2, 10, true, 0, false)).next());
		// quiet end counted from the last raider, 20 s when the bar cannot be read
		assertEquals(RaidLogic.Phase.FIGHT, RaidLogic.next(RaidLogic.Phase.FIGHT, inputs(RaidLogic.Bar.NONE, 0, 5000, false, 399, false)).next());
		assertEquals(RaidLogic.Phase.LOOT, RaidLogic.next(RaidLogic.Phase.FIGHT, inputs(RaidLogic.Bar.NONE, 0, 5000, false, 400, false)).next());
		assertEquals(RaidLogic.Phase.LOOT, RaidLogic.next(RaidLogic.Phase.FIGHT, inputs(RaidLogic.Bar.NONE, 0, 5000, false, 100, true)).next(),
				"readable bar: 5 s");
		// SETTLE waits for raiders that are not in reach, but not forever
		assertEquals(RaidLogic.Phase.SETTLE, RaidLogic.next(RaidLogic.Phase.SETTLE, inputs(RaidLogic.Bar.NONE, 2, 2399, false, 0, true)).next());
		var timeout = RaidLogic.next(RaidLogic.Phase.SETTLE, inputs(RaidLogic.Bar.NONE, 2, 2400, false, 0, true));
		assertEquals(RaidLogic.Phase.DONE, timeout.next());
		// never drink with raiders near
		assertEquals(RaidLogic.Phase.SETTLE, RaidLogic.next(RaidLogic.Phase.DRINK, inputs(RaidLogic.Bar.NONE, 1, 10, false, 0, true)).next());
	}

	private static RaidLogic.Inputs inputs(RaidLogic.Bar bar, int raiders, long phaseTicks, boolean inReach, long sinceRaider,
			boolean readable) {
		return new RaidLogic.Inputs(true, RaidLogic.Omen.NONE, bar, raiders, false, 3, phaseTicks, 1200, 900, 100, false, false, false,
				false, inReach, sinceRaider, readable);
	}
}
