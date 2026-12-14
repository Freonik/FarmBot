package dev.farmbot.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * FarmBot configuration (config/farmbot.json). Loading is field-by-field: a missing, malformed or
 * out-of-range field keeps its default and produces a warning; a broken file never throws.
 * Minecraft-free so it can be unit tested.
 */
public final class FarmBotConfig {
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	public List<String> owners = new ArrayList<>();
	public String commandPrefix = "!fb";
	public boolean allowConsole = false;
	public boolean trustUnsignedChat = false;
	public String whisperCommand = "msg";
	public int chatIntervalMs = 1500;
	public boolean autoRespawn = true;
	public boolean resumeAfterDeath = false;
	public int eatAtFood = 14;
	public float fleeHealth = 6.0f;
	public float resumeHealth = 14.0f;
	public double defendRadius = 5.0;
	public boolean fightBack = true;
	public boolean autoArmor = true;
	public boolean autoDeposit = true;
	public int depositRadius = 10;
	public int minToolDurability = 10;
	public boolean hudEnabled = true;
	public int hudX = 4;
	public int hudY = 4;
	public int taskStallSeconds = 600;
	public boolean baritoneTweaks = true;
	public List<String> keepItems = new ArrayList<>();
	public Home home = null;

	public static final int MIN_CHAT_INTERVAL_MS = 1500;

	public boolean isOwner(String name) {
		if (name == null) {
			return false;
		}
		for (String o : owners) {
			if (o.equalsIgnoreCase(name)) {
				return true;
			}
		}
		return false;
	}

	// ---------------------------------------------------------------- load / save

	/** Loads the file; returns defaults if missing or unreadable. Warnings go to {@code warn}. */
	public static FarmBotConfig load(Path file, Consumer<String> warn) {
		FarmBotConfig c = new FarmBotConfig();
		if (file == null || !Files.isRegularFile(file)) {
			return c;
		}
		String text;
		try {
			text = Files.readString(file, StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			warn.accept("cannot read " + file + ": " + e + " - using defaults");
			return c;
		}
		return fromJson(text, warn);
	}

	public static FarmBotConfig fromJson(String text, Consumer<String> warn) {
		FarmBotConfig c = new FarmBotConfig();
		JsonObject o;
		try {
			JsonElement root = JsonParser.parseString(text == null ? "" : text);
			if (!root.isJsonObject()) {
				warn.accept("config root is not a JSON object - using defaults");
				return c;
			}
			o = root.getAsJsonObject();
		} catch (RuntimeException e) {
			warn.accept("config is not valid JSON (" + e.getMessage() + ") - using defaults");
			return c;
		}
		Reader r = new Reader(o, warn);
		c.owners = r.names("owners", c.owners);
		c.commandPrefix = r.string("commandPrefix", c.commandPrefix, s -> !s.isBlank() && s.length() <= 16 && !s.contains(" "));
		c.allowConsole = r.bool("allowConsole", c.allowConsole);
		c.trustUnsignedChat = r.bool("trustUnsignedChat", c.trustUnsignedChat);
		c.whisperCommand = r.string("whisperCommand", c.whisperCommand, s -> s.matches("[A-Za-z0-9_:.-]{1,32}"));
		c.chatIntervalMs = r.integer("chatIntervalMs", c.chatIntervalMs, MIN_CHAT_INTERVAL_MS, 60_000);
		c.autoRespawn = r.bool("autoRespawn", c.autoRespawn);
		c.resumeAfterDeath = r.bool("resumeAfterDeath", c.resumeAfterDeath);
		c.eatAtFood = r.integer("eatAtFood", c.eatAtFood, 1, 19);
		c.fleeHealth = (float) r.number("fleeHealth", c.fleeHealth, 0, 19);
		c.resumeHealth = (float) r.number("resumeHealth", c.resumeHealth, 1, 20);
		c.defendRadius = r.number("defendRadius", c.defendRadius, 2, 8);
		c.fightBack = r.bool("fightBack", c.fightBack);
		c.autoArmor = r.bool("autoArmor", c.autoArmor);
		c.autoDeposit = r.bool("autoDeposit", c.autoDeposit);
		c.depositRadius = r.integer("depositRadius", c.depositRadius, 2, 32);
		c.minToolDurability = r.integer("minToolDurability", c.minToolDurability, 1, 200);
		c.hudEnabled = r.bool("hudEnabled", c.hudEnabled);
		c.hudX = r.integer("hudX", c.hudX, 0, 10_000);
		c.hudY = r.integer("hudY", c.hudY, 0, 10_000);
		c.taskStallSeconds = r.integer("taskStallSeconds", c.taskStallSeconds, 30, 86_400);
		c.baritoneTweaks = r.bool("baritoneTweaks", c.baritoneTweaks);
		c.keepItems = r.strings("keepItems", c.keepItems);
		c.home = r.home("home");
		if (c.resumeHealth <= c.fleeHealth) {
			warn.accept("resumeHealth must be greater than fleeHealth - using fleeHealth + 4");
			c.resumeHealth = Math.min(20f, c.fleeHealth + 4f);
		}
		return c;
	}

	public String toJson() {
		JsonObject o = new JsonObject();
		JsonArray ow = new JsonArray();
		owners.forEach(ow::add);
		o.add("owners", ow);
		o.addProperty("commandPrefix", commandPrefix);
		o.addProperty("allowConsole", allowConsole);
		o.addProperty("trustUnsignedChat", trustUnsignedChat);
		o.addProperty("whisperCommand", whisperCommand);
		o.addProperty("chatIntervalMs", chatIntervalMs);
		o.addProperty("autoRespawn", autoRespawn);
		o.addProperty("resumeAfterDeath", resumeAfterDeath);
		o.addProperty("eatAtFood", eatAtFood);
		o.addProperty("fleeHealth", fleeHealth);
		o.addProperty("resumeHealth", resumeHealth);
		o.addProperty("defendRadius", defendRadius);
		o.addProperty("fightBack", fightBack);
		o.addProperty("autoArmor", autoArmor);
		o.addProperty("autoDeposit", autoDeposit);
		o.addProperty("depositRadius", depositRadius);
		o.addProperty("minToolDurability", minToolDurability);
		o.addProperty("hudEnabled", hudEnabled);
		o.addProperty("hudX", hudX);
		o.addProperty("hudY", hudY);
		o.addProperty("taskStallSeconds", taskStallSeconds);
		o.addProperty("baritoneTweaks", baritoneTweaks);
		JsonArray keep = new JsonArray();
		keepItems.forEach(keep::add);
		o.add("keepItems", keep);
		if (home != null) {
			JsonObject h = new JsonObject();
			h.addProperty("x", home.x());
			h.addProperty("y", home.y());
			h.addProperty("z", home.z());
			h.addProperty("dimension", home.dimension());
			o.add("home", h);
		}
		return GSON.toJson(o);
	}

	/** Writes atomically (temp file + move). Returns false (never throws) on failure. */
	public boolean save(Path file, Consumer<String> warn) {
		try {
			Path dir = file.toAbsolutePath().getParent();
			if (dir != null) {
				Files.createDirectories(dir);
			}
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, toJson(), StandardCharsets.UTF_8);
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
			return true;
		} catch (IOException | RuntimeException e) {
			warn.accept("cannot save " + file + ": " + e);
			return false;
		}
	}

	// ---------------------------------------------------------------- field reader

	private record Reader(JsonObject o, Consumer<String> warn) {
		private JsonPrimitive prim(String key) {
			if (!o.has(key) || o.get(key).isJsonNull()) {
				return null;
			}
			JsonElement e = o.get(key);
			if (!e.isJsonPrimitive()) {
				warn.accept("'" + key + "' has the wrong type - using default");
				return null;
			}
			return e.getAsJsonPrimitive();
		}

		boolean bool(String key, boolean def) {
			JsonPrimitive p = prim(key);
			if (p == null) {
				return def;
			}
			if (!p.isBoolean()) {
				warn.accept("'" + key + "' must be true/false - using default " + def);
				return def;
			}
			return p.getAsBoolean();
		}

		double number(String key, double def, double min, double max) {
			JsonPrimitive p = prim(key);
			if (p == null) {
				return def;
			}
			if (!p.isNumber()) {
				warn.accept("'" + key + "' must be a number - using default " + def);
				return def;
			}
			double v = p.getAsDouble();
			if (Double.isNaN(v) || v < min || v > max) {
				warn.accept("'" + key + "' out of range [" + min + ", " + max + "] - using default " + def);
				return def;
			}
			return v;
		}

		int integer(String key, int def, int min, int max) {
			JsonPrimitive p = prim(key);
			if (p == null) {
				return def;
			}
			if (!p.isNumber()) {
				warn.accept("'" + key + "' must be a number - using default " + def);
				return def;
			}
			double d = p.getAsDouble();
			if (Double.isNaN(d) || d != Math.rint(d) || d < min || d > max) {
				warn.accept("'" + key + "' must be an integer in [" + min + ", " + max + "] - using default " + def);
				return def;
			}
			return (int) d;
		}

		String string(String key, String def, java.util.function.Predicate<String> valid) {
			JsonPrimitive p = prim(key);
			if (p == null) {
				return def;
			}
			if (!p.isString() || !valid.test(p.getAsString())) {
				warn.accept("'" + key + "' is invalid - using default '" + def + "'");
				return def;
			}
			return p.getAsString();
		}

		List<String> strings(String key, List<String> def) {
			if (!o.has(key) || o.get(key).isJsonNull()) {
				return def;
			}
			JsonElement e = o.get(key);
			if (!e.isJsonArray()) {
				warn.accept("'" + key + "' must be a list - using default");
				return def;
			}
			List<String> out = new ArrayList<>();
			for (JsonElement x : e.getAsJsonArray()) {
				if (x.isJsonPrimitive() && x.getAsJsonPrimitive().isString() && !x.getAsString().isBlank()) {
					out.add(x.getAsString().trim().toLowerCase(Locale.ROOT));
				} else {
					warn.accept("ignoring invalid entry in '" + key + "': " + x);
				}
			}
			return out;
		}

		List<String> names(String key, List<String> def) {
			List<String> raw = new ArrayList<>();
			if (!o.has(key) || o.get(key).isJsonNull()) {
				return def;
			}
			JsonElement e = o.get(key);
			if (!e.isJsonArray()) {
				warn.accept("'" + key + "' must be a list of player names - using default");
				return def;
			}
			for (JsonElement x : e.getAsJsonArray()) {
				if (x.isJsonPrimitive() && x.getAsJsonPrimitive().isString() && NAME.matcher(x.getAsString().trim()).matches()) {
					String n = x.getAsString().trim();
					if (raw.stream().noneMatch(n::equalsIgnoreCase)) {
						raw.add(n);
					}
				} else {
					warn.accept("ignoring invalid player name in '" + key + "': " + x);
				}
			}
			return raw;
		}

		Home home(String key) {
			if (!o.has(key) || o.get(key).isJsonNull()) {
				return null;
			}
			JsonElement e = o.get(key);
			try {
				JsonObject h = e.getAsJsonObject();
				double x = h.get("x").getAsDouble();
				double y = h.get("y").getAsDouble();
				double z = h.get("z").getAsDouble();
				String dim = h.has("dimension") ? h.get("dimension").getAsString() : "minecraft:overworld";
				if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
						|| Math.abs(x) > 3.0e7 || Math.abs(z) > 3.0e7 || Math.abs(y) > 4096 || dim.isBlank()) {
					throw new IllegalArgumentException("out of range");
				}
				return new Home((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), dim.trim());
			} catch (RuntimeException ex) {
				warn.accept("'" + key + "' is invalid (" + ex.getMessage() + ") - home cleared");
				return null;
			}
		}
	}
}
