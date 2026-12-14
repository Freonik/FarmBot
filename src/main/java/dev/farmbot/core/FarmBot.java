package dev.farmbot.core;

import dev.farmbot.chat.ChatIO;
import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.survival.ArmorModule;
import dev.farmbot.survival.AutoDepositModule;
import dev.farmbot.survival.DefendModule;
import dev.farmbot.survival.EatModule;
import dev.farmbot.survival.FleeModule;
import dev.farmbot.survival.SurvivalManager;
import dev.farmbot.task.TaskManager;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.UseKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Central coordinator: owns config, chat, the task manager and the survival scheduler. */
public final class FarmBot {
	private static final int MAX_COMMANDS_PER_TICK = 4;

	private final Path configPath;
	private FarmBotConfig config;
	private boolean configHadWarnings;
	private final ChatIO chat;
	private final TaskManager tasks = new TaskManager();
	private final SurvivalManager survival = new SurvivalManager();
	private final DeathHandler deaths = new DeathHandler();
	private final CommandHandler commands = new CommandHandler(this);
	private final Stats stats = new Stats();
	private final Queue<String> localCommands = new ConcurrentLinkedQueue<>();

	private long tick;
	private ClientLevel lastLevel;
	private String lastDimension;
	private boolean inWorld;
	private int consecutiveFailures;

	public FarmBot(Path configPath) {
		this.configPath = configPath;
		this.config = loadConfig();
		this.chat = new ChatIO(() -> config);
		FleeModule flee = new FleeModule();
		survival.add(flee);
		survival.add(new DefendModule());
		survival.add(new EatModule(flee));
		survival.add(new AutoDepositModule());
		survival.add(new ArmorModule());
	}

	// ------------------------------------------------------------------ accessors

	public FarmBotConfig config() {
		return config;
	}

	public ChatIO chat() {
		return chat;
	}

	public TaskManager tasks() {
		return tasks;
	}

	public SurvivalManager survival() {
		return survival;
	}

	public DeathHandler deaths() {
		return deaths;
	}

	public CommandHandler commands() {
		return commands;
	}

	public Stats stats() {
		return stats;
	}

	// ------------------------------------------------------------------ config

	private FarmBotConfig loadConfig() {
		boolean exists = Files.isRegularFile(configPath);
		boolean[] warned = {false};
		FarmBotConfig c = FarmBotConfig.load(configPath, w -> {
			warned[0] = true;
			Log.warn("config: " + w);
		});
		configHadWarnings = warned[0];
		if (!exists) {
			c.save(configPath, Log::warn);
			Log.info("Created default config " + configPath + " - add your name to 'owners'");
		}
		if (c.owners.isEmpty()) {
			Log.warn("No owners configured in " + configPath + " - chat commands are disabled (local /farmbot still works)");
		}
		return c;
	}

	/** Saves the config; the first save after a problematic load keeps a .bak copy of the old file. */
	public boolean saveConfig() {
		if (configHadWarnings && Files.isRegularFile(configPath)) {
			try {
				Files.copy(configPath, configPath.resolveSibling(configPath.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
			} catch (Exception e) {
				Log.warn("could not back up config: " + e);
			}
			configHadWarnings = false;
		}
		return config.save(configPath, Log::warn);
	}

	// ------------------------------------------------------------------ events

	public void queueLocalCommand(String line) {
		if (localCommands.size() < 16) {
			localCommands.add(line == null ? "" : line);
		}
	}

	/** System chat: vanilla death messages are remembered for the death report. */
	public void onGameMessage(Component message, boolean overlay) {
		try {
			if (!overlay && message.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("death.")) {
				deaths.onDeathMessage(message.getString(), tick);
			}
		} catch (RuntimeException e) {
			Log.error("death message check failed", e);
		}
		chat.onGame(message, overlay);
	}

	private volatile boolean pendingJoin;
	private volatile boolean pendingDisconnect;

	/** Fabric JOIN event; handled on the next client tick. */
	public void onJoin() {
		pendingJoin = true;
	}

	/** Fabric DISCONNECT event; handled on the next client tick (may be called off-thread). */
	public void onDisconnect() {
		pendingDisconnect = true;
	}

	private void resetState(String reason) {
		try {
			tasks.reset(reason);
			survival.resetAll();
			deaths.reset();
			chat.clear();
			UseKey.release(Minecraft.getInstance());
		} catch (RuntimeException e) {
			Log.error("reset failed", e);
		}
		lastLevel = null;
		lastDimension = null;
		inWorld = false;
	}

	public void onStartTick(Minecraft mc) {
		try {
			UseKey.onStartTick(mc);
		} catch (RuntimeException e) {
			Log.error("start tick failed", e);
		}
	}

	public void onEndTick(Minecraft mc) {
		tick++;
		try {
			endTick(mc);
			consecutiveFailures = 0;
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t) {
			consecutiveFailures++;
			Log.error("FarmBot tick failed (" + consecutiveFailures + ")", t);
			emergencyStop(mc, "internal error: " + t);
		}
	}

	/** Stops everything after an unexpected error; never throws. */
	private void emergencyStop(Minecraft mc, String reason) {
		try {
			if (mc.player != null && mc.level != null) {
				BotContext ctx = new BotContext(this, mc, mc.player, mc.level, config, chat, tick);
				tasks.cancel(ctx, reason);
				survival.stopAll(ctx);
			} else {
				tasks.reset(reason);
				survival.resetAll();
			}
		} catch (Throwable t2) {
			Log.error("emergency stop failed", t2);
			tasks.reset(reason);
			survival.resetAll();
		}
		try {
			UseKey.release(mc);
			BaritoneBridge.cancelAll();
		} catch (Throwable ignored) {
			// already logged by the bridge
		}
	}

	private void endTick(Minecraft mc) {
		if (pendingDisconnect) {
			pendingDisconnect = false;
			resetState("disconnected");
		}
		if (pendingJoin) {
			pendingJoin = false;
			resetState("joined a server");
		}
		Keys.handle(this, mc);
		if (mc.player == null || mc.level == null || mc.gameMode == null || mc.getConnection() == null) {
			if (inWorld) {
				resetState("left the world");
			}
			return;
		}
		if (!inWorld) {
			inWorld = true;
			BaritoneBridge.applySettings(config);
		}
		BotContext ctx = new BotContext(this, mc, mc.player, mc.level, config, chat, tick);

		String dim = ctx.dimension();
		if (lastLevel != mc.level) {
			if (lastDimension != null && !lastDimension.equals(dim) && tasks.current() != null) {
				tasks.cancel(ctx, "changed dimension " + lastDimension + " -> " + dim);
				survival.stopAll(ctx);
			}
			lastLevel = mc.level;
			lastDimension = dim;
		}

		chat.tick();

		for (int i = 0; i < MAX_COMMANDS_PER_TICK; i++) {
			String local = localCommands.poll();
			if (local == null) {
				break;
			}
			runCommand(ctx, local, ReplyTarget.LOCAL, null);
		}
		for (int i = 0; i < MAX_COMMANDS_PER_TICK; i++) {
			ChatIO.PendingCommand pc = chat.pollCommand();
			if (pc == null) {
				break;
			}
			runCommand(ctx, pc.text(), pc.reply(), pc.sender());
		}

		deaths.tick(ctx);
		if (deaths.isDead()) {
			return;
		}
		boolean busy = survival.tick(ctx);
		tasks.tick(ctx, busy);
	}

	private void runCommand(BotContext ctx, String line, ReplyTarget reply, String sender) {
		try {
			commands.handle(ctx, line, reply, sender);
		} catch (RuntimeException e) {
			Log.error("command failed: " + line, e);
			chat.reply(reply, "Command failed: " + e);
		}
	}

	/**
	 * Stop key: stops everything and pauses all automation so a human can take over; pressing it
	 * again re-enables automation. Works even outside a world.
	 */
	public void stopFromKey(Minecraft mc) {
		if (mc.player != null && mc.level != null) {
			BotContext ctx = new BotContext(this, mc, mc.player, mc.level, config, chat, tick);
			boolean wasRunning = survival.enabled();
			commands.execute(ctx, dev.farmbot.logic.BotCommand.of(wasRunning
					? dev.farmbot.logic.BotCommand.Type.PAUSE : dev.farmbot.logic.BotCommand.Type.RESUME), ReplyTarget.LOCAL);
		} else {
			tasks.reset("stop key");
			survival.resetAll();
			UseKey.release(mc);
		}
	}

	public long tickCount() {
		return tick;
	}
}
