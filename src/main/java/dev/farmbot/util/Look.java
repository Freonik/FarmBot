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
		p.setYRot(yaw);
		p.setXRot(pitch);
		p.setYHeadRot(yaw);
	}
}
