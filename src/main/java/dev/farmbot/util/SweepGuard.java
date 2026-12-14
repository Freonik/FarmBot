package dev.farmbot.util;

import dev.farmbot.core.BotContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;

/**
 * A full-strength sword hit on the ground sweeps every living entity within the target's bounding box
 * inflated by (1, 0.25, 1). Swords are not used while anything other than the target and hostile mobs
 * stands there (animals, babies, named/tamed/leashed mobs, players).
 */
public final class SweepGuard {
	private SweepGuard() {
	}

	public static boolean wouldSweepBystanders(BotContext ctx, Entity target) {
		var box = target.getBoundingBox().inflate(1.0, 0.25, 1.0);
		for (Entity e : ctx.level().getEntities(target, box, x -> x instanceof LivingEntity && x.isAlive())) {
			if (e == ctx.player()) {
				continue;
			}
			if (!(e instanceof Enemy) || e.hasCustomName()) {
				return true;
			}
		}
		return false;
	}
}
