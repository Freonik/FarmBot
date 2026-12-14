package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;

/** The "deposit" command: walk home and empty the inventory into nearby containers. */
public final class DepositTask extends WorkTask {
	private final DepositProcess process = new DepositProcess();

	public DepositTask(BotCommand command) {
		super(command);
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (ctx.cfg().home == null) {
			return TaskStatus.failed("no home set (use sethome)");
		}
		return TaskStatus.RUNNING;
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		TaskStatus st = process.tick(ctx);
		if (st.state() == TaskStatus.State.DONE) {
			Log.event(Events.Type.DEPOSITED, "items=" + process.deposited() + " containers=" + process.chestsUsed());
			ctx.bot().stats().deposits++;
		}
		return st;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		process.interrupt(ctx);
	}

	@Override
	protected void onResume(BotContext ctx) {
	}

	@Override
	public void stop(BotContext ctx) {
		process.abort(ctx);
	}

	@Override
	public String progress() {
		return process.describe();
	}
}
