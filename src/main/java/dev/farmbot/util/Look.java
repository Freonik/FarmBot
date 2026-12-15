package dev.farmbot.util;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

/** Turns the player's view toward a point (plain rotation; no smoothing or randomisation). */
public final class Look {
	private Look() {
	}

	public static void at(LocalPlayer p, Vec3 target) {
		Vec3 eye = p.getEyePosition();
		double dx = target.x - eye.x;
		double dy = target.y - eye.y;
		double dz = target.z - eye.z;
		double horizontal = Math.sqrt(dx * dx + dz * dz);
		if (horizontal < 1.0e-6 && Math.abs(dy) < 1.0e-6) {
			return;
		}
		float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
		float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
		if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
			return;
		}
		pitch = Math.max(-90f, Math.min(90f, pitch));
		// never stare at an enderman's eyes (any module: defence, deposit, pickup ...): keep the current rotation
		// instead, or look at the ground if even that would stare
		java.util.List<dev.farmbot.mobfarm.EnderSafety.V> heads = endermanHeads(p);
		if (!heads.isEmpty()) {
			dev.farmbot.mobfarm.EnderSafety.V e = new dev.farmbot.mobfarm.EnderSafety.V(eye.x, eye.y, eye.z);
			if (!dev.farmbot.mobfarm.EnderSafety.safeView(e, dev.farmbot.mobfarm.EnderSafety.view(yaw, pitch), heads)) {
				if (!dev.farmbot.mobfarm.EnderSafety.safeView(e, dev.farmbot.mobfarm.EnderSafety.view(p.getYRot(), p.getXRot()), heads)) {
					float[] idle = dev.farmbot.mobfarm.EnderSafety.idleLook(e, p.getYRot(), heads);
					p.setYRot(idle[0]);
					p.setXRot(idle[1]);
					p.setYHeadRot(idle[0]);
				}
				return;
			}
		}
		p.setYRot(yaw);
		p.setXRot(pitch);
		p.setYHeadRot(yaw);
	}

	/** Eye positions of living endermen within 64 blocks. */
	static java.util.List<dev.farmbot.mobfarm.EnderSafety.V> endermanHeads(LocalPlayer p) {
		java.util.List<dev.farmbot.mobfarm.EnderSafety.V> out = new java.util.ArrayList<>();
		try {
			for (var e : p.level().getEntitiesOfClass(net.minecraft.world.entity.monster.Enderman.class,
					p.getBoundingBox().inflate(dev.farmbot.mobfarm.EnderSafety.RANGE), x -> x.isAlive() && !x.isRemoved())) {
				out.add(new dev.farmbot.mobfarm.EnderSafety.V(e.getX(), e.getEyeY(), e.getZ()));
			}
		} catch (RuntimeException | LinkageError ignored) {
			// no level yet: nothing to avoid
		}
		return out;
	}
}
