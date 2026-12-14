package dev.farmbot.craft;

import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/** A recipe ingredient: one item id or a group (planks, stone, coal...). Pure logic. */
public record Ingredient(String key, Predicate<String> matcher) {
	public boolean matches(String itemId) {
		return itemId != null && matcher.test(itemId);
	}

	static String path(String id) {
		String s = id.toLowerCase(Locale.ROOT);
		return s.startsWith("minecraft:") ? s.substring(10) : s.indexOf(':') >= 0 ? "" : s;
	}

	public static Ingredient item(String id) {
		String full = id.startsWith("minecraft:") ? id : "minecraft:" + id;
		return new Ingredient(full, x -> x.equals(full));
	}

	/** Any planks (vanilla tag #planks: every "*_planks" item). */
	public static final Ingredient PLANKS = new Ingredient("#planks", x -> path(x).endsWith("_planks"));
	/** Stone tool / furnace material (#stone_tool_materials, #stone_crafting_materials). */
	public static final Ingredient STONE = new Ingredient("#stone",
			x -> Set.of("cobblestone", "cobbled_deepslate", "blackstone").contains(path(x)));
	public static final Ingredient COAL = new Ingredient("#coal", x -> Set.of("coal", "charcoal").contains(path(x)));
	public static final Ingredient STICK = item("stick");
	public static final Ingredient IRON = item("iron_ingot");
	public static final Ingredient DIAMOND = item("diamond");
	public static final Ingredient WHEAT = item("wheat");

	/** Logs/stems/wood (incl. stripped) and the planks they turn into, or null. */
	public static String planksFor(String logId) {
		String p = path(logId);
		if (p.isEmpty()) {
			return null;
		}
		if (p.equals("bamboo_block") || p.equals("stripped_bamboo_block")) {
			return "minecraft:bamboo_planks";
		}
		if (p.startsWith("stripped_")) {
			p = p.substring("stripped_".length());
		}
		for (String suffix : new String[] {"_log", "_wood", "_stem", "_hyphae"}) {
			if (p.endsWith(suffix)) {
				return "minecraft:" + p.substring(0, p.length() - suffix.length()) + "_planks";
			}
		}
		return null;
	}
}
