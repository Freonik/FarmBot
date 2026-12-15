package dev.farmbot.util;

import dev.farmbot.core.BotContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;

import java.util.function.Predicate;

/**
 * A full-strength sword hit on the ground sweeps every living entity within the target's bounding box
 * inflated by (1, 0.25, 1). Swords are not used while anything other than the target and hostile mobs
 * stands there (animals, babies, named/tamed/leashed mobs, players).
 */
public final class SweepGuard {
	private SweepGuard() {
	}

	public static boolean wouldSweepBystanders(BotContext ctx, Entity target) {
		return wouldSweepBystanders(ctx, target, e -> e instanceof Enemy && !e.hasCustomName());
	}

	/**
	 * Same box, with the caller's notion of what may be hit: true if any living entity other than the target
	 * and the bot itself stands in the sweep box and is not {@code fairGame} (a mob farm also protects
	 * neutral mobs that are not angry yet, e.g. zombified piglins or endermen).
	 */
	public static boolean wouldSweepBystanders(BotContext ctx, Entity target, Predicate<Entity> fairGame) {
		var box = target.getBoundingBox().inflate(1.0, 0.25, 1.0);
		for (Entity e : ctx.level().getEntities(target, box, x -> x instanceof LivingEntity && x.isAlive())) {
			if (e == ctx.player()) {
				continue;
			}
			if (!fairGame.test(e)) {
				return true;
			}
		}
		return false;
	}
}
