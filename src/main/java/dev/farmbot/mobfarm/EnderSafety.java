package dev.farmbot.mobfarm;

import java.util.List;

/**
 * Enderman stare geometry (Minecraft-free, unit tested). Vanilla 26.x: an enderman gets angry when a player
 * within its follow range looks at its eyes: {@code dot(view, toEyes) > 1 - 0.025 / distance} (and the eyes are
 * visible). FarmBot uses a four times wider cone ({@link #TOLERANCE}) and ignores walls, so it never comes close.
 * Directions use Minecraft's convention: yaw 0 = +Z (south), -90 = +X; pitch 90 = straight down.
 */
public final class EnderSafety {
	/** Vanilla uses 0.025. */
	public static final double TOLERANCE = 0.1;
	/** Endermen further away than this are not considered (their follow range is 64). */
	public static final double RANGE = 64.0;

	private EnderSafety() {
	}

	public record V(double x, double y, double z) {
		V minus(V o) {
			return new V(x - o.x, y - o.y, z - o.z);
		}

		double length() {
			return Math.sqrt(x * x + y * y + z * z);
		}
	}

	/** Unit view vector of a rotation in degrees (same formula as Entity#calculateViewVector). */
	public static V view(float yawDeg, float pitchDeg) {
		double yaw = Math.toRadians(yawDeg);
		double pitch = Math.toRadians(pitchDeg);
		double cp = Math.cos(pitch);
		return new V(-Math.sin(yaw) * cp, -Math.sin(pitch), Math.cos(yaw) * cp);
	}

	/** True if looking from {@code eye} along unit vector {@code view} could anger an enderman with eyes at {@code head}. */
	public static boolean stares(V eye, V view, V head) {
		V d = head.minus(eye);
		double len = d.length();
		if (len < 1.0e-6) {
			return true;
		}
		if (len > RANGE) {
			return false;
		}
		double dot = (view.x() * d.x() + view.y() * d.y() + view.z() * d.z()) / len;
		return dot > 1.0 - TOLERANCE / len;
	}

	/** True if no listed enderman head is stared at while looking from {@code eye} toward {@code aim}. */
	public static boolean safeAim(V eye, V aim, List<V> heads) {
		V d = aim.minus(eye);
		double len = d.length();
		if (len < 1.0e-6) {
			return false;
		}
		V view = new V(d.x() / len, d.y() / len, d.z() / len);
		return safeView(eye, view, heads);
	}

	public static boolean safeView(V eye, V view, List<V> heads) {
		for (V h : heads) {
			if (stares(eye, view, h)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Idle rotation {yaw, pitch}: looking at the ground (straight down) unless that stares at an enderman (one
	 * standing below the spot), then 60 degrees down in the four directions, then straight up; straight down if
	 * none is safe.
	 */
	public static float[] idleLook(V eye, float yaw, List<V> heads) {
		float[][] candidates = {
				{yaw, 90f}, {yaw, 60f}, {yaw + 90f, 60f}, {yaw + 180f, 60f}, {yaw + 270f, 60f}, {yaw, -90f}
		};
		for (float[] c : candidates) {
			if (safeView(eye, view(c[0], c[1]), heads)) {
				return new float[] {wrap(c[0]), c[1]};
			}
		}
		return new float[] {wrap(yaw), 90f};
	}

	static float wrap(float deg) {
		float d = deg % 360f;
		if (d >= 180f) {
			d -= 360f;
		}
		if (d < -180f) {
			d += 360f;
		}
		return d;
	}
}
