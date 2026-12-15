package dev.farmbot.raid;

import java.util.List;

/**
 * Pure combat decisions of the raid fight (unit tested): attack, block, eat, chase or idle; which shooter to face;
 * the totem swap. Minecraft-free.
 */
public final class RaidCombatLogic {
	/** Ranged raiders this close with line of sight are blocked against. */
	public static final double SHOOTER_RADIUS = 20;
	/** Below this health (and with no target in reach) the bot never stands unshielded and never chases. */
	public static final float LOW_HEALTH = 10f;
	/** Totem into the offhand at or below this health (vanilla only uses a totem held in a hand). */
	public static final float TOTEM_HEALTH = 6f;
	/** The shield goes back into the offhand at or above this health. */
	public static final float SHIELD_BACK_HEALTH = 14f;

	private RaidCombatLogic() {
	}

	public enum Action { ATTACK, BLOCK, EAT, CHASE, IDLE }

	/**
	 * A raider near the bot.
	 *
	 * @param ranged     a pillager (crossbow), illusioner (bow) or witch (potions)
	 * @param charging   a pillager charging its crossbow (the shot is coming)
	 * @param distToSpot horizontal distance from the raid spot (for chasing)
	 */
	public record Threat(int id, boolean ranged, boolean charging, boolean los, double dist, double distToSpot, boolean inReach,
			boolean attackable) {
	}

	/** What to do this tick, and whom to face (-1 = nobody) or chase. */
	public record Decision(Action action, int faceId) {
	}

	/**
	 * @param attackReady attack strength is (almost) full and the bot has aimed for a tick
	 * @param canEat      the bot has food and is not full (food &lt; 20)
	 * @param hasShield   a usable shield in the offhand
	 * @param chaseRadius raid.chaseRadius (0 = never leave the spot)
	 */
	public static Decision decide(List<Threat> threats, boolean attackReady, float health, boolean canEat, boolean hasShield,
			double chaseRadius) {
		Threat melee = nearest(threats, t -> t.attackable() && t.inReach());
		Threat shooter = shooter(threats);
		if (melee != null) {
			// melee targets in reach first; block while the attack recharges
			if (attackReady) {
				return new Decision(Action.ATTACK, melee.id());
			}
			return new Decision(hasShield ? Action.BLOCK : Action.IDLE, melee.id());
		}
		if (shooter != null && hasShield) {
			return new Decision(Action.BLOCK, shooter.id());
		}
		if (health >= LOW_HEALTH && chaseRadius > 0) {
			Threat chase = nearest(threats, t -> t.attackable() && t.distToSpot() <= chaseRadius);
			if (chase != null && shooter == null) {
				return new Decision(Action.CHASE, chase.id());
			}
		}
		if (canEat && shooter == null) {
			return new Decision(Action.EAT, -1); // nothing in reach, nobody aiming: eat (to full between waves)
		}
		if (health < LOW_HEALTH && hasShield) {
			Threat any = nearest(threats, t -> t.attackable());
			return new Decision(Action.BLOCK, any == null ? -1 : any.id()); // never stand unshielded when hurt
		}
		if (shooter != null) {
			return new Decision(Action.IDLE, shooter.id()); // no shield: at least watch the shooter
		}
		return new Decision(Action.IDLE, -1);
	}

	/** The shooter to block against: a charging pillager first, then the nearest ranged raider in sight within range. */
	public static Threat shooter(List<Threat> threats) {
		Threat charging = nearest(threats, t -> t.ranged() && t.los() && t.dist() <= SHOOTER_RADIUS && t.charging());
		return charging != null ? charging : nearest(threats, t -> t.ranged() && t.los() && t.dist() <= SHOOTER_RADIUS);
	}

	private static Threat nearest(List<Threat> threats, java.util.function.Predicate<Threat> p) {
		Threat best = null;
		for (Threat t : threats) {
			if (p.test(t) && (best == null || t.dist() < best.dist())) {
				best = t;
			}
		}
		return best;
	}

	public enum TotemMove { NONE, TO_HOTBAR, TO_OFFHAND, SHIELD_BACK }

	/**
	 * raid.equipTotem with a shield: keep a totem in the hotbar; at low health swap it into the offhand (the shield
	 * goes where the totem was); when healed, the shield goes back.
	 */
	public static TotemMove totem(boolean equipTotem, float health, boolean offhandShield, boolean offhandTotem, boolean totemInHotbar,
			boolean totemInInventory, boolean shieldInInventory) {
		if (!equipTotem) {
			return TotemMove.NONE;
		}
		if (offhandTotem) {
			return health >= SHIELD_BACK_HEALTH && shieldInInventory ? TotemMove.SHIELD_BACK : TotemMove.NONE;
		}
		if (!offhandShield) {
			return TotemMove.NONE; // an empty offhand gets the totem after looting (equipTotem)
		}
		if (health <= TOTEM_HEALTH && (totemInHotbar || totemInInventory)) {
			return TotemMove.TO_OFFHAND;
		}
		if (!totemInHotbar && totemInInventory) {
			return TotemMove.TO_HOTBAR;
		}
		return TotemMove.NONE;
	}

	/**
	 * Defend near a farm after a death: unarmoured, inside a farm zone, no farm task running and raiders around -
	 * leave toward home instead of fighting.
	 */
	public static boolean leaveFarm(int armor, boolean nearZone, boolean farmTaskRunning, int raidersNear) {
		return armor <= 0 && nearZone && !farmTaskRunning && raidersNear > 0;
	}

	// ------------------------------------------------------------------ target priority (raid farm: kill fast)

	/** Raider kinds in kill order: the evoker (totem, summons vexes) first, the witch (heals it) next. */
	public enum Kind { EVOKER, VEX, WITCH, ILLUSIONER, VINDICATOR, RAVAGER, PILLAGER, OTHER }

	/**
	 * A raid target candidate.
	 *
	 * @param vexAttacking a vex charging at / just hit the bot (ranked before the evoker)
	 */
	public record Target(int id, Kind kind, float health, boolean vexAttacking, boolean inReach, boolean attackable, double dist) {
	}

	/** Rank (lower = first): an attacking vex, the evoker, any vex, witch, illusioner, vindicator, ravager, pillager. */
	public static int rank(Target t) {
		if (t.kind() == Kind.VEX && t.vexAttacking()) {
			return 0;
		}
		return switch (t.kind()) {
			case EVOKER -> 1;
			case VEX -> 2;
			case WITCH -> 3;
			case ILLUSIONER -> 4;
			case VINDICATOR -> 5;
			case RAVAGER -> 6;
			case PILLAGER -> 7;
			case OTHER -> 8;
		};
	}

	/** Full-strength hits needed to kill (at least 1). */
	public static int hitsToKill(float health, double damagePerHit) {
		if (damagePerHit <= 0) {
			return Integer.MAX_VALUE;
		}
		return Math.max(1, (int) Math.ceil(health / damagePerHit - 1.0e-9));
	}

	/** In-reach target to hit: best rank, then fewest hits to kill with {@code damage}, then nearest; -1 if none. */
	public static int pickTarget(List<Target> targets, double damage) {
		return pickTarget(targets, damage, -1);
	}

	/**
	 * Like {@link #pickTarget(List, double)}, but keeps the current target ({@code stickyId}) while it is still valid and
	 * no candidate is strictly better by rank or hits to kill - distance jitter between equal raiders never makes the
	 * aim flap (each switch costs the "aimed one tick before" delay).
	 */
	public static int pickTarget(List<Target> targets, double damage, int stickyId) {
		Target best = null;
		Target sticky = null;
		for (Target t : targets) {
			if (!t.attackable() || !t.inReach()) {
				continue;
			}
			if (t.id() == stickyId) {
				sticky = t;
			}
			if (best == null || better(t, best, damage)) {
				best = t;
			}
		}
		if (sticky != null && best != null && rank(best) >= rank(sticky)
				&& hitsToKill(best.health(), damage) >= hitsToKill(sticky.health(), damage)) {
			return sticky.id();
		}
		return best == null ? -1 : best.id();
	}

	private static boolean better(Target a, Target b, double damage) {
		int ra = rank(a);
		int rb = rank(b);
		if (ra != rb) {
			return ra < rb;
		}
		int ha = hitsToKill(a.health(), damage);
		int hb = hitsToKill(b.health(), damage);
		if (ha != hb) {
			return ha < hb;
		}
		return a.dist() < b.dist();
	}

	/** Damage of a full-strength hit with this weapon (vanilla attack damage incl. the base 1; Sharpness 0.5 x level + 0.5). */
	public static double damage(String itemId, int sharpness) {
		String p = itemId.startsWith("minecraft:") ? itemId.substring(10) : itemId;
		double base = switch (p) {
			case "wooden_sword", "golden_sword" -> 4;
			case "stone_sword", "copper_sword" -> 5;
			case "iron_sword" -> 6;
			case "diamond_sword" -> 7;
			case "netherite_sword" -> 8;
			case "wooden_axe", "golden_axe" -> 7;
			case "stone_axe", "copper_axe", "iron_axe", "diamond_axe" -> 9;
			case "netherite_axe" -> 10;
			case "mace" -> 6;
			default -> 1;
		};
		return base + (sharpness > 0 ? 0.5 * sharpness + 0.5 : 0);
	}

	/** A weapon in the inventory: slot, id, Sharpness level, usable by the durability rule, is a sword. */
	public record Weapon(int slot, String id, int sharpness, boolean usable, boolean sword) {
	}

	/** Best damage per hit (one-tapping), never a retired tool, no sword while sweeping would hit bystanders; -1 = hand. */
	public static int bestWeapon(List<Weapon> weapons, boolean allowSwords) {
		int best = -1;
		double bestDmg = 1;
		for (Weapon w : weapons) {
			if (!w.usable() || w.sword() && !allowSwords) {
				continue;
			}
			double d = damage(w.id(), w.sharpness());
			if (d > bestDmg) {
				bestDmg = d;
				best = w.slot();
			}
		}
		return best;
	}

	/**
	 * Critical hit: with raid.critHits, attack ready and the target in reach, jump when on the ground (no low
	 * ceiling, standing still on the spot); strike while falling (velocity.y &lt; 0, not on the ground).
	 */
	public enum CritStep { JUMP, STRIKE, WAIT, NORMAL }

	public static CritStep crit(boolean enabled, boolean ready, boolean onGround, double velocityY, boolean lowCeiling,
			boolean standingStill, boolean jumped) {
		if (!enabled || !ready || lowCeiling) {
			return CritStep.NORMAL;
		}
		if (onGround) {
			return jumped ? CritStep.NORMAL : standingStill ? CritStep.JUMP : CritStep.NORMAL;
		}
		return velocityY < 0 ? CritStep.STRIKE : CritStep.WAIT;
	}

	// ------------------------------------------------------------------ sweeping edge

	/** Sweep area around the target (vanilla Player.doSweepAttack: bounding box inflated by 1, 0.25, 1). */
	public static final double SWEEP_XZ = 1.0;
	public static final double SWEEP_Y = 0.25;
	/** ... and closer than 3 blocks to the player (distanceToSqr &lt; 9). */
	public static final double SWEEP_PLAYER_DIST_SQ = 9.0;

	/**
	 * Vanilla 26.4 Player.isSweepAttack(fullStrength, crit, sprintKnockback): full strength (attack strength &gt; 0.9),
	 * not a critical hit, not a sprint-knockback hit, on the ground, horizontal movement this tick below
	 * (speed x 2.5)^2, and a sword in the main hand.
	 */
	public static boolean sweepConditions(boolean sword, float attackStrength, boolean onGround, boolean sprinting,
			double horizontalMoveSq, double speed, boolean crit) {
		boolean fullStrength = attackStrength > 0.9f;
		boolean sprintKnockback = sprinting && fullStrength;
		double limit = speed * 2.5;
		return fullStrength && !crit && !sprintKnockback && onGround && horizontalMoveSq < limit * limit && sword;
	}

	/**
	 * A target for a sweeping sword.
	 *
	 * @param sweepRaiders other raiders the sweep would hit (in the target's sweep area, within 3 blocks of the bot)
	 * @param bystander    a villager, golem, player, animal or named/tamed mob is in that area (no sweep then)
	 */
	public record SweepTarget(Target target, int sweepRaiders, boolean bystander) {
	}

	/**
	 * With a sweeping sword: the in-reach target whose sweep hits the most other raiders (areas with a bystander are
	 * excluded), ties by kill priority, then fewest hits, then nearest; -1 if every area has a bystander (fall back
	 * to a non-sweeping hit on the priority target).
	 */
	public static int pickSweepTarget(List<SweepTarget> targets, double damage) {
		return pickSweepTarget(targets, damage, -1);
	}

	/** Like {@link #pickSweepTarget(List, double)}, keeping {@code stickyId} unless another target is strictly better. */
	public static int pickSweepTarget(List<SweepTarget> targets, double damage, int stickyId) {
		SweepTarget best = null;
		SweepTarget sticky = null;
		for (SweepTarget st : targets) {
			Target t = st.target();
			if (!t.attackable() || !t.inReach() || st.bystander()) {
				continue;
			}
			if (t.id() == stickyId) {
				sticky = st;
			}
			if (best == null || st.sweepRaiders() > best.sweepRaiders()
					|| st.sweepRaiders() == best.sweepRaiders() && better(t, best.target(), damage)) {
				best = st;
			}
		}
		if (sticky != null && best != null && best.sweepRaiders() <= sticky.sweepRaiders()
				&& (best.sweepRaiders() < sticky.sweepRaiders() || rank(best.target()) >= rank(sticky.target()))) {
			return sticky.target().id();
		}
		return best == null ? -1 : best.target().id();
	}

	/**
	 * Prefer the Sweeping Edge sword over a harder-hitting weapon when the sweep hits 2 or more raiders, or when the
	 * other weapon hits at most 2 damage harder.
	 */
	public static boolean preferSweepSword(int raidersHit, double sweepSwordDamage, double otherDamage) {
		return raidersHit >= 2 || otherDamage - sweepSwordDamage <= 2.0;
	}

	// ------------------------------------------------------------------ strike now (1-HP raiders on the kill cell)

	/**
	 * Damage at attack strength {@code s} (vanilla 26.4 Player.attack): base x (0.2 + 0.8 s^2) + enchantment bonus x s
	 * (no crit).
	 */
	public static double damageAt(double baseDamage, double enchantBonus, float s) {
		float c = Math.max(0f, Math.min(1f, s));
		return baseDamage * (0.2 + 0.8 * c * c) + enchantBonus * c;
	}

	/** A weak hit now kills: strike without waiting for full strength. */
	public static boolean strikeNow(float targetHealth, double damageNow) {
		return targetHealth > 0 && damageNow >= targetHealth;
	}

	/** Ticks until full strength from strength {@code s} with a cooldown of {@code delayTicks}. */
	public static int ticksToFull(float s, float delayTicks) {
		return Math.max(0, (int) Math.ceil((1f - Math.max(0f, Math.min(1f, s))) * delayTicks - 1.0e-6));
	}

	/**
	 * With a sweeping sword and {@code raidersInSweep} (target included) killable raiders: wait for one full-strength
	 * sweep when that comes sooner than killing them one by one (one weak hit per tick).
	 */
	public static boolean sweepBeatsSpam(int raidersInSweep, int ticksToFull) {
		return raidersInSweep >= 2 && ticksToFull < raidersInSweep;
	}

	// ------------------------------------------------------------------ strike gate (one decision per tick)

	/** Ticks a full-strength sweep may wait for its conditions (standing still ...) before a plain hit is made. */
	public static final int MAX_SWEEP_WAIT = 10;

	public enum Strike { NOW, SHIELD, WAIT }

	/** The gate's answer and why (for RAID_FIGHT_DECISION). */
	public record Gate(Strike strike, String reason) {
	}

	/**
	 * Whether to swing this tick at the chosen target.
	 *
	 * @param aimed          the bot turned to this target at least one tick ago
	 * @param strength       current attack strength (0..1)
	 * @param killsNow       a hit at this strength kills the target
	 * @param swordInHand    a sword is held (a hit above 0.9 strength may sweep)
	 * @param useSweep       a Sweeping Edge sword is used on purpose (no bystander in the area)
	 * @param raidersInSweep raiders the sweep would hit, target included
	 * @param ticksToFull    ticks until full strength
	 * @param sweepOk        vanilla sweep conditions hold right now
	 * @param sweepWaited    ticks the full-strength sweep has already waited for its conditions
	 */
	public static Gate strikeGate(boolean aimed, float strength, boolean killsNow, boolean swordInHand, boolean useSweep,
			int raidersInSweep, int ticksToFull, boolean sweepOk, int sweepWaited) {
		if (!aimed) {
			return new Gate(Strike.WAIT, "turning");
		}
		boolean full = strength >= 0.95f;
		if (!full) {
			if (!killsNow) {
				return new Gate(Strike.SHIELD, "recharging");
			}
			if (useSweep && sweepBeatsSpam(raidersInSweep, ticksToFull)) {
				return new Gate(Strike.SHIELD, "waiting_for_sweep");
			}
			if (strength <= 0.9f || !swordInHand) {
				return new Gate(Strike.NOW, "kills_now");
			}
			// 0.9-0.95 with a sword: a hit could sweep but is not a full-strength one - the full one is a tick away
			return new Gate(Strike.SHIELD, "almost_full");
		}
		if (useSweep && !sweepOk && sweepWaited < MAX_SWEEP_WAIT) {
			return new Gate(Strike.WAIT, "sweep_conditions");
		}
		return new Gate(Strike.NOW, useSweep && sweepOk ? "full_sweep" : "full");
	}
}
