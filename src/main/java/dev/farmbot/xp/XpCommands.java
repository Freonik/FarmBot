package dev.farmbot.xp;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Log;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.core.BlockPos;

/**
 * Entry point for the XP commands, called by CommandHandler before the main parser. All replies go through
 * the normal reply path ({@code ctx.chat().reply}).
 */
public final class XpCommands {
	private XpCommands() {
	}

	/** @return true if the line was an XP command (handled, or answered with an error) */
	public static boolean handle(FarmBot bot, BotContext ctx, String line, ReplyTarget reply) {
		XpCommandParser.Result r = XpCommandParser.parse(line);
		if (r == null) {
			return false;
		}
		if (!r.ok()) {
			ctx.chat().reply(reply, r.error());
			return true;
		}
		XpCommandParser.XpCommand cmd = r.command();
		Log.info("Command from " + reply.label() + ": " + cmd.describe());
		switch (cmd.kind()) {
			case SET_SPOT -> {
				BlockPos p = ctx.player().blockPosition();
				ctx.cfg().xp.spot = new Home(p.getX(), p.getY(), p.getZ(), ctx.dimension());
				boolean saved = bot.saveConfig();
				XpEvents.event(XpEvents.Type.XP_SPOT_SET, "at=" + p.getX() + "," + p.getY() + "," + p.getZ() + " dim=" + ctx.dimension());
				ctx.chat().reply(reply, "XP spot set to " + ctx.cfg().xp.spot.describe() + " - 'xp <levels>' now uses the mob farm here"
						+ (saved ? "" : " (WARNING: could not save config)"));
			}
			case CLEAR_SPOT -> {
				ctx.cfg().xp.spot = null;
				boolean saved = bot.saveConfig();
				XpEvents.event(XpEvents.Type.XP_SPOT_CLEARED, "");
				ctx.chat().reply(reply, "XP spot cleared - 'xp <levels>' mines ores" + (saved ? "" : " (WARNING: could not save config)"));
			}
			case XP -> start(bot, ctx, cmd, reply);
		}
		return true;
	}

	/** Same checks as CommandHandler.start, then hands the task to the TaskManager. */
	private static void start(FarmBot bot, BotContext ctx, XpCommandParser.XpCommand cmd, ReplyTarget reply) {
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
		XpGuard.ensureRegistered(bot.survival());
		bot.tasks().start(ctx, new XpTask(cmd.levels(), cmd.mode()), reply);
	}
}
