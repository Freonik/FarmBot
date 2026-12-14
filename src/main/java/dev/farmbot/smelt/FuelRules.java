package dev.farmbot.smelt;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Fuel choice and amounts. Pure logic, Minecraft-free.
 *
 * <p>26.4 burn times are data driven: an item's {@code cooking_fuel} component names a context int
 * provider {@code minecraft:cooking/time_*} whose JSON is {@code left / reduction_factor}, where the
 * factor is the larger "fast" one in blast furnaces and smokers. The {@code left} values below are taken
 * from the 26.4 data ({@code data/minecraft/context_int_provider/cooking/*.json}). A faster furnace burns
 * its fuel faster by the same factor as it cooks faster, so one fuel item always smelts
 * {@code burnTicks / 200} items, whatever the furnace kind (coal 8, planks/logs 1.5, stick 0.5).
 */
public final class FuelRules {
	/** Normal-furnace cooking time of one item (the vanilla recipes' cookingtime). */
	public static final int TICKS_PER_ITEM = 200;

	/** {@code minecraft:cooking/<key>} -> burn ticks in a normal furnace (26.4 data). */
	public static final Map<String, Integer> PROVIDER_TICKS = Map.ofEntries(
			Map.entry("time_bamboo", 50),
			Map.entry("time_blaze_rod", 2400),
			Map.entry("time_boats", 1200),
			Map.entry("time_coal", 1600),
			Map.entry("time_coal_block", 16000),
			Map.entry("time_dried_kelp_block", 4001),
			Map.entry("time_dry_plants", 100),
			Map.entry("time_hanging_signs", 800),
			Map.entry("time_lava_bucket", 20000),
			Map.entry("time_roots", 300),
			Map.entry("time_wood_blocks", 300),
			Map.entry("time_wood_items_extra_small", 100),
			Map.entry("time_wood_items_large", 200),
			Map.entry("time_wood_items_small", 300),
			Map.entry("time_wood_slabs", 150),
			Map.entry("time_wool", 100),
			Map.entry("time_wool_carpets", 67),
			Map.entry("time_wool_slabs", 50));

	/** Nether woods do not burn. */
	private static final List<String> NON_BURNING_WOOD = List.of("crimson", "warped");

	private static final Pattern VALID = Pattern.compile("(?:[a-z0-9_.-]+:)?(?:\\*[a-z0-9_./-]+|[a-z0-9_./-]+\\*?)");

	private FuelRules() {
	}

	/** Valid {@code smelt.fuel} entry: an item id, {@code *_suffix} or {@code prefix_*}. */
	public static boolean validPattern(String s) {
		return s != null && !s.equals("*") && VALID.matcher(s.trim().toLowerCase(Locale.ROOT)).matches();
	}

	/** True if the item id matches a {@code smelt.fuel} entry. */
	public static boolean matches(String pattern, String itemId) {
		if (pattern == null || itemId == null) {
			return false;
		}
		String pat = pattern.trim().toLowerCase(Locale.ROOT);
		String id = itemId.trim().toLowerCase(Locale.ROOT);
		if (!id.contains(":")) {
			id = "minecraft:" + id;
		}
		boolean wild = pat.contains("*");
		if (!wild) {
			return (pat.contains(":") ? pat : "minecraft:" + pat).equals(id);
		}
		if (!id.startsWith("minecraft:")) {
			return false; // patterns only match vanilla items
		}
		String path = id.substring("minecraft:".length());
		if (pat.contains(":") && !pat.startsWith("minecraft:")) {
			return false;
		}
		String p = pat.startsWith("minecraft:") ? pat.substring("minecraft:".length()) : pat;
		if (p.startsWith("*")) {
			return path.endsWith(p.substring(1));
		}
		return path.startsWith(p.substring(0, p.length() - 1));
	}

	/** Index of the first {@code smelt.fuel} entry matching the item (lower = preferred), -1 if none. */
	public static int preference(List<String> fuelList, String itemId) {
		if (fuelList == null) {
			return -1;
		}
		for (int i = 0; i < fuelList.size(); i++) {
			if (matches(fuelList.get(i), itemId)) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Items that are never burnt whatever the config says: tools/weapons/armor ({@code damageable}),
	 * chests, barrels, shulker boxes, crafting tables and buckets (lava buckets leave an empty bucket
	 * behind in the fuel slot).
	 */
	public static boolean forbidden(String itemId, boolean damageable) {
		if (damageable) {
			return true;
		}
		String p = SmeltRules.path(itemId);
		if (p.isEmpty()) {
			return false;
		}
		return p.contains("chest") || p.contains("barrel") || p.contains("shulker_box") || p.equals("crafting_table")
				|| p.endsWith("bucket") || p.contains("bookshelf") || p.endsWith("_sapling") || p.equals("mangrove_propagule");
	}

	/**
	 * Burn ticks (normal furnace) from the provider key path of the item's cooking_fuel component, e.g.
	 * "cooking/time_coal"; 0 if unknown.
	 */
	public static int ticksForProvider(String keyPath) {
		if (keyPath == null) {
			return 0;
		}
		String k = keyPath.trim().toLowerCase(Locale.ROOT);
		int colon = k.indexOf(':');
		if (colon >= 0) {
			k = k.substring(colon + 1);
		}
		if (k.startsWith("cooking/")) {
			k = k.substring("cooking/".length());
		}
		return PROVIDER_TICKS.getOrDefault(k, 0);
	}

	/**
	 * Standard burn ticks by item id (fallback when the component cannot be read, and for tests);
	 * 0 = not a known fuel.
	 */
	public static int standardTicks(String itemId) {
		String p = SmeltRules.path(itemId);
		if (p.isEmpty()) {
			return 0;
		}
		switch (p) {
			case "coal", "charcoal":
				return 1600;
			case "coal_block":
				return 16000;
			case "blaze_rod":
				return 2400;
			case "dried_kelp_block":
				return 4001;
			case "lava_bucket":
				return 20000;
			case "stick":
				return 100;
			case "bamboo":
				return 50;
			case "bamboo_planks", "bamboo_block", "stripped_bamboo_block", "bamboo_mosaic":
				return 300;
			default:
				break;
		}
		for (String nether : NON_BURNING_WOOD) {
			if (p.startsWith(nether + "_") || p.startsWith("stripped_" + nether + "_")) {
				return 0;
			}
		}
		if (p.endsWith("_planks") || p.endsWith("_log") || p.endsWith("_wood")) {
			return 300;
		}
		if (p.endsWith("_slab") && p.length() > 5 && isWoodType(p.substring(0, p.length() - 5))) {
			return 150;
		}
		return 0;
	}

	private static final List<String> WOOD_TYPES = List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
			"mangrove", "cherry", "pale_oak", "bamboo");

	private static boolean isWoodType(String s) {
		return WOOD_TYPES.contains(s);
	}

	/** Fuel items needed to smelt {@code items} items with a fuel of {@code burnTicks} (rounded up). */
	public static int fuelNeeded(int items, int burnTicks) {
		if (items <= 0) {
			return 0;
		}
		if (burnTicks <= 0) {
			return Integer.MAX_VALUE;
		}
		long ticks = (long) items * TICKS_PER_ITEM;
		return (int) Math.min(Integer.MAX_VALUE, (ticks + burnTicks - 1) / burnTicks);
	}

	/** Items that {@code fuelCount} fuel items of {@code burnTicks} smelt completely (rounded down). */
	public static int itemsSmelted(int fuelCount, int burnTicks) {
		if (fuelCount <= 0 || burnTicks <= 0) {
			return 0;
		}
		return (int) Math.min(Integer.MAX_VALUE, (long) fuelCount * burnTicks / TICKS_PER_ITEM);
	}

	/**
	 * How many of a fuel may be burnt: everything, except that the last (largest) stack of an item listed
	 * in keepItems stays.
	 */
	public static int usable(int total, int largestStack, boolean inKeepItems) {
		if (total <= 0) {
			return 0;
		}
		return inKeepItems ? Math.max(0, total - Math.max(0, largestStack)) : total;
	}
}
