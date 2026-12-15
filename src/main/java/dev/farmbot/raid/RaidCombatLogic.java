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
}
