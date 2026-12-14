package dev.farmbot.breeze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.function.Consumer;

/**
 * The {@code breeze} object of config/farmbot.json. Loaded field by field like the main config: a
 * missing, malformed or out-of-range field keeps its default and produces a warning. Minecraft-free.
 */
public final class BreezeConfig {
	/** Trial chamber breeze spawner area, written by {@code setbreeze}; null = not set. */
	public Spot spot = null;
	/** Wait at the spot while every spawner is on cooldown (else: go home and finish). */
	public boolean waitForCooldown = false;
	/** Deposit at home (existing deposit) when the run ends. */
	public boolean depositAtEnd = true;
	/** Never start or continue a fight below this health. */
	public int minHealthToEngage = 14;
	/** Deaths tolerated in one run; 0 = stop (and report) after any death. */
	public int maxDeaths = 0;
	/** Time limit at the spot (from arrival) in minutes. */
	public int timeLimitMinutes = 30;
	/** Minimum total armor points (a chestplate is always required). */
	public int minArmor = 10;

	/** A saved position + dimension id like "minecraft:overworld". */
	public record Spot(int x, int y, int z, String dimension) {
		public String describe() {
			return x + " " + y + " " + z + " (" + dimension + ")";
		}
	}

	public static BreezeConfig fromJson(JsonElement e, Consumer<String> warn) {
		BreezeConfig c = new BreezeConfig();
		if (e == null || e.isJsonNull()) {
			return c;
		}
		if (!e.isJsonObject()) {
			warn.accept("'breeze' must be an object - using defaults");
			return c;
		}
		JsonObject o = e.getAsJsonObject();
		c.waitForCooldown = bool(o, "waitForCooldown", c.waitForCooldown, warn);
		c.depositAtEnd = bool(o, "depositAtEnd", c.depositAtEnd, warn);
		c.minHealthToEngage = integer(o, "minHealthToEngage", c.minHealthToEngage, 1, 20, warn);
		c.maxDeaths = integer(o, "maxDeaths", c.maxDeaths, 0, 10, warn);
		c.timeLimitMinutes = integer(o, "timeLimitMinutes", c.timeLimitMinutes, 1, 600, warn);
		c.minArmor = integer(o, "minArmor", c.minArmor, 0, 30, warn);
		c.spot = spot(o, warn);
		return c;
	}

	public JsonObject toJson() {
		JsonObject o = new JsonObject();
		o.addProperty("waitForCooldown", waitForCooldown);
		o.addProperty("depositAtEnd", depositAtEnd);
		o.addProperty("minHealthToEngage", minHealthToEngage);
		o.addProperty("maxDeaths", maxDeaths);
		o.addProperty("timeLimitMinutes", timeLimitMinutes);
		o.addProperty("minArmor", minArmor);
		if (spot != null) {
			JsonObject s = new JsonObject();
			s.addProperty("x", spot.x());
			s.addProperty("y", spot.y());
			s.addProperty("z", spot.z());
			s.addProperty("dimension", spot.dimension());
			o.add("spot", s);
		}
		return o;
	}

	/** True if the coordinates are inside the world limits FarmBot accepts. */
	public static boolean validCoords(long x, long y, long z) {
		return Math.abs(x) <= 30_000_000L && Math.abs(z) <= 30_000_000L && Math.abs(y) <= 4096;
	}

	private static JsonPrimitive prim(JsonObject o, String key, Consumer<String> warn) {
		if (!o.has(key) || o.get(key).isJsonNull()) {
			return null;
		}
		JsonElement e = o.get(key);
		if (!e.isJsonPrimitive()) {
			warn.accept("'breeze." + key + "' has the wrong type - using default");
			return null;
		}
		return e.getAsJsonPrimitive();
	}

	private static boolean bool(JsonObject o, String key, boolean def, Consumer<String> warn) {
		JsonPrimitive p = prim(o, key, warn);
		if (p == null) {
			return def;
		}
		if (!p.isBoolean()) {
			warn.accept("'breeze." + key + "' must be true/false - using default " + def);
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
			warn.accept("'breeze." + key + "' must be a number - using default " + def);
			return def;
		}
		double d = p.getAsDouble();
		if (Double.isNaN(d) || d != Math.rint(d) || d < min || d > max) {
			warn.accept("'breeze." + key + "' must be an integer in [" + min + ", " + max + "] - using default " + def);
			return def;
		}
		return (int) d;
	}

	private static Spot spot(JsonObject o, Consumer<String> warn) {
		if (!o.has("spot") || o.get("spot").isJsonNull()) {
			return null;
		}
		try {
			JsonObject s = o.get("spot").getAsJsonObject();
			double x = s.get("x").getAsDouble();
			double y = s.get("y").getAsDouble();
			double z = s.get("z").getAsDouble();
			String dim = s.get("dimension").getAsString().trim();
			if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || dim.isEmpty()
					|| !validCoords((long) x, (long) y, (long) z)) {
				throw new IllegalArgumentException("out of range");
			}
			return new Spot((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), dim);
		} catch (RuntimeException ex) {
			warn.accept("'breeze.spot' is invalid (" + ex.getMessage() + ") - cleared");
			return null;
		}
	}
}
