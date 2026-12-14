package dev.farmbot.logic;

/**
 * The protected area around home: a box of {@code radius} blocks horizontally and vertically
 * (at least 3 vertically) around the home position. FarmBot never lets Baritone break blocks there.
 */
public final class HomeZone {
	private HomeZone() {
	}

	public static boolean contains(int homeX, int homeY, int homeZ, int radius, int x, int y, int z) {
		int r = Math.max(0, radius);
		int ry = Math.max(3, r);
		return Math.abs((long) x - homeX) <= r && Math.abs((long) z - homeZ) <= r && Math.abs((long) y - homeY) <= ry;
	}
}
