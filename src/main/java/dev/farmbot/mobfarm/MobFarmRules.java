package dev.farmbot.mobfarm;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Mob-farm decisions without Minecraft types (unit tested): targets, stop conditions, deposits, tallies. */
public final class MobFarmRules {
	public static final String ENDERMAN = "minecraft:enderman";
	public static final String ZOMBIFIED_PIGLIN = "minecraft:zombified_piglin";
	/** Attacking one angers the group: only when already aggressive, never because of goldFarm. */
	static final Set<String> PIGLINS = Set.of("minecraft:piglin", "minecraft:piglin_brute");
	/** Never attacked, whatever their state (iron/gold/villager farms). */
	static final Set<String> NEVER = Set.of("minecraft:iron_golem", "minecraft:snow_golem", "minecraft:copper_golem",
			"minecraft:villager", "minecraft:wandering_trader", "minecraft:player", "minecraft:armor_stand");
	/** Neutral until provoked (in addition to the flag computed from the entity's class). */
	static final Set<String> NEUTRAL = Set.of(ENDERMAN, ZOMBIFIED_PIGLIN, "minecraft:piglin", "minecraft:piglin_brute",
			"minecraft:spider", "minecraft:cave_spider");

	private MobFarmRules() {
	}

	/**
	 * What the bot knows about a mob.
	 *
	 * @param enemy      a hostile mob type ({@code Enemy})
	 * @param neutral    neutral until provoked (NeutralMob, piglins, spiders)
	 * @param aggressive attacking/targeting the bot now, or it hurt the bot
	 * @param owned      tamed / has an owner
	 */
	public record Candidate(String typeId, boolean alive, boolean enemy, boolean neutral, boolean aggressive, boolean player,
			boolean named, boolean owned, boolean leashed) {
	}

	/**
	 * Target eligibility. Never players, named, owned or leashed mobs, golems or villagers. Endermen only when
	 * aggressive or {@code attackEndermen}; zombified piglins only when aggressive or {@code goldFarm}; piglins
	 * (and brutes) only when aggressive; other neutral mobs only when aggressive; other hostile mobs always.
	 * Reach and line of sight are checked separately.
	 */
	public static boolean attackable(Candidate c, boolean attackEndermen, boolean goldFarm) {
		if (c == null || !c.alive() || c.player() || c.named() || c.owned() || c.leashed()) {
			return false;
		}
		String id = c.typeId() == null ? "" : c.typeId();
		if (NEVER.contains(id)) {
			return false;
		}
		if (id.equals(ENDERMAN)) {
			return c.aggressive() || attackEndermen;
		}
		if (id.equals(ZOMBIFIED_PIGLIN)) {
			return c.aggressive() || goldFarm;
		}
		if (PIGLINS.contains(id)) {
			return c.aggressive();
		}
		if (!c.enemy()) {
			return false;
		}
		if (c.neutral() || NEUTRAL.contains(id)) {
			return c.aggressive();
		}
		return true;
	}

	/** Why the run is over, or null to go on. {@code minutes} 0 = no time limit, {@code item} null = no item target. */
	public static String stopReason(long elapsedTicks, int minutes, String item, int target, int collectedOfItem) {
		if (item != null && target > 0 && collectedOfItem >= target) {
			return "collected " + collectedOfItem + " " + shortId(item) + " (target " + target + ")";
		}
		if (minutes > 0 && elapsedTicks >= minutes * 1200L) {
			return "time is up (" + minutes + " min)";
		}
		return null;
	}

	/**
	 * Deposit now? When there is something to deposit and at most {@code threshold} slots are free; after a
	 * deposit that could not free more than the threshold ({@code onlyWhenFull}), only once the inventory is full.
	 */
	public static boolean shouldDeposit(int freeSlots, int threshold, boolean hasDepositable, boolean onlyWhenFull) {
		if (!hasDepositable) {
			return false;
		}
		return onlyWhenFull ? freeSlots <= 0 : freeSlots <= threshold;
	}

	public enum AfterDeposit { CONTINUE, ONLY_WHEN_FULL, STOP }

	/** After a deposit: still full = stop; still at/below the threshold = deposit again only when full. */
	public static AfterDeposit afterDeposit(int freeSlotsAfter, int threshold) {
		if (freeSlotsAfter <= 0) {
			return AfterDeposit.STOP;
		}
		return freeSlotsAfter <= threshold ? AfterDeposit.ONLY_WHEN_FULL : AfterDeposit.CONTINUE;
	}

	/** Per-item increases from {@code before} to {@code now} (picked-up items; decreases are ignored). */
	public static Map<String, Integer> increases(Map<String, Integer> before, Map<String, Integer> now) {
		Map<String, Integer> out = new LinkedHashMap<>();
		for (Map.Entry<String, Integer> e : now.entrySet()) {
			int was = before.getOrDefault(e.getKey(), 0);
			if (e.getValue() > was) {
				out.put(e.getKey(), e.getValue() - was);
			}
		}
		return out;
	}

	/** "gunpowder 120, bone 80" - the {@code n} largest counts (ties: alphabetical), "" if none. */
	public static String top(Map<String, Integer> counts, int n) {
		return counts.entrySet().stream()
				.filter(e -> e.getValue() > 0)
				.sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
						.thenComparing(Map.Entry::getKey))
				.limit(n)
				.map(e -> shortId(e.getKey()) + " " + e.getValue())
				.collect(Collectors.joining(", "));
	}

	/** "12 min (108 left)" or "12 min" without a limit. */
	public static String minutesText(long elapsedTicks, int minutes) {
		long el = elapsedTicks / 1200L;
		if (minutes <= 0) {
			return el + " min";
		}
		long left = Math.max(0, (minutes * 1200L - elapsedTicks + 1199) / 1200L);
		return el + " min (" + left + " left)";
	}

	static String shortId(String id) {
		return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
	}
}
