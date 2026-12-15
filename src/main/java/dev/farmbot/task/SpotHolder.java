package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import net.minecraft.world.entity.LivingEntity;

/**
 * A work task that stands at a farm spot (the xp mob farm, the item mob farm). Read every tick through
 * {@link dev.farmbot.xp.XpGuard#protectsSpot} (FarmBot's Baritone guard: no breaking or placing, also during
 * survival actions) and {@link dev.farmbot.xp.XpGuard#defendShouldIgnore} (DefendModule).
 */
public interface SpotHolder {
	/** True while Baritone may neither break nor place blocks (the farm must never be dug through). */
	boolean protectsSpot(BotContext ctx);

	/**
	 * True if DefendModule must leave this mob alone (it would walk off the spot toward it, or the task fights
	 * it itself). Never asked for a creeper that is about to explode.
	 */
	boolean defendShouldIgnore(BotContext ctx, LivingEntity e);
}
