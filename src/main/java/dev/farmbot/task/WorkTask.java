package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;

/**
 * A long-running job (mining, walking home, ...). Exactly one runs at a time. Survival modules can
 * {@link #suspend} it at any tick; it must then stop all movement immediately and later continue
 * from where it was on {@link #resume}.
 */
public abstract class WorkTask {
	protected final BotCommand command;
	private boolean suspended;

	protected WorkTask(BotCommand command) {
		this.command = command;
	}

	public BotCommand command() {
		return command;
	}

	public String name() {
		return command.describe();
	}

	/** Starts the task; return a non-RUNNING status to finish immediately (e.g. validation failure). */
	public abstract TaskStatus start(BotContext ctx);

	/** Called every tick while not suspended. */
	public abstract TaskStatus tick(BotContext ctx);

	/** Stop movement now, keep progress. */
	protected abstract void onSuspend(BotContext ctx);

	/** Continue after a suspension. */
	protected abstract void onResume(BotContext ctx);

	/** Final cleanup (always called once when the task ends for any reason). */
	public abstract void stop(BotContext ctx);

	/** Short progress text for status/HUD, e.g. "3/10 diamond". */
	public abstract String progress();

	/** True if this task is a resource gathering job that the auto-deposit may interrupt. */
	public boolean gathers() {
		return false;
	}

	/**
	 * True for tasks in fields/pens: Baritone may not break or place blocks and avoids jumping
	 * (no trampling, no broken fences).
	 */
	public boolean gentle() {
		return false;
	}

	public final boolean isSuspended() {
		return suspended;
	}

	final void suspend(BotContext ctx) {
		if (!suspended) {
			suspended = true;
			onSuspend(ctx);
		}
	}

	final void resume(BotContext ctx) {
		if (suspended) {
			suspended = false;
			onResume(ctx);
		}
	}
}
