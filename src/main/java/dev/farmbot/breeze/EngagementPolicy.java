package dev.farmbot.breeze;

/**
 * Whether the bot may start or continue fighting breezes right now. Safety first: every rule that is not
 * met means "do not fight". Minecraft-free.
 */
public final class EngagementPolicy {
	public enum Verdict {
		ENGAGE(""),
		NO_CHESTPLATE("no chestplate equipped"),
		LOW_ARMOR("too little armor"),
		NO_WEAPON("no usable sword, axe or mace"),
		LOW_HEALTH("health too low"),
		NEAR_EDGE("standing within 2 blocks of a drop of 4+ blocks"),
		NOT_ON_GROUND("not on solid ground"),
		TOO_MANY_DEATHS("died too often"),
		TIME_UP("time limit reached");

		public final String reason;

		Verdict(String reason) {
			this.reason = reason;
		}

		/** Gear problems end the run; the others only pause fighting. */
		public boolean endsRun() {
			return this == NO_CHESTPLATE || this == LOW_ARMOR || this == NO_WEAPON || this == TOO_MANY_DEATHS || this == TIME_UP;
		}
	}

	/** Everything the decision needs. */
	public record Input(float health, int minHealth, int armor, int minArmor, boolean chestplate, boolean weapon,
			boolean nearDrop, boolean onGround, int deaths, int maxDeaths, boolean timeUp) {
	}

	public enum CooldownAction { WAIT, LEAVE }

	private EngagementPolicy() {
	}

	/** Gear check done before the run starts and every tick (armor can break, weapons can retire). */
	public static Verdict gear(boolean chestplate, int armor, int minArmor, boolean weapon) {
		if (!chestplate) {
			return Verdict.NO_CHESTPLATE;
		}
		if (armor < minArmor) {
			return Verdict.LOW_ARMOR;
		}
		if (!weapon) {
			return Verdict.NO_WEAPON;
		}
		return Verdict.ENGAGE;
	}

	public static Verdict decide(Input in) {
		if (in.timeUp()) {
			return Verdict.TIME_UP;
		}
		if (in.deaths() > in.maxDeaths()) {
			return Verdict.TOO_MANY_DEATHS;
		}
		Verdict g = gear(in.chestplate(), in.armor(), in.minArmor(), in.weapon());
		if (g != Verdict.ENGAGE) {
			return g;
		}
		// airborne / ledge handling comes before low health: backing off must never start mid-air or at an edge
		if (!in.onGround()) {
			return Verdict.NOT_ON_GROUND;
		}
		if (in.nearDrop()) {
			return Verdict.NEAR_EDGE;
		}
		if (!(in.health() >= in.minHealth())) { // NaN-safe
			return Verdict.LOW_HEALTH;
		}
		return Verdict.ENGAGE;
	}

	/** Ticks without any living breeze in engagement range before spawner problems end the run (~30 s). */
	public static final int QUIET_TICKS = 20 * 30;

	/**
	 * Whether the spawner situation ends the run. Breezes nearby (summoned, from a spawner the client cannot
	 * read, ...) are always fought first: no spawners, other-mob spawners only, or inactive spawners end
	 * the run only after {@link #QUIET_TICKS} without a living breeze in range (inactive: also that long
	 * inactive). Cooldown is decided by {@link #onCooldown}; active spawners never end it.
	 *
	 * @param quietTicks    ticks since a living breeze was last within engagement range
	 * @param inactiveTicks ticks the situation has been INACTIVE (ignored otherwise)
	 */
	public static boolean endForSpawners(SpawnerStates.Situation s, long quietTicks, long inactiveTicks) {
		if (quietTicks < QUIET_TICKS) {
			return false;
		}
		return switch (s) {
			case NO_SPAWNERS, ONLY_OTHER_MOBS -> true;
			case INACTIVE -> inactiveTicks >= QUIET_TICKS;
			default -> false;
		};
	}

	/**
	 * All spawners are on cooldown: wait only if the config says so and even the upper estimate of the
	 * remaining cooldown fits into the time left; otherwise leave (go home and report).
	 */
	public static CooldownAction onCooldown(boolean waitForCooldown, SpawnerStates.Estimate remaining, long ticksLeft) {
		if (!waitForCooldown || remaining == null) {
			return CooldownAction.LEAVE;
		}
		return remaining.maxTicks() <= ticksLeft ? CooldownAction.WAIT : CooldownAction.LEAVE;
	}
}
