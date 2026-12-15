package dev.farmbot.raid;

import java.util.Collection;
import java.util.List;

/**
 * Pure logic of the raid farm: the cycle state machine, the raid bar reading, wave counting, target
 * choice, bottle choice and stop conditions. Minecraft-free (unit tested).
 */
public final class RaidLogic {
	private RaidLogic() {
	}

	public enum Phase { TRAVEL, SETTLE, DRINK, TRIGGER, ARMED, FIGHT, LOOT, DEPOSIT, COOLDOWN, DONE }

	/** Raid-related effect of the bot: none, Bad Omen (from a bottle) or Raid Omen (raid about to start). */
	public enum Omen { NONE, BAD, RAID }

	/** The raid boss bar as the client shows it. */
	public enum Bar { NONE, ACTIVE, VICTORY, DEFEAT }

	/**
	 * Everything one decision needs.
	 *
	 * @param atSpot       standing on the spot (within the tolerance)
	 * @param raidersNear  living raiders (incl. vexes) within ~32 blocks of the spot
	 * @param hero         Hero of the Village appeared during this raid (it was not there when the fight began)
	 * @param phaseTicks   ticks spent in the current phase
	 * @param drinkFailed  the task could not drink a bottle (or no effect appeared)
	 */
	public record Inputs(boolean atSpot, Omen omen, Bar bar, int raidersNear, boolean hero, int bottles, long phaseTicks,
			int triggerTicks, int armedTicks, int cooldownTicks, boolean drinkFailed, boolean lootDone, boolean needDeposit,
			boolean depositDone, boolean raiderInReach, long ticksSinceRaider, boolean barReadable) {
		/**
		 * Without the newer fields: no raider in reach, the last raider seen {@code phaseTicks} ago (or now when one is
		 * near), raid bar readable.
		 */
		public Inputs(boolean atSpot, Omen omen, Bar bar, int raidersNear, boolean hero, int bottles, long phaseTicks,
				int triggerTicks, int armedTicks, int cooldownTicks, boolean drinkFailed, boolean lootDone, boolean needDeposit,
				boolean depositDone) {
			this(atSpot, omen, bar, raidersNear, hero, bottles, phaseTicks, triggerTicks, armedTicks, cooldownTicks, drinkFailed,
					lootDone, needDeposit, depositDone, false, raidersNear > 0 ? 0 : phaseTicks, true);
		}
	}

	/** Next phase plus what happened: an event to log (or null) and, for DONE, the reason. */
	public record Step(Phase next, RaidEvents.Type event, String reason) {
		static Step stay(Phase p) {
			return new Step(p, null, null);
		}
	}

	/** Ticks with no raider and no raid bar after which a fight counts as over. */
	public static final int QUIET_END_TICKS = 100;
	/** ... when the raid bar cannot be read: counted from the last raider seen (waves come every ~15 s). */
	public static final int QUIET_END_UNREADABLE_TICKS = 20 * 20;
	/** SETTLE gives up when a raid bar or raiders keep it waiting this long. */
	public static final int SETTLE_TIMEOUT_TICKS = 20 * 120;
	/** Ticks without raiders before raiders appearing again count as a new wave. */
	public static final int WAVE_GAP_TICKS = 60;

	public static Step next(Phase p, Inputs in) {
		// raiders in reach while the bot holds the spot: fight now, whatever the bar shows (it may be unreadable)
		if (in.raiderInReach()) {
			switch (p) {
				case SETTLE, DRINK, TRIGGER, ARMED -> {
					return new Step(Phase.FIGHT, RaidEvents.Type.RAID_STARTED, "raiders_in_reach");
				}
				case LOOT, COOLDOWN -> {
					return new Step(Phase.FIGHT, null, "resumed"); // the raid was not over (another wave)
				}
				default -> {
				}
			}
		}
		switch (p) {
			case TRAVEL -> {
				return in.atSpot() ? new Step(Phase.SETTLE, null, null) : Step.stay(p);
			}
			case SETTLE -> {
				if (!in.atSpot()) {
					return new Step(Phase.TRAVEL, null, null);
				}
				if (in.bar() == Bar.ACTIVE && in.raidersNear() > 0) {
					return new Step(Phase.FIGHT, RaidEvents.Type.RAID_STARTED, "already_active");
				}
				if (in.bar() != Bar.NONE || in.raidersNear() > 0) {
					if (in.phaseTicks() >= SETTLE_TIMEOUT_TICKS) {
						return new Step(Phase.DONE, null, "a raid bar or raiders kept me waiting at the spot for "
								+ SETTLE_TIMEOUT_TICKS / 20 + " s");
					}
					return Step.stay(p); // wait until no raid is active and no raider is near
				}
				if (in.omen() == Omen.RAID) {
					return new Step(Phase.ARMED, null, null);
				}
				if (in.omen() == Omen.BAD) {
					return new Step(Phase.TRIGGER, null, null);
				}
				if (in.bottles() <= 0) {
					return new Step(Phase.DONE, null, "no ominous bottles left");
				}
				return new Step(Phase.DRINK, null, null);
			}
			case DRINK -> {
				if (in.omen() != Omen.NONE) {
					return new Step(in.omen() == Omen.RAID ? Phase.ARMED : Phase.TRIGGER, RaidEvents.Type.RAID_DRINK, null);
				}
				if (in.drinkFailed()) {
					return new Step(Phase.DONE, null, "drinking an ominous bottle gave no Bad Omen");
				}
				if (in.raidersNear() > 0) {
					return new Step(Phase.SETTLE, null, "raiders_near"); // never drink while raiders are within 32 blocks
				}
				return Step.stay(p);
			}
			case TRIGGER -> {
				if (in.bar() == Bar.ACTIVE || in.raidersNear() > 0) {
					return new Step(Phase.FIGHT, RaidEvents.Type.RAID_STARTED, null);
				}
				if (in.omen() == Omen.RAID) {
					return new Step(Phase.ARMED, null, null); // the raid starts where the bot stands: stop jumping
				}
				if (in.omen() == Omen.NONE) {
					return new Step(Phase.DONE, null, "Bad Omen ended without a raid");
				}
				if (in.phaseTicks() >= in.triggerTicks()) {
					return new Step(Phase.DONE, RaidEvents.Type.RAID_TRIGGER_TIMEOUT, "no raid started after jumping for "
							+ in.triggerTicks() / 20 + " s (is the spot on the trigger?)");
				}
				return Step.stay(p);
			}
			case ARMED -> {
				if (in.bar() == Bar.ACTIVE || in.raidersNear() > 0) {
					return new Step(Phase.FIGHT, RaidEvents.Type.RAID_STARTED, null);
				}
				if (in.phaseTicks() >= in.armedTicks()) {
					return new Step(Phase.DONE, RaidEvents.Type.RAID_TRIGGER_TIMEOUT, "Raid Omen but no raid started");
				}
				return Step.stay(p);
			}
			case FIGHT -> {
				if (in.bar() == Bar.VICTORY) {
					return new Step(Phase.LOOT, RaidEvents.Type.RAID_WON, "victory");
				}
				if (in.bar() == Bar.DEFEAT) {
					return new Step(Phase.LOOT, RaidEvents.Type.RAID_LOST, "defeat");
				}
				long quiet = in.barReadable() ? QUIET_END_TICKS : QUIET_END_UNREADABLE_TICKS;
				if (in.bar() == Bar.NONE && in.raidersNear() == 0 && in.ticksSinceRaider() >= quiet && in.phaseTicks() >= QUIET_END_TICKS) {
					return in.hero() ? new Step(Phase.LOOT, RaidEvents.Type.RAID_WON, "hero_of_the_village")
							: new Step(Phase.LOOT, RaidEvents.Type.RAID_LOST, "ended_without_victory");
				}
				return Step.stay(p);
			}
			case LOOT -> {
				if (!in.lootDone()) {
					return Step.stay(p);
				}
				return new Step(in.needDeposit() ? Phase.DEPOSIT : Phase.COOLDOWN, null, null);
			}
			case DEPOSIT -> {
				return in.depositDone() ? new Step(Phase.TRAVEL, null, null) : Step.stay(p);
			}
			case COOLDOWN -> {
				return in.phaseTicks() >= in.cooldownTicks() ? new Step(Phase.SETTLE, null, null) : Step.stay(p);
			}
			default -> {
				return Step.stay(Phase.DONE);
			}
		}
	}

	/**
	 * Stop conditions, checked only between raids (SETTLE/COOLDOWN): won enough raids, or the time limit.
	 *
	 * @param targetRaids 0 = no limit
	 * @param limitTicks  0 = no limit
	 * @return the reason, or null to continue
	 */
	public static String stopReason(int won, int targetRaids, long elapsedTicks, long limitTicks) {
		if (targetRaids > 0 && won >= targetRaids) {
			return "won " + won + " raid(s)";
		}
		if (limitTicks > 0 && elapsedTicks >= limitTicks) {
			return "time limit of " + limitTicks / 1200 + " min reached";
		}
		return null;
	}

	/** Raid bar state from the translation keys found in a boss bar name (root and siblings). */
	public static Bar bar(Collection<String> keys) {
		Bar b = Bar.NONE;
		for (String k : keys) {
			if (k.startsWith("event.minecraft.raid.victory")) {
				return Bar.VICTORY;
			}
			if (k.startsWith("event.minecraft.raid.defeat")) {
				return Bar.DEFEAT;
			}
			if (k.equals("event.minecraft.raid") || k.startsWith("event.minecraft.raid.raiders_remaining")) {
				b = Bar.ACTIVE;
			}
		}
		return b;
	}

	/** Counts waves: raiders appearing after at least {@link #WAVE_GAP_TICKS} without any. */
	public static final class WaveCounter {
		private long lastSeen = Long.MIN_VALUE / 2;
		private int waves;

		/** @return true when this update starts a new wave */
		public boolean update(int raidersNear, long tick) {
			boolean newWave = false;
			if (raidersNear > 0) {
				if (tick - lastSeen > WAVE_GAP_TICKS) {
					waves++;
					newWave = true;
				}
				lastSeen = tick;
			}
			return newWave;
		}

		public int waves() {
			return waves;
		}

		public void reset() {
			lastSeen = Long.MIN_VALUE / 2;
			waves = 0;
		}
	}

	/** What an entity is, as far as target choice is concerned. */
	public enum Kind { RAIDER, VEX, VILLAGER, GOLEM, PLAYER, OTHER }

	/** A candidate target near the bot. */
	public record Candidate(int id, Kind kind, boolean named, boolean owned, boolean inReach, double distSq) {
	}

	/** Raiders (illagers, witches, ravagers) and vexes only; never named or owned mobs, villagers, golems, players. */
	public static boolean attackable(Candidate c) {
		return (c.kind() == Kind.RAIDER || c.kind() == Kind.VEX) && !c.named() && !c.owned();
	}

	/** Nearest attackable candidate in reach; -1 if none. */
	public static int target(List<Candidate> cands) {
		int best = -1;
		double bestD = Double.MAX_VALUE;
		for (Candidate c : cands) {
			if (attackable(c) && c.inReach() && c.distSq() < bestD) {
				bestD = c.distSq();
				best = c.id();
			}
		}
		return best;
	}

	/** An ominous bottle stack: inventory slot and level (amplifier + 1, 1-5). */
	public record Bottle(int slot, int level) {
	}

	/**
	 * Bottle to drink: one of {@code preferredLevel} if set (1-5) and present, else the lowest level
	 * (a level-1 raid is the easiest and still drops loot); -1 if none.
	 */
	public static int chooseBottle(List<Bottle> bottles, int preferredLevel) {
		int best = -1;
		int bestLevel = Integer.MAX_VALUE;
		for (Bottle b : bottles) {
			if (preferredLevel > 0 && b.level() == preferredLevel) {
				return b.slot();
			}
			if (b.level() < bestLevel) {
				bestLevel = b.level();
				best = b.slot();
			}
		}
		return best;
	}

	/** True when the inventory is at least {@code depositAtPercent} full (used slots of the 36). */
	public static boolean needDeposit(int usedSlots, int totalSlots, int depositAtPercent) {
		return totalSlots > 0 && usedSlots * 100 >= depositAtPercent * totalSlots;
	}

	/** Items picked up after a raid (crossbows only when kept). */
	public static boolean wantedLoot(String itemId, boolean keepCrossbows) {
		return switch (itemId) {
			case "minecraft:emerald", "minecraft:totem_of_undying", "minecraft:ominous_bottle", "minecraft:saddle" -> true;
			case "minecraft:crossbow" -> keepCrossbows;
			default -> false;
		};
	}
}
