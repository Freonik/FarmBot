package dev.farmbot.task;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;

/** Runs at most one {@link WorkTask}; survival modules suspend it through {@link #tick}. */
public final class TaskManager {
	/** Ticks without survival activity before a suspended task resumes. */
	private static final int RESUME_DELAY = 10;

	private WorkTask current;
	private ReplyTarget owner = ReplyTarget.LOCAL;
	private long calmSince = -1;
	private String lastResult = "";

	public WorkTask current() {
		return current;
	}

	public ReplyTarget owner() {
		return owner;
	}

	public String lastResult() {
		return lastResult;
	}

	public void start(BotContext ctx, WorkTask task, ReplyTarget replyTo) {
		if (current != null) {
			end(ctx, TaskStatus.failed("cancelled: replaced by '" + task.name() + "'"));
		}
		current = task;
		owner = replyTo;
		calmSince = -1;
		Log.event(Events.Type.TASK_STARTED, task.name());
		TaskStatus st;
		try {
			st = task.start(ctx);
		} catch (RuntimeException | LinkageError e) {
			Log.error("task start failed: " + task.name(), e);
			st = TaskStatus.failed("internal error: " + e);
		}
		if (st.state() != TaskStatus.State.RUNNING) {
			end(ctx, st);
		} else {
			ctx.chat().reply(replyTo, "Started: " + task.name());
		}
	}

	/** Cancels the current task (if any) with the given reason. */
	public void cancel(BotContext ctx, String reason) {
		if (current != null) {
			end(ctx, TaskStatus.failed("cancelled: " + reason));
		}
	}

	/** Drops the task without any game interaction (used on disconnect). */
	public void reset(String reason) {
		if (current != null) {
			Log.event(Events.Type.TASK_FAILED, current.name() + " reason=cancelled: " + reason);
			lastResult = current.name() + " cancelled: " + reason;
		}
		current = null;
		owner = ReplyTarget.LOCAL;
	}

	/** Suspends the running task right now (called before survival modules act in the same tick). */
	public void suspendNow(BotContext ctx) {
		WorkTask t = current;
		if (t == null) {
			return;
		}
		calmSince = -1;
		try {
			t.suspend(ctx);
		} catch (RuntimeException | LinkageError e) {
			Log.error("task '" + t.name() + "' failed to suspend", e);
			if (current == t) {
				end(ctx, TaskStatus.failed("internal error: " + e));
			}
		}
	}

	/**
	 * @param survivalBusy true while any survival module needs the bot (task is suspended meanwhile)
	 */
	public void tick(BotContext ctx, boolean survivalBusy) {
		WorkTask t = current;
		if (t == null) {
			return;
		}
		try {
			if (survivalBusy) {
				calmSince = -1;
				t.suspend(ctx);
				return;
			}
			if (t.isSuspended()) {
				if (calmSince < 0) {
					calmSince = ctx.tick();
				}
				if (ctx.tick() - calmSince < RESUME_DELAY) {
					return;
				}
				t.resume(ctx);
			}
			TaskStatus st = t.tick(ctx);
			if (st.state() != TaskStatus.State.RUNNING && current == t) {
				end(ctx, st);
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("task '" + t.name() + "' crashed", e);
			if (current == t) {
				end(ctx, TaskStatus.failed(e instanceof LinkageError
						? "incompatible Baritone/Minecraft version: " + e : "internal error: " + e));
			}
		}
	}

	private void end(BotContext ctx, TaskStatus st) {
		WorkTask t = current;
		ReplyTarget to = owner;
		current = null;
		owner = ReplyTarget.LOCAL;
		if (t == null) {
			return;
		}
		try {
			t.stop(ctx);
		} catch (RuntimeException | LinkageError e) {
			Log.error("task stop failed: " + t.name(), e);
		}
		String progress;
		try {
			progress = t.progress();
		} catch (RuntimeException | LinkageError e) {
			progress = "";
		}
		if (st.state() == TaskStatus.State.DONE) {
			Log.event(Events.Type.TASK_DONE, t.name() + (st.message().isEmpty() ? "" : " " + st.message()));
			lastResult = "done: " + t.name() + " " + st.message();
			ctx.chat().reply(to, "Done: " + t.name() + (st.message().isEmpty() ? "" : " - " + st.message()));
			dev.farmbot.craft.CraftFeature.afterTask(ctx, t, st, to);
		} else {
			Log.event(Events.Type.TASK_FAILED, t.name() + " reason=" + st.message());
			lastResult = "failed: " + t.name() + " (" + st.message() + ")";
			ctx.chat().reply(to, "Stopped: " + t.name() + " - " + st.message()
					+ (progress.isEmpty() ? "" : " [" + progress + "]"));
			if (st.noTool() && !dev.farmbot.craft.CraftFeature.afterTask(ctx, t, st, to) && ctx.cfg().home != null && ctx.inHomeDimension()) {
				var h = ctx.cfg().home;
				ctx.chat().reply(to, "No usable tool left - going home and waiting.");
				start(ctx, new GoToTask(dev.farmbot.logic.BotCommand.of(dev.farmbot.logic.BotCommand.Type.HOME),
						new net.minecraft.core.BlockPos(h.x(), h.y(), h.z()), 0, "home"), to);
			}
		}
	}

	public BotCommand currentCommand() {
		return current == null ? null : current.command();
	}
}
