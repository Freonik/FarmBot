package dev.farmbot.breeze;

import java.util.List;
import java.util.Locale;

/**
 * Interpretation of trial spawner states (block state property {@code trial_spawner_state}, values as
 * in 26.4 {@code TrialSpawnerState.getSerializedName()}) and of the mob a spawner shows. Minecraft-free.
 */
public final class SpawnerStates {
	/** Vanilla {@code TrialSpawner.DEFAULT_TARGET_COOLDOWN_LENGTH}: 36000 ticks = 30 minutes. */
	public static final long VANILLA_COOLDOWN_TICKS = 36_000L;

	public enum Phase {
		INACTIVE, WAITING_FOR_PLAYERS, ACTIVE, WAITING_FOR_REWARD_EJECTION, EJECTING_REWARD, COOLDOWN, UNKNOWN;

		/** Spawns (or is about to spawn) mobs when a player is near: worth standing in range and fighting. */
		public boolean fightable() {
			return this == WAITING_FOR_PLAYERS || this == ACTIVE;
		}

		/** All mobs killed, the reward (possibly trial keys) is about to be or being ejected. */
		public boolean rewarding() {
			return this == WAITING_FOR_REWARD_EJECTION || this == EJECTING_REWARD;
		}
	}

	/** What a spawner spawns, as far as the client knows. */
	public enum Mob { BREEZE, OTHER, UNKNOWN }

	/** What the bot should do given all relevant spawners around the spot. */
	public enum Situation {
		/** No trial spawner at all. */
		NO_SPAWNERS,
		/** Only spawners that are known to spawn something other than breezes. */
		ONLY_OTHER_MOBS,
		/** At least one breeze (or unknown) spawner can be activated / is active. */
		ENGAGE,
		/** None fightable, but one is about to eject its reward: wait and collect. */
		REWARD,
		/** All breeze/unknown spawners are on cooldown. */
		COOLDOWN,
		/** All breeze/unknown spawners are inactive (peaceful, spawning disabled, ...). */
		INACTIVE
	}

	/** One spawner as seen by the client. */
	public record Entry(Phase phase, Mob mob) {
	}

	/** Remaining cooldown estimate in ticks; {@code exact} if the start of the cooldown was observed. */
	public record Estimate(long minTicks, long maxTicks, boolean exact) {
		public String describe() {
			long maxMin = (maxTicks + 1199) / 1200;
			if (exact) {
				return "about " + maxMin + " min";
			}
			return "up to " + maxMin + " min";
		}
	}

	private SpawnerStates() {
	}

	public static Phase parse(String serializedName) {
		if (serializedName == null) {
			return Phase.UNKNOWN;
		}
		return switch (serializedName.trim().toLowerCase(Locale.ROOT)) {
			case "inactive" -> Phase.INACTIVE;
			case "waiting_for_players" -> Phase.WAITING_FOR_PLAYERS;
			case "active" -> Phase.ACTIVE;
			case "waiting_for_reward_ejection" -> Phase.WAITING_FOR_REWARD_EJECTION;
			case "ejecting_reward" -> Phase.EJECTING_REWARD;
			case "cooldown" -> Phase.COOLDOWN;
			default -> Phase.UNKNOWN;
		};
	}

	/** Entity id from the spawner's spawn data ("minecraft:breeze"); empty/null = unknown. */
	public static Mob mob(String entityId) {
		if (entityId == null || entityId.isBlank()) {
			return Mob.UNKNOWN;
		}
		String id = entityId.trim().toLowerCase(Locale.ROOT);
		return id.equals("minecraft:breeze") || id.equals("breeze") ? Mob.BREEZE : Mob.OTHER;
	}

	/** A later known mob wins over UNKNOWN; a known mob is kept while the client shows nothing. */
	public static Mob merge(Mob before, Mob now) {
		if (now == null || now == Mob.UNKNOWN) {
			return before == null ? Mob.UNKNOWN : before;
		}
		return now;
	}

	/** Spawners we may engage: breeze spawners, or ones whose mob the client does not know. */
	public static boolean relevant(Entry e) {
		return e != null && e.mob() != Mob.OTHER;
	}

	public static Situation assess(List<Entry> spawners) {
		if (spawners == null || spawners.isEmpty()) {
			return Situation.NO_SPAWNERS;
		}
		boolean anyRelevant = false;
		boolean reward = false;
		boolean cooldown = false;
		for (Entry e : spawners) {
			if (!relevant(e)) {
				continue;
			}
			anyRelevant = true;
			if (e.phase().fightable()) {
				return Situation.ENGAGE;
			}
			reward |= e.phase().rewarding();
			cooldown |= e.phase() == Phase.COOLDOWN;
		}
		if (!anyRelevant) {
			return Situation.ONLY_OTHER_MOBS;
		}
		if (reward) {
			return Situation.REWARD;
		}
		// UNKNOWN phases count as inactive (nothing to fight now)
		return cooldown ? Situation.COOLDOWN : Situation.INACTIVE;
	}

	/**
	 * Cooldown estimate. {@code sawStart}: the bot saw the spawner switch into cooldown at {@code since};
	 * otherwise {@code since} is when the bot first saw it already in cooldown (so the cooldown has at most
	 * {@code cooldownTicks - (now - since)} left, possibly much less).
	 */
	public static Estimate remaining(long now, long since, boolean sawStart, long cooldownTicks) {
		long elapsed = Math.max(0, now - since);
		long left = Math.max(0, cooldownTicks - elapsed);
		return sawStart ? new Estimate(left, left, true) : new Estimate(0, left, false);
	}

	/** The soonest estimate among several spawners (by the upper bound). */
	public static Estimate soonest(List<Estimate> all) {
		Estimate best = null;
		if (all != null) {
			for (Estimate e : all) {
				if (e != null && (best == null || e.maxTicks() < best.maxTicks())) {
					best = e;
				}
			}
		}
		return best == null ? new Estimate(0, VANILLA_COOLDOWN_TICKS, false) : best;
	}
}
