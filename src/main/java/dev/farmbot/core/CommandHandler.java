package dev.farmbot.core;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.config.Home;
import dev.farmbot.logic.BlockAliases;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.CommandParser;
import dev.farmbot.logic.MiningTarget;
import dev.farmbot.task.DepositTask;
import dev.farmbot.task.FollowTask;
import dev.farmbot.task.GoToTask;
import dev.farmbot.task.MineTask;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.UseKey;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Turns parsed commands into actions. Runs on the client thread only. */
public final class CommandHandler {
	private final FarmBot bot;

	CommandHandler(FarmBot bot) {
		this.bot = bot;
	}

	/** Parses and executes a command line (text after the prefix, or after "/farmbot"). */
	public void handle(BotContext ctx, String line, ReplyTarget reply, String sender) {
		CommandParser.Result r = CommandParser.parse(line);
		if (!r.ok()) {
			ctx.chat().reply(reply, r.error());
			return;
		}
		Log.info("Command from " + reply.label() + ": " + r.command().describe());
		if (r.command().type() == BotCommand.Type.COME) {
			come(ctx, reply, sender);
			return;
		}
		execute(ctx, r.command(), reply);
	}

	public void execute(BotContext ctx, BotCommand cmd, ReplyTarget reply) {
		switch (cmd.type()) {
			case STOP -> stop(ctx, reply);
			case PAUSE -> {
				stop(ctx, null);
				bot.survival().setEnabled(false);
				ctx.chat().reply(reply, "Stopped and paused all automation (also eating/defence). Use 'resume' to re-enable.");
			}
			case RESUME -> {
				bot.survival().setEnabled(true);
				ctx.chat().reply(reply, "Automation enabled.");
			}
			case STATUS -> status(ctx, reply);
			case HELP -> ctx.chat().reply(reply, CommandParser.USAGE + " (prefix " + ctx.cfg().commandPrefix + ")");
			case HUD -> {
				ctx.cfg().hudEnabled = !ctx.cfg().hudEnabled;
				bot.saveConfig();
				ctx.chat().reply(reply, "HUD " + (ctx.cfg().hudEnabled ? "on" : "off"));
			}
			case SETHOME -> {
				BlockPos p = ctx.player().blockPosition();
				ctx.cfg().home = new Home(p.getX(), p.getY(), p.getZ(), ctx.dimension());
				boolean saved = bot.saveConfig();
				ctx.chat().reply(reply, "Home set to " + ctx.cfg().home.describe() + (saved ? "" : " (WARNING: could not save config)"));
			}
			case HOME -> {
				Home h = ctx.cfg().home;
				if (h == null) {
					ctx.chat().reply(reply, "No home set. Use sethome first.");
				} else if (!ctx.inHomeDimension()) {
					ctx.chat().reply(reply, "Home is in " + h.dimension() + " but I am in " + ctx.dimension() + ".");
				} else {
					start(ctx, new GoToTask(cmd, new BlockPos(h.x(), h.y(), h.z()), 0, "home"), reply);
				}
			}
			case DEPOSIT -> {
				if (ctx.cfg().home == null) {
					ctx.chat().reply(reply, "No home set. Use sethome first (chests must be within "
							+ ctx.cfg().depositRadius + " blocks of home).");
				} else {
					start(ctx, new DepositTask(cmd), reply);
				}
			}
			case FOLLOW -> start(ctx, new FollowTask(cmd), reply);
			case MINE -> {
				if (BlockAliases.isLogAlias(cmd.target())) {
					start(ctx, new MineTask(cmd, BlockAliases.resolve("logs"), true), reply);
				} else {
					MiningTarget t = BlockAliases.resolve(cmd.target());
					start(ctx, new MineTask(cmd, t, false), reply);
				}
			}
			case WOOD -> start(ctx, new MineTask(cmd, BlockAliases.resolve("logs"), true), reply);
			case COME -> ctx.chat().reply(reply, "'come' only works from chat (I need to see you).");
		}
	}

	private void start(BotContext ctx, WorkTask task, ReplyTarget reply) {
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

	private void come(BotContext ctx, ReplyTarget reply, String sender) {
		if (sender == null || reply.whisperTo() == null) {
			ctx.chat().reply(reply, "'come' only works from an owner's chat message (I need to see you).");
			return;
		}
		Player target = null;
		for (Player p : ctx.level().players()) {
			if (p.getGameProfile().name().equalsIgnoreCase(sender)) {
				target = p;
				break;
			}
		}
		if (target == null) {
			ctx.chat().reply(reply, "I cannot see you (not in render distance or another dimension).");
			return;
		}
		BotCommand cmd = BotCommand.of(BotCommand.Type.COME);
		start(ctx, new GoToTask(cmd, target.blockPosition(), 2, sender), reply);
	}

	/** Immediate stop of everything: task, survival actions, Baritone, held keys. */
	public void stop(BotContext ctx, ReplyTarget reply) {
		bot.deaths().cancelResume();
		bot.tasks().cancel(ctx, "stop command");
		bot.survival().stopAll(ctx);
		UseKey.release(ctx.mc());
		if (ctx.player().isUsingItem() && ctx.mc().gameMode != null) {
			ctx.mc().gameMode.releaseUsingItem(ctx.player());
		}
		BaritoneBridge.forceStop();
		BaritoneBridge.restoreSettings();
		if (reply != null) {
			ctx.chat().reply(reply, "Stopped everything.");
		}
	}

	public void status(BotContext ctx, ReplyTarget reply) {
		var p = ctx.player();
		var task = bot.tasks().current();
		String taskText = task == null ? "idle" + (bot.tasks().lastResult().isEmpty() ? "" : " (last: " + bot.tasks().lastResult() + ")")
				: task.name() + " [" + task.progress() + "]" + (task.isSuspended() ? " paused" : "");
		BlockPos pos = p.blockPosition();
		String line1 = "Task: " + taskText + " | survival: " + bot.survival().describe()
				+ String.format(Locale.ROOT, " | HP %.1f/%.0f food %d", p.getHealth(), p.getMaxHealth(), p.getFoodData().getFoodLevel())
				+ " | pos " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + Ids.shortId(ctx.dimension());
		ctx.chat().reply(reply, line1);
		ctx.chat().reply(reply, "Inventory: " + inventorySummary(p) + " | home: "
				+ (ctx.cfg().home == null ? "not set" : ctx.cfg().home.describe()));
	}

	static String inventorySummary(net.minecraft.client.player.LocalPlayer p) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (!s.isEmpty()) {
				counts.merge(Ids.shortId(Ids.of(s)), s.getCount(), Integer::sum);
			}
		}
		String top = counts.entrySet().stream()
				.sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
				.limit(8)
				.map(e -> e.getKey() + " x" + e.getValue())
				.collect(Collectors.joining(", "));
		return InventoryUtil.freeSlots(p) + " free slots" + (top.isEmpty() ? "" : "; " + top);
	}
}
