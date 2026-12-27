package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.util.Shulkers;

/** {@code stash}: put the loot into a shulker box from the inventory right now (place, fill, pick up). */
public final class StashTask extends WorkTask {
	private ShulkerSession session;

	public StashTask(BotCommand command) {
		super(command);
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (Shulkers.forFill(ctx.player()) < 0) {
			return TaskStatus.failed("no shulker box with free room in my inventory");
		}
		if (!Shulkers.hasStashable(ctx)) {
			return TaskStatus.failed("nothing to stash");
		}
		session = new ShulkerSession(ShulkerSession.Mode.FILL, s -> Shulkers.stashable(ctx, s), 0);
		return TaskStatus.RUNNING;
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		return switch (session.tick(ctx)) {
			case RUNNING -> TaskStatus.RUNNING;
			case DONE -> TaskStatus.done(session.message());
			case FAILED -> TaskStatus.failed(session.message());
		};
	}

	@Override
	protected void onSuspend(BotContext ctx) {
	}

	@Override
	protected void onResume(BotContext ctx) {
	}

	@Override
	public void stop(BotContext ctx) {
		if (session != null && session.leftBehind(ctx) != null) {
			ctx.chat().notifyOwners("Stopped while stashing - the shulker box is still at " + session.leftBehind(ctx).toShortString());
		}
	}

	@Override
	public String progress() {
		return "stashing into a shulker box" + (session == null ? "" : " (" + session.moved() + " stacks)");
	}
}
