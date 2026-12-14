package dev.farmbot.craft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.function.Consumer;

/**
 * The "craft" object in config/farmbot.json. Invalid values keep their default and produce a warning.
 *
 * <ul>
 * <li>{@code autoReplace} (true): when a task stops because its last usable pickaxe (or, for cobwebs,
 * shears/sword) is retired, craft a replacement from the inventory / home chests and continue.</li>
 * <li>{@code maxTier} ("iron"): best tool tier auto-replace (and "craft pickaxe") may make; "diamond"
 * allows spending diamonds.</li>
 * </ul>
 */
public final class CraftConfig {
	public boolean autoReplace = true;
	public String maxTier = "iron";

	/** Max tier as an index into {@link Recipes#TIERS}. */
	public int maxTierIndex() {
		int i = CraftCommand.tierIndex(maxTier);
		return i < 0 ? 2 : i;
	}

	public static CraftConfig fromJson(JsonElement e, Consumer<String> warn) {
		CraftConfig c = new CraftConfig();
		if (e == null || e.isJsonNull()) {
			return c;
		}
		if (!e.isJsonObject()) {
			warn.accept("'craft' must be an object - using defaults");
			return c;
		}
		JsonObject o = e.getAsJsonObject();
		if (o.has("autoReplace")) {
			JsonElement v = o.get("autoReplace");
			if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()) {
				c.autoReplace = v.getAsBoolean();
			} else {
				warn.accept("'craft.autoReplace' must be true/false - using default " + c.autoReplace);
			}
		}
		if (o.has("maxTier")) {
			JsonElement v = o.get("maxTier");
			if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() && CraftCommand.tierIndex(v.getAsString()) >= 0) {
				c.maxTier = Recipes.TIERS.get(CraftCommand.tierIndex(v.getAsString()));
			} else {
				warn.accept("'craft.maxTier' must be one of " + Recipes.TIERS + " - using default '" + c.maxTier + "'");
			}
		}
		return c;
	}

	public JsonObject toJson() {
		JsonObject o = new JsonObject();
		o.addProperty("autoReplace", autoReplace);
		o.addProperty("maxTier", maxTier);
		return o;
	}
}
