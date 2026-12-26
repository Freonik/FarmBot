package dev.farmbot.core;

import dev.farmbot.chat.ChatIO;
import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.config.Home;
import dev.farmbot.logic.HomeZone;
import dev.farmbot.task.MineTask;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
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
	private final dev.farmbot.social.TradeSession trade = new dev.farmbot.social.TradeSession();
	private final dev.farmbot.social.OfferHandler offers;
	private final dev.farmbot.util.ToolGuard toolGuard = new dev.farmbot.util.ToolGuard();

	private long tick;
	private ClientLevel lastLevel;
	private String lastDimension;
	private boolean inWorld;
	private int consecutiveFailures;

	public FarmBot(Path configPath) {
		this.configPath = configPath;
		this.config = loadConfig();
		this.chat = new ChatIO(() -> config);
		this.offers = new dev.farmbot.social.OfferHandler(() -> config, chat, () -> tick, trade);
		FleeModule flee = new FleeModule();
		survival.add(trade);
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

	public dev.farmbot.social.TradeSession trade() {
		return trade;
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
			if (!overlay && message.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("death.")
					&& namesBot(tc, message)) {
				deaths.onDeathMessage(message.getString(), tick);
			}
		} catch (RuntimeException e) {
			Log.error("death message check failed", e);
		}
		chat.onGame(message, overlay);
		if (!overlay) {
			try {
				offers.onGame(message);
			} catch (RuntimeException | LinkageError e) {
				Log.error("TPA/trade message handling failed", e);
			}
		}
	}

	private volatile boolean pendingJoin;
	private volatile boolean pendingDisconnect;

	/** Fabric JOIN event; handled on the next client tick. */
	/** True if a vanilla death message is about the bot (its first argument is the victim). */
	private static boolean namesBot(TranslatableContents tc, Component message) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return false;
		}
		String self = mc.player.getGameProfile().name();
		Object[] args = tc.getArgs();
		if (args.length > 0) {
			String victim = args[0] instanceof Component c ? c.getString() : String.valueOf(args[0]);
			return victim.equals(self) || victim.equals(mc.player.getName().getString());
		}
		return false;
	}

	public void onJoin() {
		pendingJoin = true;
	}

	/** Fabric DISCONNECT event; handled on the next client tick (may be called off-thread). */
	public void onDisconnect() {
		pendingDisconnect = true;
	}

	/**
	 * Forgets all session state. {@code keepInbound}: commands that arrived between the JOIN event and
	 * this tick are kept (they belong to the new session).
	 */
	private void resetState(String reason, boolean keepInbound) {
		try {
			tasks.reset(reason);
			survival.resetAll();
			deaths.reset();
			offers.reset();
			toolGuard.reset();
			if (keepInbound) {
				chat.clearOutbound();
			} else {
				chat.clear();
			}
			UseKey.release(Minecraft.getInstance());
			BaritoneBridge.restoreSettings();
		} catch (RuntimeException | LinkageError e) {
			Log.error("reset failed", e);
		}
		lastLevel = null;
		lastDimension = null;
		inWorld = false;
	}

	public void onStartTick(Minecraft mc) {
		try {
			if (mc.options.pauseOnLostFocus) {
				mc.options.pauseOnLostFocus = false; // alt-tab must not open the pause menu on the bot's client
			}
			UseKey.onStartTick(mc);
		} catch (RuntimeException e) {
			Log.error("start tick failed", e);
		}
	}

	/** While {@code tick < skipUntil} FarmBot does nothing after repeated failures (backoff). */
	private long skipUntil;

	private boolean guardWarned;

	public void onEndTick(Minecraft mc) {
		tick++;
		// farm protection zones come from the config: registered on the first tick (startup) and after every change
		dev.farmbot.protect.FarmZones.sync(config);
		if (!guardWarned && mc.player != null && mc.getConnection() != null && !dev.farmbot.protect.FarmProtection.zones().isEmpty()
				&& !dev.farmbot.protect.FarmProtection.guardActive()) {
			guardWarned = true;
			chat.notifyOwners("Farm protection not active: the block guard is missing ("
					+ String.join(", ", dev.farmbot.protect.FarmProtection.missingInGameMode()) + ") - farm tasks will not start.");
		}
		if (tick < skipUntil) {
			return;
		}
		try {
			endTick(mc);
			consecutiveFailures = 0;
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t) {
			consecutiveFailures++;
			// Backoff: 1, 2, 4 ... ticks, at most 30 s; full stack traces only for the first few.
			long pause = Math.min(600L, 1L << Math.min(consecutiveFailures - 1, 10));
			skipUntil = tick + pause;
			if (consecutiveFailures <= 3) {
				Log.error("FarmBot tick failed (" + consecutiveFailures + " in a row)", t);
			} else {
				Log.warn("FarmBot tick failed again (" + consecutiveFailures + " in a row, pausing " + pause
						+ " ticks): " + t);
			}
			if (consecutiveFailures == 1 || consecutiveFailures % 10 == 0) {
				emergencyStop(mc, "internal error: " + t);
			}
			if (consecutiveFailures == 5) {
				chat.local("FarmBot keeps failing (" + t + "); it backs off and retries. See the log.");
			}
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
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t2) {
			Log.error("emergency stop failed", t2);
			tasks.reset(reason);
			survival.resetAll();
		}
		try {
			deaths.cancelResume();
			UseKey.release(mc);
			BaritoneBridge.forceStop();
			BaritoneBridge.restoreSettings();
		} catch (Throwable ignored) {
			// already logged by the bridge
		}
	}

	private void endTick(Minecraft mc) {
		if (pendingDisconnect) {
			pendingDisconnect = false;
			resetState("disconnected", false);
		}
		if (pendingJoin) {
			pendingJoin = false;
			resetState("joined a server", true);
		}
		Keys.handle(this, mc);
		if (mc.player == null || mc.level == null || mc.gameMode == null || mc.getConnection() == null) {
			if (inWorld) {
				resetState("left the world", false);
			}
			return;
		}
		inWorld = true;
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
		// decide -> suspend work -> let modules act, so a module's first Baritone goal survives
		boolean busy = survival.decide(ctx);
		if (busy) {
			tasks.suspendNow(ctx);
		}
		survival.act(ctx);
		tasks.tick(ctx, busy);
		homeGuard(ctx);
		if (tasks.current() != null || survival.active() != null) {
			toolGuard.tickBaritone(ctx);
		}
		if (tick % 20 == 0) {
			toolGuard.tick(ctx);
		}
	}

	/**
	 * Applies FarmBot's Baritone settings while FarmBot is driving Baritone, and protects the home
	 * zone: no block breaking for movement (defence, flee, walking home, deposit) inside it, and any
	 * block FarmBot's Baritone starts to break inside it stops the action immediately.
	 */
	private void homeGuard(BotContext ctx) {
		WorkTask t = tasks.current();
		boolean botActive = t != null || survival.active() != null;
		// farm protection zones (raid farm, mob farm - from the config): in or near one, Baritone never breaks or
		// places blocks, makes no parkour/bucket falls/multi-block drops and avoids trigger blocks - whatever runs
		boolean farmZone = dev.farmbot.protect.FarmProtection.nearAnyZone(ctx);
		if (!botActive) {
			if (farmZone) {
				BaritoneBridge.setGentleMovement(true);
				BaritoneBridge.setBreakingAllowed(false);
				BaritoneBridge.setAvoidTriggerBlocks(true);
			} else {
				BaritoneBridge.restoreSettings(); // idle: Baritone is exactly as the user configured it
			}
			return;
		}
		BaritoneBridge.applySettings(config);
		BlockPos here = ctx.player().blockPosition();
		boolean inArea = inBox(config.field, ctx, here) || inBox(config.pen, ctx, here);
		// fields/pens: gentle for the gentle tasks and for any survival action that happens inside the area
		// ... but a mining task the owner started there may break blocks (the home zone guard still applies)
		boolean miningNow = t instanceof MineTask && !t.isSuspended() && survival.active() == null;
		// near an xp mob-farm spot also during survival actions (Defend/Flee must never dig through the farm)
		boolean gentle = t != null && t.gentle() && !t.isSuspended() && survival.active() == null || inArea
				|| dev.farmbot.xp.XpGuard.protectsSpot(ctx) || farmZone;
		BaritoneBridge.setGentleMovement(gentle); // no sprint-jumping, no multi-block drops (no trampling)
		// mining inside a field/pen may break blocks, but never farmland/crops/fences/gates unless they are targets
		BaritoneBridge.protectAreaBlocks(inArea && miningNow ? new java.util.HashSet<>(((MineTask) t).targetBlocks()) : null);
		// a raid/mob farm (spot holder protecting its spot): no breaking or placing anywhere while it runs
		boolean farmRules = farmZone || dev.farmbot.task.SpotHolder.protectsSpotNow(ctx);
		BaritoneBridge.setAvoidTriggerBlocks(farmRules);
		if (gentle && !(inArea && miningNow) || farmRules) {
			BaritoneBridge.setBreakingAllowed(false); // fields and pens: never break fences or trample by digging
			return;
		}
		Home h = config.home;
		if (h == null || !ctx.inHomeDimension()) {
			BaritoneBridge.setBreakingAllowed(true);
			return;
		}
		int r = config.depositRadius;
		BlockPos me = ctx.player().blockPosition();
		boolean inZone = HomeZone.contains(h.x(), h.y(), h.z(), r, me.getX(), me.getY(), me.getZ());
		boolean mining = t instanceof MineTask && !t.isSuspended() && survival.active() == null;
		BaritoneBridge.setBreakingAllowed(!(inZone && !mining));

		if (ctx.mc().gameMode.isDestroying() && ctx.mc().hitResult instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK) {
			BlockPos p = hit.getBlockPos();
			if (HomeZone.contains(h.x(), h.y(), h.z(), r, p.getX(), p.getY(), p.getZ())) {
				String what = Ids.shortId(Ids.of(ctx.level().getBlockState(p).getBlock()));
				BaritoneBridge.forceStop();
				ctx.mc().gameMode.stopDestroyBlock();
				Log.warn("home protection: stopped breaking " + what + " at " + p.toShortString());
				if (t != null) {
					tasks.cancel(ctx, "refusing to break " + what + " at " + p.toShortString()
							+ " inside the home zone (" + r + " blocks around home)");
				}
			}
		}
	}

	private static boolean inBox(dev.farmbot.logic.Box b, BotContext ctx, BlockPos p) {
		return b != null && b.dimension().equals(ctx.dimension()) && b.containsXZ(p.getX(), p.getZ())
				&& p.getY() >= b.minY() - 2 && p.getY() <= b.maxY() + 2;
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
			deaths.cancelResume();
			tasks.reset("stop key");
			survival.resetAll();
			UseKey.release(mc);
			BaritoneBridge.forceStop();
			BaritoneBridge.restoreSettings();
		}
	}

	public long tickCount() {
		return tick;
	}
}
