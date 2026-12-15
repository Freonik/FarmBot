package dev.farmbot.raid;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.function.Consumer;

/** The "raid" object of config/farmbot.json. Invalid values keep their defaults (with a warning). */
public final class RaidConfig {
	/** A block position in a dimension (raid spot, raid chest). */
	public record Pos(int x, int y, int z, String dimension) {
		public String describe() {
			return x + " " + y + " " + z + " (" + dimension + ")";
		}
	}

	public Pos spot = null;
	public Pos chest = null;
	/** Ominous bottle level to prefer (1-5); 0 = always the lowest available. */
	public int preferredLevel = 0;
	public int triggerSeconds = 60;
	public boolean keepCrossbows = false;
	/** Deposit when this percentage of the 36 inventory slots is used. */
	public int depositAt = 80;
	public boolean equipTotem = true;
	public int cooldownSeconds = 5;
	public boolean resumeAfterDeath = false;
	/** Farm protection zone around the spot: horizontal / vertical radius. */
	public int protectRadius = 32;
	public int protectRadiusY = 16;
	/** Farm protection zone around the raid chest. */
	public int chestProtectRadius = 8;
	/** 0 = never leave the spot; else melee raiders standing within this many blocks of the spot (inside the zone). */
	public int chaseRadius = 0;
	/** Jump-and-fall critical hits (vanilla combat) when the attack is ready and the ceiling allows. */
	public boolean critHits = true;
	/** Where the raiders land (hopper/hole, set by setraidkill): aimed at while idle in a fight; null = last hit spot. */
	public Pos killCell = null;

	public static RaidConfig fromJson(JsonElement e, Consumer<String> warn) {
		RaidConfig c = new RaidConfig();
		if (e == null || e.isJsonNull()) {
			return c;
		}
		if (!e.isJsonObject()) {
			warn.accept("'raid' must be an object - using defaults");
			return c;
		}
		JsonObject o = e.getAsJsonObject();
		c.spot = pos(o, "spot", warn);
		c.chest = pos(o, "chest", warn);
		c.killCell = pos(o, "killCell", warn);
		c.preferredLevel = integer(o, "preferredLevel", c.preferredLevel, 0, 5, warn);
		c.triggerSeconds = integer(o, "triggerSeconds", c.triggerSeconds, 5, 600, warn);
		c.keepCrossbows = bool(o, "keepCrossbows", c.keepCrossbows, warn);
		c.depositAt = integer(o, "depositAt", c.depositAt, 10, 100, warn);
		c.equipTotem = bool(o, "equipTotem", c.equipTotem, warn);
		c.cooldownSeconds = integer(o, "cooldownSeconds", c.cooldownSeconds, 0, 3600, warn);
		c.resumeAfterDeath = bool(o, "resumeAfterDeath", c.resumeAfterDeath, warn);
		c.protectRadius = integer(o, "protectRadius", c.protectRadius, 8, 128, warn);
		c.protectRadiusY = integer(o, "protectRadiusY", c.protectRadiusY, 4, 64, warn);
		c.chestProtectRadius = integer(o, "chestProtectRadius", c.chestProtectRadius, 2, 64, warn);
		c.chaseRadius = integer(o, "chaseRadius", c.chaseRadius, 0, 32, warn);
		c.critHits = bool(o, "critHits", c.critHits, warn);
		return c;
	}

	public JsonObject toJson() {
		JsonObject o = new JsonObject();
		if (spot != null) {
			o.add("spot", posJson(spot));
		}
		if (chest != null) {
			o.add("chest", posJson(chest));
		}
		if (killCell != null) {
			o.add("killCell", posJson(killCell));
		}
		o.addProperty("preferredLevel", preferredLevel);
		o.addProperty("triggerSeconds", triggerSeconds);
		o.addProperty("keepCrossbows", keepCrossbows);
		o.addProperty("depositAt", depositAt);
		o.addProperty("equipTotem", equipTotem);
		o.addProperty("cooldownSeconds", cooldownSeconds);
		o.addProperty("resumeAfterDeath", resumeAfterDeath);
		o.addProperty("protectRadius", protectRadius);
		o.addProperty("protectRadiusY", protectRadiusY);
		o.addProperty("chestProtectRadius", chestProtectRadius);
		o.addProperty("chaseRadius", chaseRadius);
		o.addProperty("critHits", critHits);
		return o;
	}

	private static JsonObject posJson(Pos p) {
		JsonObject j = new JsonObject();
		j.addProperty("x", p.x());
		j.addProperty("y", p.y());
		j.addProperty("z", p.z());
		j.addProperty("dimension", p.dimension());
		return j;
	}

	private static Pos pos(JsonObject o, String key, Consumer<String> warn) {
		if (!o.has(key) || o.get(key).isJsonNull()) {
			return null;
		}
		try {
			JsonObject j = o.get(key).getAsJsonObject();
			int x = j.get("x").getAsInt();
			int y = j.get("y").getAsInt();
			int z = j.get("z").getAsInt();
			String dim = j.get("dimension").getAsString().trim();
			if (Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000 || Math.abs(y) > 4096 || dim.isEmpty()) {
				throw new IllegalArgumentException("out of range");
			}
			return new Pos(x, y, z, dim);
		} catch (RuntimeException ex) {
			warn.accept("'raid." + key + "' is invalid (" + ex.getMessage() + ") - cleared");
			return null;
		}
	}

	private static boolean bool(JsonObject o, String key, boolean def, Consumer<String> warn) {
		if (!o.has(key)) {
			return def;
		}
		JsonElement v = o.get(key);
		if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()) {
			return v.getAsBoolean();
		}
		warn.accept("'raid." + key + "' must be true/false - using default " + def);
		return def;
	}

	private static int integer(JsonObject o, String key, int def, int min, int max, Consumer<String> warn) {
		if (!o.has(key)) {
			return def;
		}
		JsonElement v = o.get(key);
		if (v.isJsonPrimitive() && ((JsonPrimitive) v).isNumber()) {
			double d = v.getAsDouble();
			if (d == Math.rint(d) && d >= min && d <= max) {
				return (int) d;
			}
		}
		warn.accept("'raid." + key + "' must be an integer in [" + min + ", " + max + "] - using default " + def);
		return def;
	}
}
