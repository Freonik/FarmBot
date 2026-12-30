package dev.farmbot.core;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.config.Home;
import dev.farmbot.logic.BlockAliases;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.CommandParser;
import dev.farmbot.logic.MiningTarget;
import dev.farmbot.task.AnimalTask;
import dev.farmbot.task.DepositTask;
import dev.farmbot.task.FarmTask;
import dev.farmbot.logic.Box;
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

	/** {@code msgs [all|replies|off]}: what the bot sends to the owner by /msg. */
	private boolean handleMsgs(BotContext ctx, String line, ReplyTarget reply) {
		String[] w = line.trim().toLowerCase(Locale.ROOT).split("\\s+");
		if (w.length == 0 || !(w[0].equals("msgs") || w[0].equals("mute") || w[0].equals("unmute"))) {
			return false;
		}
		String mode = switch (w[0]) {
			case "mute" -> w.length > 1 && w[1].equals("all") ? "off" : "replies";
			case "unmute" -> "all";
			default -> w.length > 1 ? w[1] : null;
		};
		if (mode == null) {
			ctx.chat().replyAlways(reply, "Messages: " + ctx.cfg().ownerMessages + " (msgs all|replies|off)");
			return true;
		}
		if (!mode.equals("all") && !mode.equals("replies") && !mode.equals("off")) {
			ctx.chat().replyAlways(reply, "usage: msgs all|replies|off");
			return true;
		}
		ctx.cfg().ownerMessages = mode;
		boolean saved = bot.saveConfig();
		ctx.chat().replyAlways(reply, "Messages set to " + mode + switch (mode) {
			case "off" -> " - I will not /msg you at all (msgs all to undo)";
			case "replies" -> " - only answers to your commands";
			default -> " - answers and notices";
		} + (saved ? "" : " (WARNING: could not save config)"));
		return true;
	}

	/**
	 * A comma between two digits is a decimal comma ("63,50" -> "63.50"); any other comma or semicolon
	 * separates words like a space, so "x, y, z" copied from a minimap works too.
	 */
	static String normalize(String line) {
		if (line == null) {
			return null;
		}
		StringBuilder b = new StringBuilder(line.length());
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c == ',' || c == ';') {
				boolean decimal = c == ',' && i > 0 && i + 1 < line.length()
						&& Character.isDigit(line.charAt(i - 1)) && Character.isDigit(line.charAt(i + 1));
				b.append(decimal ? '.' : ' ');
			} else {
				b.append(c);
			}
		}
		return b.toString().trim();
	}

	/** Parses and executes a command line (text after the prefix, or after "/farmbot"). */
	public void handle(BotContext ctx, String line, ReplyTarget reply, String sender) {
		line = normalize(line);
		if (handleMsgs(ctx, line, reply)) {
			return;
		}
		if (line.trim().equalsIgnoreCase("gui") || line.trim().equalsIgnoreCase("menu")) {
			dev.farmbot.FarmBotClient.requestGui();
			ctx.chat().reply(reply, "Opening the FarmBot menu");
			return;
		}
		if (dev.farmbot.seed.SeedCommands.handle(ctx, line, reply)) {
			return;
		}
		// breeze first: any other non-status command (craft, smelt, xp too) cancels a pending breeze restart
		if (dev.farmbot.breeze.BreezeCommands.handle(ctx, line, reply, sender)) return; // breeze, setbreeze
		if (dev.farmbot.craft.CraftFeature.handle(ctx, line, reply)) {
			return;
		}
		if (dev.farmbot.smelt.SmeltCommands.handle(bot, ctx, line, reply)) {
			return;
		}
		if (dev.farmbot.xp.XpCommands.handle(bot, ctx, line, reply)) return; // xp <levels> [mode], setxpspot [clear]
		if (dev.farmbot.raid.RaidCommands.handle(ctx, line, reply, sender)) return; // raid, setraidspot, setraidchest
		if (dev.farmbot.protect.ProtectDebug.handle(ctx, line, reply)) return; // only with -Dfarmbot.e2e=true
		if (dev.farmbot.mobfarm.MobFarmCommands.handle(bot, ctx, line, reply)) return; // mobfarm [..], setmobspot, setmobchest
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
			case STASH -> start(ctx, new dev.farmbot.task.StashTask(cmd), reply);
			case ELYTRA -> start(ctx, new dev.farmbot.seed.ElytraTask(cmd), reply);
			case FLY -> start(ctx, new dev.farmbot.seed.FlyTask(cmd), reply);
			case DEPOSIT -> {
				if (ctx.cfg().home == null) {
					ctx.chat().reply(reply, "No home set. Use sethome first (chests must be within "
							+ ctx.cfg().depositRadius + " blocks of home).");
				} else {
					start(ctx, dev.farmbot.smelt.SmeltCommands.depositTask(ctx, cmd), reply);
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
			case WEBS -> start(ctx, new MineTask(cmd, new MiningTarget("cobwebs", java.util.List.of("minecraft:cobweb"),
					java.util.List.of("minecraft:cobweb", "minecraft:string"), 0), false, true), reply);
			case SETFIELD, SETPEN -> setArea(ctx, cmd, reply);
			case FARM -> {
				var f = ctx.cfg().field;
				if (f == null) {
					ctx.chat().reply(reply, "No field set. Use setfield (twice at opposite corners, or setfield <radius>).");
				} else if (!f.dimension().equals(ctx.dimension())) {
					ctx.chat().reply(reply, "The field is in " + f.dimension() + ".");
				} else {
					start(ctx, new FarmTask(cmd, f), reply);
				}
			}
			case ANIMALS -> start(ctx, new AnimalTask(cmd), reply);
			case GIVE -> {
				bot.trade().arm(ctx, cmd.target(), cmd.count());
				ctx.chat().reply(reply, "OK: send me a trade request within 60 s and I will offer "
						+ (cmd.count() > 0 ? cmd.count() + " " : "") + cmd.target() + ".");
			}
			case COME -> ctx.chat().reply(reply, "'come' only works from chat (I need to see you).");
			case CRAFT -> dev.farmbot.craft.CraftFeature.execute(ctx, cmd, reply);
			// re-dispatched through the feature's own parser (resume after death, restart after auto-replace)
			case SMELT, XP, BREEZE, RAID, MOBFARM -> handle(ctx, cmd.describe(), reply, null);
		}
	}

	/** First corner of a two-call setfield/setpen. */
	private BlockPos pendingCorner;
	private BotCommand.Type pendingCornerType;
	private String pendingCornerDim;
	private long pendingCornerTick;
	private static final int CORNER_TIMEOUT = 20 * 120;

	private void setArea(BotContext ctx, BotCommand cmd, ReplyTarget reply) {
		BlockPos p = ctx.player().blockPosition();
		boolean field = cmd.type() == BotCommand.Type.SETFIELD;
		String what = field ? "field" : "pen";
		Box box;
		if (cmd.count() > 0) {
			box = Box.around(p.getX(), p.getY(), p.getZ(), cmd.count(), field ? 2 : 4, ctx.dimension());
		} else if (pendingCorner == null || pendingCornerType != cmd.type() || !ctx.dimension().equals(pendingCornerDim)
				|| ctx.tick() - pendingCornerTick > CORNER_TIMEOUT) {
			pendingCorner = p;
			pendingCornerType = cmd.type();
			pendingCornerDim = ctx.dimension();
			pendingCornerTick = ctx.tick();
			ctx.chat().reply(reply, "First " + what + " corner at " + p.toShortString() + ". Go to the opposite corner and run "
					+ (field ? "setfield" : "setpen") + " again within 120 s.");
			return;
		} else {
			box = Box.fromCorners(pendingCorner.getX(), pendingCorner.getY(), pendingCorner.getZ(), p.getX(), p.getY(), p.getZ(),
					field ? 2 : 4, ctx.dimension());
			pendingCorner = null;
		}
		if (!box.reasonable()) {
			ctx.chat().reply(reply, "That " + what + " is too large (max " + Box.MAX_SIDE + " blocks per side).");
			return;
		}
		if (field) {
			ctx.cfg().field = box;
		} else {
			ctx.cfg().pen = box;
		}
		boolean saved = bot.saveConfig();
		ctx.chat().reply(reply, what + " set: " + box.describe() + (saved ? "" : " (WARNING: could not save config)"));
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
		if (bot.tasks().current() == task && task instanceof MineTask mt && mt.layerY() != null) {
			String m = mt.mode().isEmpty() ? "strip" : mt.mode();
			ctx.chat().reply(reply, "mining " + task.command().target() + " (mode " + m
					+ (m.equals("strip") ? "" : m.equals("caves") ? ": exposed ores in caves" : ": nearby first, then caves, then strip mining")
					+ "), searching at Y " + mt.layerY());
		}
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
		String worn = dev.farmbot.util.ToolGuard.wornSummary(ctx);
		ctx.chat().reply(reply, "Inventory: " + inventorySummary(p) + " | home: "
				+ (ctx.cfg().home == null ? "not set" : ctx.cfg().home.describe()) + (worn.isEmpty() ? "" : " | " + worn));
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
