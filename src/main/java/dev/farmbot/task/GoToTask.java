package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.core.BlockPos;

/** Walks to a position (home, or the owner for "come"). */
public final class GoToTask extends WorkTask {
	private static final int MAX_RETRIES = 3;

	private final BlockPos target;
	private final int range;
	private final String label;
	private long issuedTick;
	private int retries;
	private long startTick;

	public GoToTask(BotCommand command, BlockPos target, int range, String label) {
		super(command);
		this.target = target.immutable();
		this.range = range;
		this.label = label;
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		startTick = ctx.tick();
		if (arrived(ctx)) {
			return TaskStatus.done("already at " + label);
		}
		return issue(ctx) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
	}

	private boolean issue(BotContext ctx) {
		issuedTick = ctx.tick();
		return range <= 0 ? BaritoneBridge.goTo(target) : BaritoneBridge.goNear(target, range);
	}

	private boolean arrived(BotContext ctx) {
		return ctx.player().position().distanceToSqr(target.getX() + 0.5, target.getY(), target.getZ() + 0.5)
				<= (range + 1.5) * (range + 1.5);
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		if (arrived(ctx)) {
			return TaskStatus.done("arrived at " + label);
		}
		if (ctx.tick() - issuedTick > 40 && !BaritoneBridge.isGoalActive()) {
			if (++retries > MAX_RETRIES) {
				return TaskStatus.failed("cannot find a path to " + label);
			}
			issue(ctx);
		}
		if (ctx.tick() - startTick > ctx.cfg().taskStallSeconds * 20L) {
			return TaskStatus.failed("timed out walking to " + label);
		}
		return TaskStatus.RUNNING;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		issue(ctx);
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	public String progress() {
		return "to " + label + " " + target.toShortString();
	}
}
