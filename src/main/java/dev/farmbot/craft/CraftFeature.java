package dev.farmbot.craft;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Entry points of the crafting feature: the {@code craft} command and the auto-replacement of a
 * retired last tool (hooked into the end of a task).
 */
public final class CraftFeature {
	/** At most this many automatic replacements ... */
	private static final int AUTO_LIMIT = 3;
	/** ... within this many ticks (10 minutes). */
	private static final long AUTO_WINDOW = 20L * 600;
	private static final Deque<Long> autoTicks = new ArrayDeque<>();

	private CraftFeature() {
	}

	/** Handles a "craft ..." command line; false if the line is not a craft command. */
	public static boolean handle(BotContext ctx, String line, ReplyTarget reply) {
		if (!CraftCommand.matches(line)) {
			return false;
		}
		CraftCommand.Result r = CraftCommand.parse(line);
		if (!r.ok()) {
			ctx.chat().reply(reply, r.error());
			return true;
		}
		BotCommand cmd = new BotCommand(BotCommand.Type.CRAFT, r.request().item(), r.request().count());
		Log.info("Command from " + reply.label() + ": " + cmd.describe());
		execute(ctx, cmd, reply);
		return true;
	}

	/** Runs a parsed craft command (also used by resume-after-death). */
	public static void execute(BotContext ctx, BotCommand cmd, ReplyTarget reply) {
		CraftCommand.Result r = CraftCommand.parse("craft " + cmd.target() + " " + Math.max(1, cmd.count()));
		if (!r.ok()) {
			ctx.chat().reply(reply, r.error());
			return;
		}
		if (ctx.bot().deaths().isDead()) {
			ctx.chat().reply(reply, "I am dead; respawn me first.");
			return;
		}
		if (!ctx.bot().survival().enabled()) {
			ctx.bot().survival().setEnabled(true);
			ctx.chat().reply(reply, "Automation re-enabled for the new task.");
		}
		ctx.bot().tasks().start(ctx, CraftTask.manual(cmd, r.request()), reply);
	}

	/**
	 * Called when a task ended. Starts a replacement craft when a task stopped for lack of a usable tool
	 * (craft.autoReplace), and re-runs the interrupted task after a successful replacement.
	 *
	 * @return true if this started a new task (the caller must not start its own fallback)
	 */
	public static boolean afterTask(BotContext ctx, WorkTask task, TaskStatus st, ReplyTarget to) {
		try {
			if (task instanceof CraftTask ct && ct.isAuto()) {
				if (st.state() == TaskStatus.State.DONE && ctx.bot().tasks().current() == null) {
					ctx.chat().reply(to, "Replacement crafted - continuing: " + task.command().describe());
					if (task.command().type() == BotCommand.Type.BREEZE) {
						// continue the same breeze session (rods, kills, deaths)
						dev.farmbot.breeze.BreezeCommands.rerunAfterReplacement(ctx, to, task.command().count());
					} else {
						ctx.bot().commands().execute(ctx, task.command(), to);
					}
					return true;
				}
				return false; // failed: normal no-tool handling (go home and wait)
			}
			if (!st.noTool() || st.neededTool() == null || !ctx.cfg().craft.autoReplace || ctx.bot().tasks().current() != null) {
				return false;
			}
			long now = ctx.tick();
			while (!autoTicks.isEmpty() && now - autoTicks.peekFirst() > AUTO_WINDOW) {
				autoTicks.pollFirst();
			}
			if (autoTicks.size() >= AUTO_LIMIT) {
				Log.warn("craft: auto-replace limit reached (" + AUTO_LIMIT + " in 10 minutes)");
				return false;
			}
			int minTier = Math.max(0, st.neededTier() - 1); // ItemRanks tier 1..4 -> index 0..3
			if (!st.neededTool().equals("shears") && minTier > ctx.cfg().craft.maxTierIndex()) {
				ctx.chat().reply(to, "Auto-replace: a " + Recipes.TIERS.get(minTier) + " " + st.neededTool()
						+ " is needed but craft.maxTier is " + ctx.cfg().craft.maxTier + ".");
				return false;
			}
			autoTicks.addLast(now);
			Log.event(Events.Type.CRAFT_AUTO_REPLACE, "tool=" + st.neededTool() + " minTier=" + Recipes.TIERS.get(minTier)
					+ " task=" + task.command().describe().replace(' ', '_'));
			ctx.chat().reply(to, "Auto-replace: crafting a new " + (st.neededTool().equals("shears") ? "shears (or sword)" : st.neededTool())
					+ " from the inventory / home chests.");
			ctx.bot().tasks().start(ctx, CraftTask.replacement(task.command(), st.neededTool(), minTier), to);
			return true;
		} catch (RuntimeException | LinkageError e) {
			Log.error("craft: auto-replace failed", e);
			return false;
		}
	}
}
