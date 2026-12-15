package dev.farmbot.core;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.UseKey;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.core.BlockPos;

/** Detects death, reports it, optionally respawns and optionally resumes the previous work task. */
public final class DeathHandler {
	private static final int RESPAWN_DELAY = 20;
	private static final int RESPAWN_RETRY = 100;
	private static final int MAX_RESPAWN_TRIES = 5;
	private static final int RESUME_DELAY = 60;

	private boolean dead;
	private long diedAt;
	private long lastRespawnTry;
	private int respawnTries;
	private BotCommand resumeCommand;
	private ReplyTarget resumeOwner;
	private String deathDimension;
	private long resumeAt = -1;
	private String lastDeathMessage = "";
	private long lastDeathMessageAt = -1000;
	private boolean hardcoreReported;

	public boolean isDead() {
		return dead;
	}

	/** Called for system chat lines; remembers vanilla death messages ("death.*" translations). */
	public void onDeathMessage(String text, long tick) {
		lastDeathMessage = text;
		lastDeathMessageAt = tick;
	}

	public void tick(BotContext ctx) {
		var p = ctx.player();
		boolean deadNow = p.isDeadOrDying() || p.getHealth() <= 0;
		if (deadNow && !dead) {
			onDeath(ctx);
		} else if (dead && !deadNow) {
			onRespawned(ctx);
		}
		if (dead) {
			tryRespawn(ctx);
			return;
		}
		if (ctx.mc().gui.screen() instanceof DeathScreen && ctx.cfg().autoRespawn) {
			ctx.mc().gui.setScreen(null); // respawned but the death screen is still open
		}
		if (resumeAt >= 0 && ctx.tick() >= resumeAt) {
			resumeAt = -1;
			BotCommand cmd = resumeCommand;
			ReplyTarget owner = resumeOwner;
			resumeCommand = null;
			if (cmd != null && ctx.bot().tasks().current() == null) {
				if (deathDimension != null && !deathDimension.equals(ctx.dimension())) {
					ctx.chat().reply(owner, "Not resuming '" + cmd.describe() + "': I respawned in another dimension.");
				} else {
					ctx.chat().reply(owner, "Resuming after death: " + cmd.describe());
					ctx.bot().commands().execute(ctx, cmd, owner);
				}
			}
		}
	}

	private void onDeath(BotContext ctx) {
		dead = true;
		diedAt = ctx.tick();
		respawnTries = 0;
		lastRespawnTry = ctx.tick();
		ctx.bot().stats().deaths++;
		BotCommand cmd = ctx.bot().tasks().currentCommand();
		ReplyTarget owner = ctx.bot().tasks().owner();
		ctx.bot().tasks().cancel(ctx, "died");
		ctx.bot().survival().stopAll(ctx);
		UseKey.release(ctx.mc());
		BaritoneBridge.cancelAll();
		BlockPos pos = ctx.player().blockPosition();
		deathDimension = ctx.dimension();
		String cause = ctx.tick() - lastDeathMessageAt <= 40 ? lastDeathMessage : "";
		// a breeze run restarts itself after death (breeze.maxDeaths, gear checks): never a second restart here
		// raids and mob farms resume only per their own config (not the general resumeAfterDeath)
		boolean resume = cmd != null && cmd.type() != BotCommand.Type.BREEZE
				&& (cmd.type() == BotCommand.Type.RAID ? ctx.cfg().raid.resumeAfterDeath
						: cmd.type() == BotCommand.Type.MOBFARM ? ctx.cfg().mobfarm.resumeAfterDeath : ctx.cfg().resumeAfterDeath);
		resumeCommand = resume ? cmd : null;
		resumeOwner = owner;
		Log.event(Events.Type.DIED, "pos=" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + " dim=" + deathDimension
				+ " task=" + (cmd == null ? "none" : cmd.describe().replace(' ', '_'))
				+ (cause.isEmpty() ? "" : " cause=" + cause));
		ctx.chat().notifyOwners("I died at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " (" + deathDimension + ")"
				+ (cause.isEmpty() ? "" : ": " + cause)
				+ (cmd == null ? "" : ". Task was: " + cmd.describe()));
	}

	private void tryRespawn(BotContext ctx) {
		if (!ctx.cfg().autoRespawn || ctx.tick() - diedAt < RESPAWN_DELAY) {
			return;
		}
		if (ctx.level().getLevelData().isHardcore()) {
			if (!hardcoreReported) {
				hardcoreReported = true;
				ctx.chat().notifyOwners("Hardcore world: not respawning.");
			}
			return;
		}
		if (respawnTries >= MAX_RESPAWN_TRIES || respawnTries > 0 && ctx.tick() - lastRespawnTry < RESPAWN_RETRY) {
			return;
		}
		respawnTries++;
		lastRespawnTry = ctx.tick();
		Log.info("Respawning (try " + respawnTries + ")");
		ctx.player().respawn();
	}

	private void onRespawned(BotContext ctx) {
		dead = false;
		Log.info("Respawned");
		if (resumeCommand != null) {
			resumeAt = ctx.tick() + RESUME_DELAY;
		}
	}

	/** Forgets a pending resume-after-death (stop / pause / emergency stop). */
	public void cancelResume() {
		if (resumeCommand != null || resumeAt >= 0) {
			Log.info("Pending resume after death cancelled");
		}
		resumeCommand = null;
		resumeAt = -1;
	}

	public void reset() {
		dead = false;
		resumeCommand = null;
		resumeAt = -1;
		respawnTries = 0;
		hardcoreReported = false;
	}
}
