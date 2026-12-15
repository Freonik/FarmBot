package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * A work task that holds a farm spot (breeze spawners, xp mob farm, raid farm, item mob farm). While it is the
 * current task, FarmBot's Baritone guard, DefendModule and FleeModule ask it what they may do:
 * <ul>
 * <li>{@link #protectsSpot}: Baritone may neither break nor place blocks (also during survival actions);</li>
 * <li>{@link #defendIgnores}: mobs Defend leaves alone (the task fights them, or they cannot be reached
 * without leaving the spot) - never asked for a creeper about to explode ({@link #defendShouldIgnore});</li>
 * <li>{@link #constrainsMovement} and the cells: where Defend/Flee may walk instead of moving freely.</li>
 * </ul>
 * Defaults: no protection, no constraint (normal movement).
 */
public interface SpotHolder {
	/** True while Baritone may neither break nor place blocks (the farm must never be dug through). */
	default boolean protectsSpot(BotContext ctx) {
		return false;
	}

	/** True if Defend should leave this entity alone. */
	boolean defendIgnores(BotContext ctx, LivingEntity e);

	/** True while other modules may only move to cells this task hands out (or not at all). */
	default boolean constrainsMovement(BotContext ctx) {
		return false;
	}

	/** Where Defend may walk to reach {@code target}; null = stay and fight only what is in reach. */
	default BlockPos approachCell(BotContext ctx, Vec3 target) {
		return null;
	}

	/** Where to evade a creeper; null = {@link #mayRunAway()} decides. */
	default BlockPos evadeCell(BotContext ctx, BlockPos creeper) {
		return null;
	}

	/** With no evade cell: may Defend run away freely (true) or must it stay (false)? */
	default boolean mayRunAway() {
		return true;
	}

	/** Where the low-health flee may retreat; null = stay with the shield up. */
	default BlockPos retreatCell(BotContext ctx, List<BlockPos> threats) {
		return null;
	}

	/** The current task as a spot holder, or null. */
	static SpotHolder current(BotContext ctx) {
		return ctx.bot().tasks().current() instanceof SpotHolder h ? h : null;
	}

	/** Defend's check: the current spot holder ignores {@code e}; a creeper about to explode never is ignored. */
	static boolean defendShouldIgnore(BotContext ctx, LivingEntity e) {
		SpotHolder h = current(ctx);
		if (h == null) {
			return false;
		}
		if (e instanceof Creeper c && (c.getSwelling(1.0f) > 0.0f || c.getSwellDir() > 0)) {
			return false;
		}
		return h.defendIgnores(ctx, e);
	}

	/** FarmBot's Baritone guard: the current spot holder forbids breaking and placing. */
	static boolean protectsSpotNow(BotContext ctx) {
		SpotHolder h = current(ctx);
		return h != null && h.protectsSpot(ctx);
	}
}
