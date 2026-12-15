package dev.farmbot.protect;

/**
 * A protected farm area: a box of {@code radiusXZ} blocks horizontally and {@code radiusY} vertically
 * around a center, in one dimension. Minecraft-free.
 *
 * @param owner       feature that registered it ("raid", "mobfarm", ...); also the event prefix
 * @param name        what it protects ("spot", "chest") for messages
 */
public record FarmZone(String owner, String name, String dimension, int x, int y, int z, int radiusXZ, int radiusY) {
	public FarmZone {
		if (radiusXZ < 0 || radiusY < 0) {
			throw new IllegalArgumentException("negative radius");
		}
	}

	/** Block (bx, by, bz) is inside the zone. */
	public boolean contains(String dim, int bx, int by, int bz) {
		return dimension.equals(dim) && Math.abs((long) bx - x) <= radiusXZ && Math.abs((long) bz - z) <= radiusXZ
				&& Math.abs((long) by - y) <= radiusY;
	}

	/** A position is inside the zone grown by {@code margin} blocks in every direction. */
	public boolean near(String dim, double px, double py, double pz, int margin) {
		return dimension.equals(dim) && Math.abs(px - (x + 0.5)) <= radiusXZ + margin + 0.5
				&& Math.abs(pz - (z + 0.5)) <= radiusXZ + margin + 0.5 && Math.abs(py - y) <= radiusY + margin + 0.5;
	}

	public String describe() {
		return owner + " " + name + " zone around " + x + " " + y + " " + z + " (" + radiusXZ + "/" + radiusY + ")";
	}
}
