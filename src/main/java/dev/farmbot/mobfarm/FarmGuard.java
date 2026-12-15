package dev.farmbot.mobfarm;

/**
 * Guard decisions for the mob-farm zone (Minecraft-free, unit tested). A null zone means no mob-farm task is
 * running: everything is allowed.
 */
public final class FarmGuard {
	/** Using an item while standing this close to the zone counts as using it in the zone (reach + margin). */
	public static final int USE_MARGIN = 8;

	private FarmGuard() {
	}

	/** Starting/continuing to break the block at x,y,z. */
	public static boolean allowBreak(FarmZone zone, String dim, int x, int y, int z) {
		return zone == null || !zone.contains(dim, x, y, z);
	}

	/**
	 * Right-clicking a block ({@code useItemOn}): in the zone only opening a container (chest/barrel, not
	 * sneaking - sneaking would place the held block instead) is allowed; no placing, no buttons, doors or
	 * trapdoors. {@code placed*} is the block next to the clicked face (where a block would go).
	 */
	public static boolean allowUseOn(FarmZone zone, String dim, int x, int y, int z, int px, int py, int pz, boolean container,
			boolean sneaking) {
		if (zone == null || !zone.contains(dim, x, y, z) && !zone.contains(dim, px, py, pz)) {
			return true;
		}
		return container && !sneaking;
	}

	/**
	 * Using the held item into the air ({@code useItem}: buckets, lily pads, spawn eggs, fire charges ...): near
	 * the zone only food/drinks and the shield are allowed.
	 */
	public static boolean allowUseItem(FarmZone zone, String dim, int x, int y, int z, boolean consumableOrShield) {
		if (zone == null || !zone.near(dim, x, y, z, USE_MARGIN)) {
			return true;
		}
		return consumableOrShield;
	}
}
