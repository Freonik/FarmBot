package dev.farmbot.mobfarm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.farmbot.config.Home;

import java.util.function.Consumer;

/**
 * The {@code mobfarm} object of config/farmbot.json (Minecraft-free, unit tested). Missing or invalid values
 * keep their defaults with a warning; never throws.
 */
public final class MobFarmConfig {
	public static final int DEFAULT_DEPOSIT_AT_FREE_SLOTS = 3;
	public static final int DEFAULT_PROTECT_RADIUS = 24;
	public static final int DEFAULT_PROTECT_HEIGHT = 16;

	/** Standing spot at the item mob farm (written by setmobspot), or null. */
	public Home spot = null;
	/** Chest/barrel for deposits (written by setmobchest), or null = home chests. */
	public Home chest = null;
	/** Deposit when this many or fewer inventory slots are free (0 = only when full). */
	public int depositAtFreeSlots = DEFAULT_DEPOSIT_AT_FREE_SLOTS;
	/** Enderman farm: endermen in reach are attacked even when they are not angry yet. */
	public boolean attackEndermen = false;
	/** Gold farm: zombified piglins in reach are attacked even when not angry (angers their whole group). */
	public boolean goldFarm = false;
	/** Restart the run after a death (the general resumeAfterDeath does not apply to mob farms). */
	public boolean resumeAfterDeath = false;
	/** Wear a carved pumpkin while endermen are near (Baritone's own rotations are not stare-filtered). */
	public boolean pumpkinHelmet = false;
	/** No block is broken or placed within this many blocks (horizontally) of the spot and the chest. */
	public int protectRadius = DEFAULT_PROTECT_RADIUS;
	/** ... and within this many blocks above/below them. */
	public int protectHeight = DEFAULT_PROTECT_HEIGHT;

	public static MobFarmConfig fromJson(JsonElement e, Consumer<String> warn) {
		MobFarmConfig c = new MobFarmConfig();
		if (e == null || e.isJsonNull()) {
			return c;
		}
		if (!e.isJsonObject()) {
			warn.accept("'mobfarm' must be an object - using defaults");
			return c;
		}
		JsonObject o = e.getAsJsonObject();
		c.spot = pos(o, "spot", warn);
		c.chest = pos(o, "chest", warn);
		c.depositAtFreeSlots = integer(o, "depositAtFreeSlots", c.depositAtFreeSlots, 0, 35, warn);
		c.attackEndermen = bool(o, "attackEndermen", c.attackEndermen, warn);
		c.goldFarm = bool(o, "goldFarm", c.goldFarm, warn);
		c.resumeAfterDeath = bool(o, "resumeAfterDeath", c.resumeAfterDeath, warn);
		c.pumpkinHelmet = bool(o, "pumpkinHelmet", c.pumpkinHelmet, warn);
		c.protectRadius = integer(o, "protectRadius", c.protectRadius, 4, 64, warn);
		c.protectHeight = integer(o, "protectHeight", c.protectHeight, 4, 64, warn);
		return c;
	}

	private static Home pos(JsonObject o, String key, Consumer<String> warn) {
		if (!o.has(key) || o.get(key).isJsonNull()) {
			return null;
		}
		try {
			JsonObject h = o.get(key).getAsJsonObject();
			double x = h.get("x").getAsDouble();
			double y = h.get("y").getAsDouble();
			double z = h.get("z").getAsDouble();
			String dim = h.get("dimension").getAsString().trim();
			if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || Math.abs(x) > 3.0e7 || Math.abs(z) > 3.0e7
					|| Math.abs(y) > 4096 || dim.isEmpty()) {
				throw new IllegalArgumentException("out of range");
			}
			return new Home((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), dim);
		} catch (RuntimeException ex) {
			warn.accept("'mobfarm." + key + "' is invalid (" + ex.getMessage() + ") - cleared");
			return null;
		}
	}

	private static JsonPrimitive prim(JsonObject o, String key, Consumer<String> warn) {
		if (!o.has(key) || o.get(key).isJsonNull()) {
			return null;
		}
		if (!o.get(key).isJsonPrimitive()) {
			warn.accept("'mobfarm." + key + "' has the wrong type - using default");
			return null;
		}
		return o.get(key).getAsJsonPrimitive();
	}

	private static boolean bool(JsonObject o, String key, boolean def, Consumer<String> warn) {
		JsonPrimitive p = prim(o, key, warn);
		if (p == null) {
			return def;
		}
		if (!p.isBoolean()) {
			warn.accept("'mobfarm." + key + "' must be true/false - using default " + def);
			return def;
		}
		return p.getAsBoolean();
	}

	private static int integer(JsonObject o, String key, int def, int min, int max, Consumer<String> warn) {
		JsonPrimitive p = prim(o, key, warn);
		if (p == null) {
			return def;
		}
		if (!p.isNumber()) {
			warn.accept("'mobfarm." + key + "' must be a number - using default " + def);
			return def;
		}
		double d = p.getAsDouble();
		if (Double.isNaN(d) || d != Math.rint(d) || d < min || d > max) {
			warn.accept("'mobfarm." + key + "' must be an integer in [" + min + ", " + max + "] - using default " + def);
			return def;
		}
		return (int) d;
	}

	private static JsonObject posJson(Home h) {
		JsonObject j = new JsonObject();
		j.addProperty("x", h.x());
		j.addProperty("y", h.y());
		j.addProperty("z", h.z());
		j.addProperty("dimension", h.dimension());
		return j;
	}

	public JsonObject toJson() {
		JsonObject o = new JsonObject();
		if (spot != null) {
			o.add("spot", posJson(spot));
		}
		if (chest != null) {
			o.add("chest", posJson(chest));
		}
		o.addProperty("depositAtFreeSlots", depositAtFreeSlots);
		o.addProperty("attackEndermen", attackEndermen);
		o.addProperty("goldFarm", goldFarm);
		o.addProperty("resumeAfterDeath", resumeAfterDeath);
		o.addProperty("pumpkinHelmet", pumpkinHelmet);
		o.addProperty("protectRadius", protectRadius);
		o.addProperty("protectHeight", protectHeight);
		return o;
	}
}
