package dev.farmbot.xp;

import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.OreTable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure decision logic for XP farming (no Minecraft types, unit tested): mode selection, which XP ores to
 * mine for a dimension and pickaxe tier (and at which strip-mining Y), the Silk Touch rule and the
 * target-level check.
 *
 * <p>XP per ore block (vanilla 26.4 loot/experience values): coal 0-2, lapis 2-5, redstone 1-5,
 * diamond 3-7, emerald 3-7, nether quartz 2-5, nether gold 0-1. Breaking any of these ore blocks with a
 * pickaxe takes about the same time, so XP per mining time is ranked by the average XP per block. The
 * strip-mining Y is the ore layer (from {@link OreTable}) where the allowed ores together give the most
 * XP per mined layer, using the worldgen features listed in {@link OreTable}'s documentation.
 */
public final class XpPlanner {
	public static final String OVERWORLD = "minecraft:overworld";
	public static final String NETHER = "minecraft:the_nether";

	public enum Mode {
		ORES, MOBFARM, AUTO;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		/** "ores" / "mobfarm" / "auto" (case-insensitive), or null. */
		public static Mode parse(String s) {
			if (s == null) {
				return null;
			}
			return switch (s.toLowerCase(Locale.ROOT)) {
				case "ores", "ore", "mine" -> ORES;
				case "mobfarm", "mobs", "farm" -> MOBFARM;
				case "auto" -> AUTO;
				default -> null;
			};
		}
	}

	private XpPlanner() {
	}

	// ------------------------------------------------------------------ mode

	/**
	 * @param mode   ORES or MOBFARM when ok; null with {@code error} otherwise
	 * @param reason why this mode was chosen (for auto)
	 */
	public record Choice(Mode mode, String error, String reason) {
		public boolean ok() {
			return mode != null;
		}
	}

	/**
	 * auto = mobfarm if the xp spot is set and in the current dimension, else ores.
	 *
	 * @param spotDimension dimension of the saved xp spot, or null if none is set
	 */
	public static Choice chooseMode(Mode requested, String spotDimension, String currentDimension) {
		Mode r = requested == null ? Mode.AUTO : requested;
		boolean spotHere = spotDimension != null && spotDimension.equals(currentDimension);
		return switch (r) {
			case ORES -> new Choice(Mode.ORES, null, "requested");
			case MOBFARM -> {
				if (spotDimension == null) {
					yield new Choice(null, "No xp spot set: stand on the AFK spot of your mob farm and use setxpspot.", "");
				}
				if (!spotHere) {
					yield new Choice(null, "The xp spot is in " + spotDimension + " but I am in " + currentDimension + ".", "");
				}
				yield new Choice(Mode.MOBFARM, null, "requested");
			}
			case AUTO -> spotHere ? new Choice(Mode.MOBFARM, null, "xp spot set in this dimension")
					: new Choice(Mode.ORES, null, spotDimension == null ? "no xp spot set" : "xp spot is in " + spotDimension);
		};
	}

	// ------------------------------------------------------------------ target level

	/** True once the bot's experience level reached the target. */
	public static boolean reached(int level, int target) {
		return level >= target;
	}

	/** "level 12 (45%) of 30". */
	public static String levelText(int level, float progress, int target) {
		int pct = (int) Math.floor(Math.max(0f, Math.min(0.999f, Float.isFinite(progress) ? progress : 0f)) * 100f);
		return "level " + level + " (" + pct + "%) of " + target;
	}

	// ------------------------------------------------------------------ ores

	/** A worldgen ore feature: uniform or (plateau-less) trapezoid height distribution. */
	record Feature(boolean trapezoid, int minY, int maxY, double count, int size) {
		/** Expected ore blocks per chunk in layer {@code y} (count * size * height density). */
		double perLayer(int y) {
			if (y < minY || y > maxY) {
				return 0;
			}
			double density;
			if (trapezoid) {
				double half = (maxY - minY) / 2.0;
				double mid = (minY + maxY) / 2.0;
				density = half <= 0 ? 1.0 : Math.max(0, half - Math.abs(y - mid)) / (half * half);
			} else {
				density = 1.0 / (maxY - minY + 1);
			}
			return count * size * density;
		}
	}

	/**
	 * @param key          {@link OreTable} ore key
	 * @param blockIds     blocks to give to Baritone
	 * @param dropId       item the block drops (progress counting)
	 * @param minXp        XP per block, minimum
	 * @param maxXp        XP per block, maximum
	 * @param tier         required pickaxe tier ({@link ItemRanks})
	 * @param biomeLimited only generates in some biomes of the dimension (emerald): mined when found, never
	 *                     used to pick the strip-mining Y
	 */
	public record XpOre(String key, String dimension, List<String> blockIds, String dropId, int minXp, int maxXp, int tier,
			boolean biomeLimited, List<Feature> features) {
		public double avgXp() {
			return (minXp + maxXp) / 2.0;
		}

		/** Expected XP per chunk in layer y. */
		public double xpPerLayer(int y) {
			double blocks = 0;
			for (Feature f : features) {
				blocks += f.perLayer(y);
			}
			return blocks * avgXp();
		}
	}

	private static Feature uni(int min, int max, double count, int size) {
		return new Feature(false, min, max, count, size);
	}

	private static Feature trap(int min, int max, double count, int size) {
		return new Feature(true, min, max, count, size);
	}

	private static List<String> both(String ore) {
		return List.of("minecraft:" + ore, "minecraft:deepslate_" + ore);
	}

	/** Every XP ore; features copied from {@link OreTable}'s source-feature list (26.4 worldgen data). */
	public static final List<XpOre> ORES = List.of(
			new XpOre("coal", OVERWORLD, both("coal_ore"), "minecraft:coal", 0, 2, ItemRanks.TIER_WOOD, false,
					List.of(uni(136, 319, 30, 17), trap(0, 192, 20, 17))),
			new XpOre("lapis", OVERWORLD, both("lapis_ore"), "minecraft:lapis_lazuli", 2, 5, ItemRanks.TIER_STONE, false,
					List.of(trap(-32, 32, 2, 7), uni(-64, 64, 4, 7))),
			new XpOre("redstone", OVERWORLD, both("redstone_ore"), "minecraft:redstone", 1, 5, ItemRanks.TIER_IRON, false,
					List.of(uni(-64, 15, 4, 8), trap(-96, -32, 8, 8))),
			new XpOre("diamond", OVERWORLD, both("diamond_ore"), "minecraft:diamond", 3, 7, ItemRanks.TIER_IRON, false,
					List.of(trap(-144, 16, 7, 4), uni(-64, -4, 2, 8), trap(-144, 16, 0.111111, 12), trap(-144, 16, 4, 8))),
			new XpOre("emerald", OVERWORLD, both("emerald_ore"), "minecraft:emerald", 3, 7, ItemRanks.TIER_IRON, true,
					List.of(trap(-16, 480, 100, 3))),
			new XpOre("quartz", NETHER, List.of("minecraft:nether_quartz_ore"), "minecraft:quartz", 2, 5, ItemRanks.TIER_WOOD, false,
					List.of(uni(10, 117, 16, 14))),
			new XpOre("nether_gold", NETHER, List.of("minecraft:nether_gold_ore"), "minecraft:gold_nugget", 0, 1, ItemRanks.TIER_WOOD,
					false, List.of(uni(10, 117, 10, 10))));

	/** XP ores of the dimension that the pickaxe tier can harvest, best average XP first (ties: by key). */
	public static List<XpOre> allowed(String dimension, int pickTier) {
		List<XpOre> out = new ArrayList<>();
		for (XpOre o : ORES) {
			if (o.dimension().equals(dimension) && pickTier >= o.tier() && pickTier > 0) {
				out.add(o);
			}
		}
		out.sort(Comparator.comparingDouble(XpOre::avgXp).reversed().thenComparing(XpOre::key));
		return out;
	}

	/**
	 * What to mine. {@code blockIds} starts with the anchor ore's blocks (MineTask takes the strip-mining Y
	 * from its first block), then the other ores by average XP.
	 */
	public record OrePlan(List<XpOre> ores, XpOre anchor, int anchorY, List<String> blockIds, List<String> dropIds,
			int requiredTier) {
		public List<String> keys() {
			return ores.stream().map(XpOre::key).toList();
		}
	}

	/** Overworld cave-lava aquifers are below this Y (see {@link OreTable}). */
	public static final int OVERWORLD_LAVA_Y = -54;
	/** A layer below the lava level must give more than this factor of XP to be preferred. */
	public static final double DEEP_FACTOR = 1.15;

	/** Expected XP per chunk-layer at {@code y} of all allowed, not biome-limited ores. */
	static double layerXp(List<XpOre> ores, int y) {
		double xp = 0;
		for (XpOre o : ores) {
			if (!o.biomeLimited()) {
				xp += o.xpPerLayer(y);
			}
		}
		return xp;
	}

	/**
	 * Plans XP ore mining for the dimension and the best usable non-Silk-Touch pickaxe tier; null if no XP
	 * ore can be mined there with it (e.g. the End, or no pickaxe).
	 */
	public static OrePlan planOres(String dimension, int pickTier) {
		List<XpOre> ores = allowed(dimension, pickTier);
		// candidate Ys: the strip-mining layer of each allowed ore; best XP per layer wins, but (like OreTable)
		// a layer below the overworld cave-lava level only if it is more than 15 % better than the best one above
		XpOre safe = null;
		XpOre deep = null;
		double safeXp = -1;
		double deepXp = -1;
		for (XpOre o : ores) {
			OreTable.Layer layer = OreTable.layer(o.key());
			if (o.biomeLimited() || layer == null || layer.biomes() != null) {
				continue;
			}
			double xp = layerXp(ores, layer.bestY());
			boolean belowLava = OVERWORLD.equals(dimension) && layer.bestY() <= OVERWORLD_LAVA_Y;
			// ores are sorted by average XP: on a tie the richer ore stays the anchor
			if (belowLava && xp > deepXp + 1e-9) {
				deepXp = xp;
				deep = o;
			} else if (!belowLava && xp > safeXp + 1e-9) {
				safeXp = xp;
				safe = o;
			}
		}
		XpOre anchor = safe != null && (deep == null || deepXp <= safeXp * DEEP_FACTOR) ? safe : deep;
		if (anchor == null) {
			return null;
		}
		int anchorY = OreTable.layer(anchor.key()).bestY();
		List<XpOre> ordered = new ArrayList<>();
		ordered.add(anchor);
		for (XpOre o : ores) {
			if (o != anchor) {
				ordered.add(o);
			}
		}
		List<String> blocks = new ArrayList<>();
		List<String> drops = new ArrayList<>();
		int tier = 0;
		for (XpOre o : ordered) {
			blocks.addAll(o.blockIds());
			drops.add(o.dropId());
			tier = Math.max(tier, o.tier());
		}
		return new OrePlan(List.copyOf(ordered), anchor, anchorY, List.copyOf(blocks), List.copyOf(drops), tier);
	}

	// ------------------------------------------------------------------ silk touch

	/** A pickaxe in the inventory: harvest tier, Silk Touch, not retired by the durability rule. */
	public record Pick(int tier, boolean silkTouch, boolean usable) {
	}

	/**
	 * @param tier       best tier among usable pickaxes WITHOUT Silk Touch (0 = none)
	 * @param manualTool a usable Silk Touch pickaxe is in the inventory too: Baritone's own tool choice
	 *                   (fastest tool) could pick it, so FarmBot selects the pickaxe itself
	 * @param refusal    non-null: ore mining for XP is impossible (message for the owner)
	 * @param noTool     the refusal is "no usable pickaxe at all" (the bot then goes home and waits)
	 */
	public record PickCheck(int tier, boolean manualTool, String refusal, boolean noTool) {
		public boolean ok() {
			return refusal == null;
		}
	}

	public static final String SILK_REFUSAL = "my only usable pickaxe has Silk Touch - ores would drop as blocks and give no XP."
			+ " Give me a pickaxe without Silk Touch.";

	public static PickCheck checkPicks(List<Pick> picks) {
		int tier = 0;
		boolean silk = false;
		for (Pick p : picks) {
			if (p == null || !p.usable() || p.tier() <= 0) {
				continue;
			}
			if (p.silkTouch()) {
				silk = true;
			} else {
				tier = Math.max(tier, p.tier());
			}
		}
		if (tier == 0) {
			return silk ? new PickCheck(0, false, SILK_REFUSAL, false)
					: new PickCheck(0, false, "no usable pickaxe left (XP ores need one)", true);
		}
		return new PickCheck(tier, silk, null, false);
	}
}
