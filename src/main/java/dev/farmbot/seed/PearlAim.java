package dev.farmbot.seed;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Aim for an ender pearl so its arc passes through a target point (an end gateway block, which has no
 * collision): simulates the vanilla projectile (speed 1.5, drag 0.99, gravity 0.03 per tick) for each
 * pitch and keeps the one that comes closest, if close enough and nothing solid is in the way.
 */
public final class PearlAim {
	private static final double SPEED = 1.5;
	private static final double MAX_MISS = 0.3;

	private PearlAim() {
	}

	/** @return {yaw, pitch} in degrees, or null if no throw from here reaches the target */
	public static float[] solve(Level level, LocalPlayer p, Vec3 target) {
		Vec3 start = new Vec3(p.getX(), p.getEyeY() - 0.1, p.getZ());
		double dx = target.x - start.x, dz = target.z - start.z;
		float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
		float bestPitch = 0;
		double bestMiss = Double.MAX_VALUE;
		for (float pitch = -80f; pitch <= 80f; pitch += 0.25f) {
			double miss = miss(level, p, start, yaw, pitch, target);
			if (miss < bestMiss) {
				bestMiss = miss;
				bestPitch = pitch;
			}
		}
		return bestMiss <= MAX_MISS ? new float[] {yaw, bestPitch} : null;
	}

	/** Closest approach to the target before the pearl hits something (MAX_VALUE if blocked first). */
	static double miss(Level level, LocalPlayer p, Vec3 start, float yaw, float pitch, Vec3 target) {
		double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
		Vec3 v = new Vec3(-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), Math.cos(yr) * Math.cos(pr)).scale(SPEED);
		Vec3 pos = start;
		double best = Double.MAX_VALUE;
		for (int t = 0; t < 60; t++) {
			Vec3 next = pos.add(v);
			double d = segmentDistance(pos, next, target);
			if (d < best) {
				best = d;
			}
			if (best <= MAX_MISS) {
				return best; // reached the gateway cell before anything else
			}
			if (level.clip(new ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).getType() != HitResult.Type.MISS) {
				return Double.MAX_VALUE;
			}
			pos = next;
			v = new Vec3(v.x * 0.99, v.y * 0.99 - 0.03, v.z * 0.99);
			if (pos.y < target.y - 20) {
				break;
			}
		}
		return best;
	}

	static double segmentDistance(Vec3 a, Vec3 b, Vec3 p) {
		Vec3 ab = b.subtract(a);
		double len = ab.lengthSqr();
		double t = len == 0 ? 0 : Math.max(0, Math.min(1, p.subtract(a).dot(ab) / len));
		return a.add(ab.scale(t)).distanceTo(p);
	}
}
