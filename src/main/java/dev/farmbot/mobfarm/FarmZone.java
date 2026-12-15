package dev.farmbot.mobfarm;

/**
 * The protected zone of a mob farm (Minecraft-free, unit tested): boxes of {@code radius} blocks horizontally
 * and {@code height} blocks vertically around the spot and (if set) around the mob chest, in one dimension.
 * Nothing in it is ever broken or placed by the bot while the mob-farm task runs.
 */
public record FarmZone(String dimension, int sx, int sy, int sz, boolean hasChest, int cx, int cy, int cz, int radius, int height) {
	public static FarmZone of(String dimension, int sx, int sy, int sz, int[] chest, int radius, int height) {
		return chest == null ? new FarmZone(dimension, sx, sy, sz, false, 0, 0, 0, radius, height)
				: new FarmZone(dimension, sx, sy, sz, true, chest[0], chest[1], chest[2], radius, height);
	}

	public boolean contains(String dim, int x, int y, int z) {
		return near(dim, x, y, z, 0);
	}

	/** Inside the zone grown by {@code margin} blocks in every direction. */
	public boolean near(String dim, int x, int y, int z, int margin) {
		if (dim == null || !dim.equals(dimension)) {
			return false;
		}
		return inBox(sx, sy, sz, x, y, z, margin) || hasChest && inBox(cx, cy, cz, x, y, z, margin);
	}

	private boolean inBox(int bx, int by, int bz, int x, int y, int z, int margin) {
		long r = (long) radius + margin;
		long h = (long) height + margin;
		return Math.abs((long) x - bx) <= r && Math.abs((long) z - bz) <= r && Math.abs((long) y - by) <= h;
	}

	public String describe() {
		return "±" + radius + "/" + height + " around " + sx + "," + sy + "," + sz + (hasChest ? " and " + cx + "," + cy + "," + cz : "");
	}
}
