package dev.farmbot.logic;

/** An axis-aligned block box in one dimension (fields and pens). */
public record Box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String dimension) {
	public static final int MAX_SIDE = 129;

	public Box {
		if (minX > maxX || minY > maxY || minZ > maxZ) {
			throw new IllegalArgumentException("min > max");
		}
		if (dimension == null || dimension.isBlank()) {
			throw new IllegalArgumentException("dimension");
		}
	}

	/** Box spanning two corners (any order), {@code extraY} blocks above and below their Y range. */
	public static Box fromCorners(int x1, int y1, int z1, int x2, int y2, int z2, int extraY, String dimension) {
		return new Box(Math.min(x1, x2), Math.min(y1, y2) - extraY, Math.min(z1, z2),
				Math.max(x1, x2), Math.max(y1, y2) + extraY, Math.max(z1, z2), dimension);
	}

	public static Box around(int x, int y, int z, int radius, int extraY, String dimension) {
		return new Box(x - radius, y - extraY, z - radius, x + radius, y + extraY, z + radius, dimension);
	}

	public boolean contains(int x, int y, int z) {
		return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
	}

	public boolean containsXZ(int x, int z) {
		return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
	}

	/** True if the box is small enough to scan block by block. */
	public boolean reasonable() {
		return maxX - minX + 1 <= MAX_SIDE && maxZ - minZ + 1 <= MAX_SIDE && maxY - minY + 1 <= 32;
	}

	public long volume() {
		return (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
	}

	/** Block coordinates {x, y, z} of the i-th position (x fastest, then z, then y); 0 <= i < volume(). */
	public int[] at(long i) {
		long sx = maxX - minX + 1;
		long sz = maxZ - minZ + 1;
		int x = (int) (i % sx);
		int z = (int) ((i / sx) % sz);
		int y = (int) (i / (sx * sz));
		return new int[] {minX + x, minY + y, minZ + z};
	}

	public int centerX() {
		return (minX + maxX) >> 1;
	}

	public int centerY() {
		return (minY + maxY) >> 1;
	}

	public int centerZ() {
		return (minZ + maxZ) >> 1;
	}

	public String describe() {
		return minX + " " + minY + " " + minZ + " .. " + maxX + " " + maxY + " " + maxZ + " (" + dimension + ")";
	}
}
