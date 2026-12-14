package dev.farmbot.breeze;

import dev.farmbot.chat.ReplyTarget;

/**
 * One {@code breeze} run as ordered by the owner. Survives a restart after death (if {@code maxDeaths}
 * allows one), so the rod count, deaths and time limit continue.
 */
final class BreezeSession {
	final int target;
	final ReplyTarget reply;
	int rods;
	int keys;
	int kills;
	int deaths;
	/** Tick when the bot first arrived at the spot (time limit start), -1 before. */
	long arrivedTick = -1;

	BreezeSession(int target, ReplyTarget reply) {
		this.target = target;
		this.reply = reply == null ? ReplyTarget.LOCAL : reply;
	}

	String summary() {
		return rods + "/" + target + " breeze rods" + (keys > 0 ? ", " + keys + " trial key(s)" : "")
				+ ", " + kills + " breeze(s) killed" + (deaths > 0 ? ", " + deaths + " death(s)" : "");
	}
}
