package dev.farmbot.logic;

import java.util.Locale;

/**
 * Id-based rankings for tools, weapons and armor. Deliberately id-based (vanilla item paths) so it is
 * deterministic, testable and independent of data-component internals. Unknown items rank 0.
 */
public final class ItemRanks {
	public static final int TIER_NONE = 0;
	public static final int TIER_WOOD = 1;
	public static final int TIER_STONE = 2;
	public static final int TIER_IRON = 3;
	public static final int TIER_DIAMOND = 4;

	public enum ArmorSlot { HEAD, CHEST, LEGS, FEET }

	private ItemRanks() {
	}

	static String path(String id) {
		if (id == null) {
			return "";
		}
		String s = id.toLowerCase(Locale.ROOT);
		if (s.startsWith("minecraft:")) {
			s = s.substring("minecraft:".length());
		} else if (s.indexOf(':') >= 0) {
			return "";
		}
		return s;
	}

	/** Harvest tier of a pickaxe (0 if not a pickaxe). Netherite mines like diamond. */
	public static int pickaxeTier(String id) {
		return switch (path(id)) {
			case "wooden_pickaxe", "golden_pickaxe" -> TIER_WOOD;
			case "stone_pickaxe", "copper_pickaxe" -> TIER_STONE;
			case "iron_pickaxe" -> TIER_IRON;
			case "diamond_pickaxe", "netherite_pickaxe" -> TIER_DIAMOND;
			default -> TIER_NONE;
		};
	}

	/** Tools Baritone's ToolSet may pick for breaking blocks (affected by its itemSaver threshold). */
	public static boolean isBreakingTool(String id) {
		String p = path(id);
		return p.endsWith("_pickaxe") || p.endsWith("_axe") || p.endsWith("_shovel") || p.endsWith("_hoe")
				|| p.endsWith("_sword") || p.equals("shears");
	}

	public static boolean isPickaxe(String id) {
		return pickaxeTier(id) > 0;
	}

	public static boolean isSword(String id) {
		return path(id).endsWith("_sword");
	}

	public static boolean isAxe(String id) {
		String p = path(id);
		return p.endsWith("_axe") && !p.endsWith("_pickaxe");
	}

	/**
	 * Approximate damage-per-second x10 when attacks respect the cooldown. Swords beat axes of the
	 * same material; 0 = not a weapon.
	 */
	public static int weaponScore(String id) {
		return switch (path(id)) {
			case "netherite_sword" -> 128;
			case "diamond_sword" -> 112;
			case "iron_sword" -> 96;
			case "stone_sword", "copper_sword" -> 80;
			case "wooden_sword", "golden_sword" -> 64;
			case "netherite_axe" -> 100;
			case "diamond_axe" -> 90;
			case "iron_axe" -> 81;
			case "stone_axe", "copper_axe" -> 72;
			case "golden_axe" -> 70;
			case "wooden_axe" -> 56;
			default -> 0;
		};
	}

	/** Weapon good enough to melee a creeper before it explodes (stone sword or better). */
	public static boolean isGoodWeapon(String id) {
		return weaponScore(id) >= 80;
	}

	public static ArmorSlot armorSlot(String id) {
		String p = path(id);
		if (p.endsWith("_helmet")) {
			return ArmorSlot.HEAD;
		}
		if (p.endsWith("_chestplate")) {
			return ArmorSlot.CHEST;
		}
		if (p.endsWith("_leggings")) {
			return ArmorSlot.LEGS;
		}
		if (p.endsWith("_boots")) {
			return ArmorSlot.FEET;
		}
		return null;
	}

	/** Armor material rank (higher = better), 0 if not wearable armor. */
	public static int armorScore(String id) {
		String p = path(id);
		if (armorSlot(p) == null) {
			return 0;
		}
		if (p.equals("turtle_helmet")) {
			return 40;
		}
		String material = p.substring(0, p.lastIndexOf('_'));
		return switch (material) {
			case "leather" -> 10;
			case "golden" -> 20;
			case "copper" -> 25;
			case "chainmail" -> 30;
			case "iron" -> 40;
			case "diamond" -> 50;
			case "netherite" -> 60;
			default -> 0;
		};
	}
}
