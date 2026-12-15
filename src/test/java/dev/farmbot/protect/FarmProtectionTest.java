package dev.farmbot.protect;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FarmProtectionTest {
	private static final String OW = "minecraft:overworld";
	private final FarmZone spot = new FarmZone("raid", "spot", OW, 100, 64, -200, 32, 16);
	private final FarmZone chest = new FarmZone("raid", "chest", OW, 200, 70, -200, 8, 8);
	private final List<FarmZone> zones = List.of(spot, chest);

	@Test
	void containment() {
		assertTrue(spot.contains(OW, 100, 64, -200));
		assertTrue(spot.contains(OW, 132, 80, -232), "edges are inside");
		assertFalse(spot.contains(OW, 133, 64, -200));
		assertFalse(spot.contains(OW, 100, 81, -200));
		assertFalse(spot.contains(OW, 100, 47, -200));
		assertFalse(spot.contains("minecraft:the_nether", 100, 64, -200), "other dimension");
		assertSame(chest, FarmProtection.zoneAt(zones, OW, 205, 72, -195));
		assertNull(FarmProtection.zoneAt(zones, OW, 160, 64, -200));
		assertTrue(FarmProtection.nearAny(zones, OW, 145.0, 64, -200), "within the approach margin");
		assertFalse(FarmProtection.nearAny(zones, OW, 150.0, 64, -260));
		assertThrows(IllegalArgumentException.class, () -> new FarmZone("x", "y", OW, 0, 0, 0, -1, 1));
	}

	@Test
	void guardDecision() {
		// placing against a block inside the zone, or into it from outside: blocked
		assertSame(spot, FarmProtection.decideUseOn(zones, OW, 110, 63, -200, 110, 64, -200, false));
		assertSame(spot, FarmProtection.decideUseOn(zones, OW, 133, 64, -200, 132, 64, -200, false), "placed block lands inside");
		// opening a chest/menu block in the zone is allowed (vanilla opens it instead of placing)
		assertNull(FarmProtection.decideUseOn(zones, OW, 200, 70, -200, 200, 71, -200, true));
		// far away: allowed
		assertNull(FarmProtection.decideUseOn(zones, OW, 0, 64, 0, 0, 65, 0, false));
		assertNull(FarmProtection.decideUseOn(List.of(), OW, 100, 64, -200, 100, 65, -200, false), "no zones: no guard");
		assertEquals("FARMBOT_EVENT RAID_PROTECT_BLOCKED zone=spot what=break_stone_at_1,2,3",
				FarmProtection.eventLine(spot, "break stone at 1,2,3"));
	}

	@Test
	void debugCommandsDoNotExistWithoutTheE2eProperty() {
		assertNull(System.getProperty("farmbot.e2e"));
		assertFalse(ProtectDebug.enabled());
		assertFalse(ProtectDebug.handle(null, "debug break 1 2 3", null), "not a command in normal play");
		assertFalse(ProtectDebug.handle(null, "debug place 1 2 3", null));
	}
}
