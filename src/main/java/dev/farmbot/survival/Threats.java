package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.spider.Spider;

import java.util.Comparator;
import java.util.List;

/** Finds hostile mobs around the bot (client-side view). */
public final class Threats {
	private Threats() {
	}

	/**
	 * Mobs that leave players alone until provoked: neutral mobs (endermen, zombified piglins),
	 * piglins (attacking one angers the whole group) and spiders (neutral in daylight).
	 */
	public static boolean neutralUntilProvoked(Entity e) {
		return e instanceof NeutralMob || e instanceof AbstractPiglin || e instanceof Spider;
	}

	public static boolean isHostile(Entity e, LivingEntity self) {
		if (!(e instanceof Enemy) || !(e instanceof LivingEntity le) || !le.isAlive() || e.isRemoved()) {
			return false;
		}
		if (e instanceof net.minecraft.world.entity.monster.Shulker) {
			// shulkers never move and hide in their shells: chasing them all over an End City never ends.
			// Their bullets are blocked with the shield (ShieldGuard); only one right next to the bot is fought.
			return self != null && e.distanceToSqr(self) <= 16;
		}
		if (neutralUntilProvoked(e)) {
			boolean aggressive = e instanceof Mob m && m.isAggressive();
			return aggressive || (self != null && self.getLastHurtByMob() == e);
		}
		return true;
	}

	/** Hostiles within {@code radius} blocks, nearest first. */
	public static List<LivingEntity> near(BotContext ctx, double radius) {
		var player = ctx.player();
		List<Entity> found = ctx.level().getEntities(player, player.getBoundingBox().inflate(radius), e -> isHostile(e, player));
		double r2 = radius * radius;
		return found.stream()
				.filter(e -> e.distanceToSqr(player) <= r2)
				.map(e -> (LivingEntity) e)
				.sorted(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
				.toList();
	}
}
