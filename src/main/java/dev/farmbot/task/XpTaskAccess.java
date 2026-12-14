package dev.farmbot.task;

import dev.farmbot.core.BotContext;

/**
 * Lets a task outside this package run another {@link WorkTask} as a sub-task (the XP task drives a
 * {@link MineTask}) with the same suspend/resume semantics the {@link TaskManager} uses.
 */
public final class XpTaskAccess {
	private XpTaskAccess() {
	}

	/** Stops the sub-task's movement now, keeping its progress (no-op if already suspended). */
	public static void suspend(WorkTask t, BotContext ctx) {
		t.suspend(ctx);
	}

	/** Continues a suspended sub-task (no-op if it is not suspended). */
	public static void resume(WorkTask t, BotContext ctx) {
		t.resume(ctx);
	}
}
