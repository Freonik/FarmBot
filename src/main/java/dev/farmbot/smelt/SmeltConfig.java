package dev.farmbot.smelt;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The {@code smelt} object of config/farmbot.json. Minecraft-free; invalid fields keep their defaults
 * and produce a warning (same rules as the rest of the config).
 */
public final class SmeltConfig {
	public static final int MAX_FURNACES = 16;

	/** After the {@code deposit} command: smelt the default items if a furnace is near home. */
	public boolean autoAfterDeposit = true;
	/** Place a furnace from the inventory next to the home chests when none exists. */
	public boolean placeFurnace = false;
	/** Fuel preference, best first: item ids or {@code *_suffix} / {@code prefix_*} patterns. */
	public List<String> fuel = new ArrayList<>(defaultFuel());
	/** Inputs smelted by "smelt", "smelt all" and the deposit hook. */
	public List<String> items = new ArrayList<>(SmeltRules.defaultItems());
	/** At most this many furnaces are loaded at the same time. */
	public int maxFurnaces = 8;

	public static List<String> defaultFuel() {
		// coal and charcoal only: stored wood is never burnt unless the owner adds e.g. "*_planks" / "*_log"
		return List.of("minecraft:coal", "minecraft:charcoal");
	}

	public static SmeltConfig fromJson(JsonElement e, Consumer<String> warn) {
		SmeltConfig c = new SmeltConfig();
		if (e == null || e.isJsonNull()) {
			return c;
		}
		if (!e.isJsonObject()) {
			warn.accept("'smelt' must be an object - using defaults");
			return c;
		}
		JsonObject o = e.getAsJsonObject();
		c.autoAfterDeposit = bool(o, "autoAfterDeposit", c.autoAfterDeposit, warn);
		c.placeFurnace = bool(o, "placeFurnace", c.placeFurnace, warn);
		c.fuel = strings(o, "fuel", c.fuel, warn, false);
		c.items = strings(o, "items", c.items, warn, true);
		if (o.has("maxFurnaces") && !o.get("maxFurnaces").isJsonNull()) {
			JsonElement m = o.get("maxFurnaces");
			double d = m.isJsonPrimitive() && m.getAsJsonPrimitive().isNumber() ? m.getAsDouble() : Double.NaN;
			if (Double.isNaN(d) || d != Math.rint(d) || d < 1 || d > MAX_FURNACES) {
				warn.accept("'smelt.maxFurnaces' must be an integer in [1, " + MAX_FURNACES + "] - using default " + c.maxFurnaces);
			} else {
				c.maxFurnaces = (int) d;
			}
		}
		return c;
	}

	private static boolean bool(JsonObject o, String key, boolean def, Consumer<String> warn) {
		if (!o.has(key) || o.get(key).isJsonNull()) {
			return def;
		}
		JsonElement e = o.get(key);
		if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) {
			warn.accept("'smelt." + key + "' must be true/false - using default " + def);
			return def;
		}
		return e.getAsBoolean();
	}

	private static List<String> strings(JsonObject o, String key, List<String> def, Consumer<String> warn, boolean smeltables) {
		if (!o.has(key) || o.get(key).isJsonNull()) {
			return def;
		}
		JsonElement e = o.get(key);
		if (!e.isJsonArray()) {
			warn.accept("'smelt." + key + "' must be a list - using default");
			return def;
		}
		List<String> out = new ArrayList<>();
		for (JsonElement x : e.getAsJsonArray()) {
			String s = x.isJsonPrimitive() && x.getAsJsonPrimitive().isString() ? x.getAsString().trim().toLowerCase(Locale.ROOT) : "";
			boolean ok = !s.isEmpty() && (smeltables ? SmeltRules.isSmeltable(s) : FuelRules.validPattern(s));
			if (ok) {
				out.add(s);
			} else {
				warn.accept("ignoring invalid entry in 'smelt." + key + "': " + x
						+ (smeltables ? " (not a known smeltable item)" : ""));
			}
		}
		return out;
	}

	public JsonObject toJson() {
		JsonObject o = new JsonObject();
		o.addProperty("autoAfterDeposit", autoAfterDeposit);
		o.addProperty("placeFurnace", placeFurnace);
		JsonArray f = new JsonArray();
		fuel.forEach(s -> f.add(new JsonPrimitive(s)));
		o.add("fuel", f);
		JsonArray i = new JsonArray();
		items.forEach(s -> i.add(new JsonPrimitive(s)));
		o.add("items", i);
		o.addProperty("maxFurnaces", maxFurnaces);
		return o;
	}
}
