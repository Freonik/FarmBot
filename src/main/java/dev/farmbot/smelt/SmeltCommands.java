package dev.farmbot.smelt;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.task.DepositTask;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;

/**
 * Entry points used by {@link dev.farmbot.core.CommandHandler}: the {@code smelt} command and the task
 * for {@code deposit} (a plain deposit, or deposit-then-smelt with {@code smelt.autoAfterDeposit}).
 */
public final class SmeltCommands {
	private SmeltCommands() {
	}

	/**
	 * Handles the line if it is a smelt command (replies through the normal reply path).
	 *
	 * @return false if the line is not ours
	 */
	public static boolean handle(FarmBot bot, BotContext ctx, String line, ReplyTarget reply) {
		if (!SmeltParser.isSmelt(line)) {
			return false;
		}
		SmeltParser.Result r = SmeltParser.parse(line, ctx.cfg().smelt.items);
		if (r == null) {
			return false;
		}
		if (!r.ok()) {
			ctx.chat().reply(reply, r.error());
			return true;
		}
		Log.info("Command from " + reply.label() + ": " + r.request().describe());
		if (ctx.cfg().home == null) {
			ctx.chat().reply(reply, "No home set. Use sethome first (furnaces and chests must be within "
					+ ctx.cfg().depositRadius + " blocks of home).");
			return true;
		}
		if (!ctx.inHomeDimension()) {
			ctx.chat().reply(reply, "Home is in " + ctx.cfg().home.dimension() + " but I am in " + ctx.dimension() + ".");
			return true;
		}
		start(bot, ctx, new SmeltTask(command(r.request()), r.request(), false), reply);
		return true;
	}

	/** The task for the deposit command. */
	public static WorkTask depositTask(BotContext ctx, BotCommand cmd) {
		if (!ctx.cfg().smelt.autoAfterDeposit) {
			return new DepositTask(cmd);
		}
		SmeltParser.Request all = new SmeltParser.Request("all", SmeltRules.resolve("all", ctx.cfg().smelt.items), 0);
		if (all.items().isEmpty()) {
			return new DepositTask(cmd);
		}
		return new SmeltTask(cmd, all, true);
	}

	/**
	 * The task's BotCommand: there is no SMELT command type (BotCommand is shared), so a smelt task
	 * carries a DEPOSIT command; resume-after-death therefore runs a deposit (which smelts again when
	 * smelt.autoAfterDeposit is on).
	 */
	private static BotCommand command(SmeltParser.Request req) {
		return BotCommand.of(BotCommand.Type.DEPOSIT);
	}

	private static void start(FarmBot bot, BotContext ctx, WorkTask task, ReplyTarget reply) {
		if (!BaritoneBridge.available()) {
			ctx.chat().reply(reply, "Baritone is not installed or failed to load - cannot move.");
			return;
		}
		if (bot.deaths().isDead()) {
			ctx.chat().reply(reply, "I am dead; respawn me first.");
			return;
		}
		if (!bot.survival().enabled()) {
			bot.survival().setEnabled(true);
			ctx.chat().reply(reply, "Automation re-enabled for the new task.");
		}
		bot.tasks().start(ctx, task, reply);
	}
}
