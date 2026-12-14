package dev.farmbot.breeze;

/**
 * Drop-edge detection on a block grid. Breezes' wind charges knock the player back, so the bot never
 * fights within {@code radius} blocks (horizontally, square) of a drop of {@code minDrop} or more blocks.
 * Unknown (unloaded) blocks count as air, i.e. as a drop. Minecraft-free.
 */
public final class DropEdge {
	/** Default rule: no fighting within 2 blocks of a drop of 4 or more blocks. */
	public static final int RADIUS = 2;
	public static final int MIN_DROP = 4;
	/** A column at least this high (from the bot's feet up) is a wall that knockback cannot push the bot over. */
	public static final int WALL_HEIGHT = 3;

	/** A view of the world: {@code solid} = has a collision shape (something to stand on or bump into). */
	public interface Grid {
		boolean solid(int x, int y, int z);

		/** Blocks to never stand in or on (lava, fire, magma, powder snow, cactus, any fluid, ...). */
		default boolean hazard(int x, int y, int z) {
			return false;
		}
	}

	private DropEdge() {
	}

	/**
	 * True if any column within {@code radius} (Chebyshev) of (x, z), seen from feet level {@code y}, has no
	 * solid block in the {@code minDrop} blocks below feet level - i.e. stepping (or being pushed) there means
	 * falling at least {@code minDrop} blocks. Columns that are a wall of {@link #WALL_HEIGHT} solid blocks
	 * from feet level up are ignored.
	 */
	public static boolean nearDrop(Grid g, int x, int y, int z, int radius, int minDrop) {
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				int cx = x + dx;
				int cz = z + dz;
				if (isWall(g, cx, y, cz)) {
					continue;
				}
				if (dropBelow(g, cx, y, cz, minDrop) >= minDrop) {
					return true;
				}
			}
		}
		return false;
	}

	public static boolean nearDrop(Grid g, int x, int y, int z) {
		return nearDrop(g, x, y, z, RADIUS, MIN_DROP);
	}

	/**
	 * How far one would fall stepping into column (x, z) at feet level y, capped at {@code limit}: 0 when
	 * the block below feet level is solid.
	 */
	public static int dropBelow(Grid g, int x, int y, int z, int limit) {
		for (int k = 1; k <= limit; k++) {
			if (g.solid(x, y - k, z)) {
				return k - 1;
			}
		}
		return limit;
	}

	static boolean isWall(Grid g, int x, int y, int z) {
		for (int h = 0; h < WALL_HEIGHT; h++) {
			if (!g.solid(x, y + h, z)) {
				return false;
			}
		}
		return true;
	}

	/** A player can stand with feet at (x, y, z): solid, hazard-free floor and two free, hazard-free blocks. */
	public static boolean standable(Grid g, int x, int y, int z) {
		return g.solid(x, y - 1, z) && !g.hazard(x, y - 1, z)
				&& !g.solid(x, y, z) && !g.hazard(x, y, z)
				&& !g.solid(x, y + 1, z) && !g.hazard(x, y + 1, z);
	}

	/** Standable and not near a drop: the only cells the bot fights from or walks to at the spot. */
	public static boolean safeCell(Grid g, int x, int y, int z) {
		return standable(g, x, y, z) && !nearDrop(g, x, y, z);
	}
}
