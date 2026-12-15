package dev.farmbot.mobfarm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FarmZoneGuardTest {
	private static final String OW = "minecraft:overworld";
	private static final FarmZone ZONE = FarmZone.of(OW, 100, 64, -50, new int[] {130, 60, -50}, 24, 16);
	private static final FarmZone NO_CHEST = FarmZone.of(OW, 100, 64, -50, null, 24, 16);

	@Test
	void zoneAroundSpotAndChest() {
		assertTrue(ZONE.contains(OW, 100, 64, -50));
		assertTrue(ZONE.contains(OW, 124, 80, -26), "corner of the spot box");
		assertTrue(ZONE.contains(OW, 76, 48, -74));
		assertFalse(ZONE.contains(OW, 100, 81, -50), "17 above");
		assertFalse(ZONE.contains(OW, 100, 64, -75), "25 north");
		assertTrue(ZONE.contains(OW, 154, 60, -50), "24 east of the chest");
		assertFalse(ZONE.contains(OW, 155, 60, -50));
		assertFalse(NO_CHEST.contains(OW, 140, 64, -50), "no chest: only the spot");
		assertFalse(ZONE.contains("minecraft:the_nether", 100, 64, -50), "other dimension");
		assertFalse(ZONE.contains(null, 100, 64, -50));
		assertTrue(ZONE.near(OW, 100, 64, -80, 8));
		assertFalse(ZONE.near(OW, 100, 64, -83, 8));
	}

	@Test
	void breakGuard() {
		assertTrue(FarmGuard.allowBreak(null, OW, 100, 64, -50), "no mob farm task");
		assertFalse(FarmGuard.allowBreak(ZONE, OW, 100, 63, -50));
		assertFalse(FarmGuard.allowBreak(ZONE, OW, 130, 61, -50), "next to the chest");
		assertTrue(FarmGuard.allowBreak(ZONE, OW, 200, 64, -50), "far away");
		assertTrue(FarmGuard.allowBreak(ZONE, "minecraft:the_end", 100, 63, -50));
	}

	@Test
	void useOnGuard() {
		// opening the mob chest is fine, sneak-clicking it (would place the held block) is not
		assertTrue(FarmGuard.allowUseOn(ZONE, OW, 130, 60, -50, 130, 61, -50, true, false));
		assertFalse(FarmGuard.allowUseOn(ZONE, OW, 130, 60, -50, 130, 61, -50, true, true));
		// placing on / using any other block in the zone (buttons, doors, trapdoors, placing blocks)
		assertFalse(FarmGuard.allowUseOn(ZONE, OW, 100, 63, -50, 100, 64, -50, false, false));
		// clicked outside, but the placed block would land inside the zone
		assertFalse(FarmGuard.allowUseOn(ZONE, OW, 124, 64, -25, 124, 64, -26, false, false));
		// outside / no task
		assertTrue(FarmGuard.allowUseOn(ZONE, OW, 300, 64, 0, 300, 65, 0, false, false));
		assertTrue(FarmGuard.allowUseOn(null, OW, 100, 63, -50, 100, 64, -50, false, true));
	}

	@Test
	void useItemGuard() {
		assertTrue(FarmGuard.allowUseItem(ZONE, OW, 100, 64, -50, true), "food / shield");
		assertFalse(FarmGuard.allowUseItem(ZONE, OW, 100, 64, -50, false), "bucket, block, spawn egg");
		assertFalse(FarmGuard.allowUseItem(ZONE, OW, 100, 64, -80, false), "within reach of the zone edge");
		assertTrue(FarmGuard.allowUseItem(ZONE, OW, 100, 64, -90, false), "well outside");
		assertTrue(FarmGuard.allowUseItem(null, OW, 100, 64, -50, false));
	}
}
