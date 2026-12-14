package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Enemy;

import java.util.Comparator;
import java.util.List;

/** Finds hostile mobs around the bot (client-side view). */
public final class Threats {
	private Threats() {
	}

	public static boolean isHostile(Entity e) {
		if (!(e instanceof Enemy) || !(e instanceof LivingEntity le) || !le.isAlive() || e.isRemoved()) {
			return false;
		}
		// Neutral mobs (endermen, zombified piglins, ...) only count when they are aggressive.
		if (e instanceof NeutralMob) {
			return e instanceof Mob m && m.isAggressive();
		}
		return true;
	}

	/** Hostiles within {@code radius} blocks, nearest first. */
	public static List<LivingEntity> near(BotContext ctx, double radius) {
		var player = ctx.player();
		List<Entity> found = ctx.level().getEntities(player, player.getBoundingBox().inflate(radius), Threats::isHostile);
		double r2 = radius * radius;
		return found.stream()
				.filter(e -> e.distanceToSqr(player) <= r2)
				.map(e -> (LivingEntity) e)
				.sorted(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
				.toList();
	}
}
