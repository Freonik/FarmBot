package dev.farmbot.xp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.farmbot.config.Home;

import java.util.function.Consumer;

/**
 * The {@code xp} object of config/farmbot.json (Minecraft-free, unit tested):
 * {@code "xp": {"spot": {"x": 10, "y": 64, "z": -3, "dimension": "minecraft:overworld"}}}.
 * Missing or invalid values keep their defaults with a warning; never throws.
 */
public final class XpConfig {
	/** Standing spot at the owner's mob farm (written by setxpspot), or null. */
	public Home spot = null;

	public static XpConfig fromJson(JsonElement e, Consumer<String> warn) {
		XpConfig c = new XpConfig();
		if (e == null || e.isJsonNull()) {
			return c;
		}
		if (!e.isJsonObject()) {
			warn.accept("'xp' must be an object - using defaults");
			return c;
		}
		JsonObject o = e.getAsJsonObject();
		if (o.has("spot") && !o.get("spot").isJsonNull()) {
			c.spot = spot(o.get("spot"), warn);
		}
		return c;
	}

	private static Home spot(JsonElement e, Consumer<String> warn) {
		try {
			JsonObject h = e.getAsJsonObject();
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
			warn.accept("'xp.spot' is invalid (" + ex.getMessage() + ") - cleared");
			return null;
		}
	}

	public JsonObject toJson() {
		JsonObject o = new JsonObject();
		if (spot != null) {
			JsonObject h = new JsonObject();
			h.addProperty("x", spot.x());
			h.addProperty("y", spot.y());
			h.addProperty("z", spot.z());
			h.addProperty("dimension", spot.dimension());
			o.add("spot", h);
		}
		return o;
	}
}
