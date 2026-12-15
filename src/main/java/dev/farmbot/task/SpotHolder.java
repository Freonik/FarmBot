package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * A work task that holds a farm spot (breeze spawners, raid farm, mob farm). While it is the current task,
 * DefendModule and FleeModule ask it where they may move instead of walking freely.
 */
public interface SpotHolder {
	/** True while other modules may only move to cells this task hands out (or not at all). */
	boolean constrainsMovement(BotContext ctx);

	/** True if Defend should leave this entity alone (the task fights it, or it cannot be reached safely). */
	boolean defendIgnores(BotContext ctx, LivingEntity e);

	/** Where Defend may walk to reach {@code target}; null = stay and fight only what is in reach. */
	BlockPos approachCell(BotContext ctx, Vec3 target);

	/** Where to evade a creeper; null = {@link #mayRunAway()} decides. */
	BlockPos evadeCell(BotContext ctx, BlockPos creeper);

	/** With no evade cell: may Defend run away freely (true) or must it stay (false)? */
	boolean mayRunAway();

	/** Where the low-health flee may retreat; null = stay with the shield up. */
	BlockPos retreatCell(BotContext ctx, List<BlockPos> threats);
}
