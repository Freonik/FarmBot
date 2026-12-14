package dev.farmbot.breeze;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Log;
import dev.farmbot.util.BaritoneBridge;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;

import java.util.List;
import java.util.Set;

/**
 * Entry point of the breeze feature: {@code breeze [rods]} and {@code setbreeze [x y z]}. Called by
 * {@code CommandHandler.handle} for every command line before the main parser; returns false for lines
 * that are not breeze commands. Also restarts a run after a death when {@code breeze.maxDeaths} allows it.
 */
public final class BreezeCommands {
	/** Commands that do not cancel a pending restart after death. */
	private static final Set<String> HARMLESS = Set.of("", "status", "help", "hud");
	private static final int RESTART_DELAY = 100;

	private static FarmBot listenerBot;
	private static boolean listenerRegistered;
	private static BreezeSession pendingRestart;
	private static long aliveSince = -1;

	private BreezeCommands() {
	}

	/** True if the line was a breeze command (handled here, including errors). Never throws. */
	public static boolean handle(BotContext ctx, String line, ReplyTarget reply, String sender) {
		BreezeCommandParser.Parsed p;
		try {
			p = BreezeCommandParser.parse(line);
			if (p == null) {
				if (pendingRestart != null && !HARMLESS.contains(BreezeCommandParser.verb(line))) {
					cancelRestart(ctx, "a new command arrived");
				}
				return false;
			}
		} catch (RuntimeException e) {
			Log.error("breeze command parsing failed: " + line, e);
			return false;
		}
		try {
			switch (p.kind()) {
				case ERROR -> ctx.chat().reply(reply, p.error());
				case SET_HERE, SET_AT -> setSpot(ctx, p, reply, sender);
				case START -> {
					cancelRestart(ctx, null);
					start(ctx, new BreezeSession(p.count(), reply), reply);
				}
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("breeze command failed: " + line, e);
			ctx.chat().reply(reply, "Command failed: " + e);
		}
		return true;
	}

	private static void setSpot(BotContext ctx, BreezeCommandParser.Parsed p, ReplyTarget reply, String sender) {
		BlockPos pos;
		String where;
		if (p.kind() == BreezeCommandParser.Kind.SET_AT) {
			pos = new BlockPos(p.x(), p.y(), p.z());
			where = "the given coordinates";
		} else {
			Player owner = null;
			if (sender != null) {
				for (Player pl : ctx.level().players()) {
					if (pl != ctx.player() && pl.getGameProfile().name().equalsIgnoreCase(sender)) {
						owner = pl;
						break;
					}
				}
			}
			pos = owner != null ? owner.blockPosition() : ctx.player().blockPosition();
			where = owner != null ? "your position" : "my position";
		}
		BreezeConfig cfg = ctx.cfg().breeze;
		cfg.spot = new BreezeConfig.Spot(pos.getX(), pos.getY(), pos.getZ(), ctx.dimension());
		boolean saved = ctx.bot().saveConfig();
		BreezeEvents.log(BreezeEvents.Type.BREEZE_SPOT_SET, "pos=" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
				+ " dim=" + ctx.dimension());
		List<BreezeWorld.SpawnerInfo> found = BreezeWorld.spawners(ctx.level(), pos, 24);
		long breeze = found.stream().filter(s -> SpawnerStates.mob(s.mobId()) == SpawnerStates.Mob.BREEZE).count();
		long other = found.stream().filter(s -> SpawnerStates.mob(s.mobId()) == SpawnerStates.Mob.OTHER).count();
		String spawnerText = found.isEmpty() ? "no trial spawner visible within 24 blocks yet (maybe not loaded)"
				: found.size() + " trial spawner(s) within 24 blocks: " + breeze + " breeze, " + other + " other, "
						+ (found.size() - breeze - other) + " unknown";
		ctx.chat().reply(reply, "Breeze spot set to " + cfg.spot.describe() + " (" + where + "); " + spawnerText
				+ (saved ? "" : " (WARNING: could not save config)"));
	}

	private static void start(BotContext ctx, BreezeSession session, ReplyTarget reply) {
		if (!BaritoneBridge.available()) {
			ctx.chat().reply(reply, "Baritone is not installed or failed to load - cannot move.");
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
		ensureListener(ctx.bot());
		ctx.bot().tasks().start(ctx, new BreezeTask(session), reply);
	}

	/** Session of a run that ended for lack of a weapon: craft auto-replace continues it (same counters). */
	private static BreezeSession replacementSession;
	private static final long REPLACEMENT_TTL = 20L * 60 * 10;
	private static long replacementSince;

	static void rememberForReplacement(BreezeSession s) {
		replacementSession = s;
		replacementSince = System.nanoTime();
	}

	/**
	 * Re-runs breeze farming after craft auto-replace made a weapon, continuing the remembered session
	 * (rods, kills, deaths); a plain new run if there is none (or it is older than 10 minutes).
	 */
	public static void rerunAfterReplacement(BotContext ctx, ReplyTarget reply, int rods) {
		BreezeSession s = replacementSession;
		replacementSession = null;
		boolean fresh = s != null && (System.nanoTime() - replacementSince) / 50_000_000L <= REPLACEMENT_TTL;
		cancelRestart(ctx, null);
		start(ctx, fresh ? s : new BreezeSession(Math.max(1, rods), reply), reply);
	}

	/**
	 * Called by {@link BreezeTask#stop} when the run ended because the bot died.
	 *
	 * @param restart false when the run was already finishing: report the death, never restart
	 */
	static void onDied(BotContext ctx, BreezeSession session, BlockPos where, boolean restart) {
		session.deaths++;
		int max = ctx.cfg().breeze.maxDeaths;
		BreezeEvents.log(BreezeEvents.Type.BREEZE_DEATH, "deaths=" + session.deaths + " max=" + max
				+ " pos=" + where.getX() + "," + where.getY() + "," + where.getZ());
		String at = " My items are probably at " + where.getX() + " " + where.getY() + " " + where.getZ() + ".";
		if (!restart) {
			ctx.chat().notifyOwners("Died while finishing breeze farming (not restarting). " + session.summary() + "." + at);
			return;
		}
		if (session.deaths > max) {
			ctx.chat().notifyOwners("Breeze farming stopped: I died (" + session.deaths + " death(s), maxDeaths " + max + "). "
					+ session.summary() + "." + at);
			return;
		}
		if (!ctx.cfg().autoRespawn) {
			ctx.chat().notifyOwners("Breeze farming stopped: I died and autoRespawn is off. " + session.summary() + "." + at);
			return;
		}
		pendingRestart = session;
		aliveSince = -1;
		ctx.chat().notifyOwners("Died during breeze farming (" + session.deaths + "/" + max + " allowed); I will try again after"
				+ " respawning if my gear is still good enough. Any command except status cancels this." + at);
	}

	private static void cancelRestart(BotContext ctx, String why) {
		if (pendingRestart != null) {
			pendingRestart = null;
			if (why != null) {
				Log.info("breeze: restart after death cancelled: " + why);
				if (ctx != null) {
					ctx.chat().notifyOwners("Breeze restart after death cancelled: " + why + ".");
				}
			}
		}
	}

	private static void ensureListener(FarmBot bot) {
		listenerBot = bot;
		if (!listenerRegistered) {
			listenerRegistered = true;
			ClientTickEvents.END_CLIENT_TICK.register(BreezeCommands::afterTick);
		}
	}

	/** Runs after FarmBot's own tick; only does something while a restart after death is pending. */
	private static void afterTick(Minecraft mc) {
		BreezeSession s = pendingRestart;
		FarmBot bot = listenerBot;
		if (s == null || bot == null) {
			return;
		}
		try {
			if (mc.player == null || mc.level == null || mc.gameMode == null || mc.getConnection() == null) {
				pendingRestart = null; // left the world
				Log.info("breeze: restart after death dropped (not in a world)");
				return;
			}
			BotContext ctx = new BotContext(bot, mc, mc.player, mc.level, bot.config(), bot.chat(), bot.tickCount());
			if (!bot.survival().enabled()) {
				cancelRestart(ctx, "automation is paused");
				return;
			}
			if (bot.deaths().isDead() || mc.player.isDeadOrDying()) {
				aliveSince = -1;
				return;
			}
			if (aliveSince < 0) {
				aliveSince = ctx.tick();
			}
			if (ctx.tick() - aliveSince < RESTART_DELAY) {
				return;
			}
			pendingRestart = null;
			if (bot.tasks().current() != null) {
				Log.info("breeze: not restarting, another task is running: " + bot.tasks().current().name());
				return;
			}
			BreezeEvents.log(BreezeEvents.Type.BREEZE_RESTART, "deaths=" + s.deaths + " rods=" + s.rods);
			ctx.chat().reply(s.reply, "Restarting breeze farming after death (" + s.summary() + ").");
			start(ctx, s, s.reply);
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t) {
			pendingRestart = null;
			Log.error("breeze restart failed", t);
		}
	}
}
