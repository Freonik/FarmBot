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

	/** Can only narrow the compiled-in owner (see {@link dev.farmbot.logic.OwnerPolicy}). */
	public List<String> owners = new ArrayList<>(List.of(dev.farmbot.logic.OwnerPolicy.OWNER));
	public String commandPrefix = "!fb";
	public boolean allowConsole = false;
	public boolean trustUnsignedChat = false;
	public int chatIntervalMs = 1500;
	public boolean autoRespawn = true;
	public boolean resumeAfterDeath = false;
	public int eatAtFood = 14;
	public float fleeHealth = 6.0f;
	public float resumeHealth = 14.0f;
	public double defendRadius = 5.0;
	public boolean fightBack = true;
	public boolean autoArmor = true;
	/** Keep a totem of undying in the offhand (see TotemKeeper). */
	public boolean autoTotem = true;
	/** Block shulker bullets with an offhand shield (see ShieldGuard). */
	public boolean autoShield = true;
	/** While mining: throw out netherrack, cobblestone, dirt, ... (keeps one stack for Baritone to build with). */
	public boolean dropJunk = true;
	/** While mining: put loot into an empty/partial shulker box from the inventory when it gets full, and take a pickaxe or food back out of one. */
	public boolean useShulkers = true;
	/** World seed for seed-based features (endcities); kept only in this local config. */
	public String worldSeed = "";
	/** End Cities already looted or found empty (start chunk "x,z"); elytra skips them. */
	public List<String> endCitiesVisited = new ArrayList<>();
	/** What the bot /msg's the owner: all (replies + notices), replies (only answers to commands), off (nothing). */
	public String ownerMessages = "all";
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
	public boolean acceptTpaFromOwner = true;
	public boolean acceptTradeFromOwner = true;
	public boolean namedAccept = true;
	public int keepAnimals = 4;
	public int webExploreSeconds = 300;
	public String mineMode = "auto";
	public int caveSearchRadius = 96;
	public int caveExploreSeconds = 600;
	public int minToolDurabilityPercent = 5;
	public int minEnchantedToolDurability = 30;
	public dev.farmbot.logic.Box field = null;
	public dev.farmbot.logic.Box pen = null;
	public dev.farmbot.craft.CraftConfig craft = new dev.farmbot.craft.CraftConfig();
	public dev.farmbot.smelt.SmeltConfig smelt = new dev.farmbot.smelt.SmeltConfig();
	public dev.farmbot.xp.XpConfig xp = new dev.farmbot.xp.XpConfig();
	public dev.farmbot.breeze.BreezeConfig breeze = new dev.farmbot.breeze.BreezeConfig();
	public dev.farmbot.raid.RaidConfig raid = new dev.farmbot.raid.RaidConfig();
	public dev.farmbot.mobfarm.MobFarmConfig mobfarm = new dev.farmbot.mobfarm.MobFarmConfig();

	public static final int MIN_CHAT_INTERVAL_MS = 1500;

	/** True only for the compiled-in owner, and only if the config did not remove it. */
	public boolean isOwner(String name) {
		return dev.farmbot.logic.OwnerPolicy.isOwner(name, owners);
	}

	public dev.farmbot.logic.ToolPolicy.Limits toolLimits() {
		return new dev.farmbot.logic.ToolPolicy.Limits(minToolDurability, minToolDurabilityPercent, minEnchantedToolDurability);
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
		if (o.has("whisperCommand")) {
			warn.accept("'whisperCommand' is no longer configurable: replies always use /msg " + dev.farmbot.logic.OwnerPolicy.OWNER);
		}
		c.chatIntervalMs = r.integer("chatIntervalMs", c.chatIntervalMs, MIN_CHAT_INTERVAL_MS, 60_000);
		c.autoRespawn = r.bool("autoRespawn", c.autoRespawn);
		c.resumeAfterDeath = r.bool("resumeAfterDeath", c.resumeAfterDeath);
		c.eatAtFood = r.integer("eatAtFood", c.eatAtFood, 1, 19);
		c.fleeHealth = (float) r.number("fleeHealth", c.fleeHealth, 0, 19);
		c.resumeHealth = (float) r.number("resumeHealth", c.resumeHealth, 1, 20);
		c.defendRadius = r.number("defendRadius", c.defendRadius, 2, 8);
		c.fightBack = r.bool("fightBack", c.fightBack);
		c.autoArmor = r.bool("autoArmor", c.autoArmor);
		c.autoTotem = r.bool("autoTotem", c.autoTotem);
		c.autoShield = r.bool("autoShield", c.autoShield);
		c.dropJunk = r.bool("dropJunk", c.dropJunk);
		c.useShulkers = r.bool("useShulkers", c.useShulkers);
		c.ownerMessages = r.string("ownerMessages", c.ownerMessages, m -> m.equals("all") || m.equals("replies") || m.equals("off"));
		c.endCitiesVisited = r.strings("endCitiesVisited", c.endCitiesVisited);
		c.worldSeed = r.string("worldSeed", c.worldSeed, m -> m.isEmpty() || m.matches("-?\\d{1,19}"));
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
		c.acceptTpaFromOwner = r.bool("acceptTpaFromOwner", c.acceptTpaFromOwner);
		c.acceptTradeFromOwner = r.bool("acceptTradeFromOwner", c.acceptTradeFromOwner);
		c.namedAccept = r.bool("namedAccept", c.namedAccept);
		c.keepAnimals = r.integer("keepAnimals", c.keepAnimals, 2, 64);
		c.webExploreSeconds = r.integer("webExploreSeconds", c.webExploreSeconds, 0, 3600);
		c.mineMode = r.string("mineMode", c.mineMode, m -> dev.farmbot.logic.CommandParser.MINE_MODES.contains(m));
		c.caveSearchRadius = r.integer("caveSearchRadius", c.caveSearchRadius, 16, 160);
		c.caveExploreSeconds = r.integer("caveExploreSeconds", c.caveExploreSeconds, 30, 7200);
		c.minToolDurabilityPercent = r.integer("minToolDurabilityPercent", c.minToolDurabilityPercent, 0, 50);
		c.minEnchantedToolDurability = r.integer("minEnchantedToolDurability", c.minEnchantedToolDurability, 1, 500);
		c.field = r.box("field");
		c.pen = r.box("pen");
		c.craft = dev.farmbot.craft.CraftConfig.fromJson(o.get("craft"), warn);
		c.smelt = dev.farmbot.smelt.SmeltConfig.fromJson(o.get("smelt"), warn);
		c.xp = dev.farmbot.xp.XpConfig.fromJson(o.get("xp"), warn);
		c.breeze = dev.farmbot.breeze.BreezeConfig.fromJson(o.get("breeze"), warn);
		c.raid = dev.farmbot.raid.RaidConfig.fromJson(o.get("raid"), warn);
		c.mobfarm = dev.farmbot.mobfarm.MobFarmConfig.fromJson(o.get("mobfarm"), warn);
		if (c.owners.stream().noneMatch(dev.farmbot.logic.OwnerPolicy::isOwnerName)) {
			warn.accept("'owners' does not contain " + dev.farmbot.logic.OwnerPolicy.OWNER
					+ ": nobody can command the bot by chat (other names are never accepted)");
		}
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
		o.addProperty("chatIntervalMs", chatIntervalMs);
		o.addProperty("autoRespawn", autoRespawn);
		o.addProperty("resumeAfterDeath", resumeAfterDeath);
		o.addProperty("eatAtFood", eatAtFood);
		o.addProperty("fleeHealth", fleeHealth);
		o.addProperty("resumeHealth", resumeHealth);
		o.addProperty("defendRadius", defendRadius);
		o.addProperty("fightBack", fightBack);
		o.addProperty("autoArmor", autoArmor);
		o.addProperty("autoTotem", autoTotem);
		o.addProperty("autoShield", autoShield);
		o.addProperty("dropJunk", dropJunk);
		o.addProperty("useShulkers", useShulkers);
		o.addProperty("ownerMessages", ownerMessages);
		o.addProperty("worldSeed", worldSeed);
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
		com.google.gson.JsonArray visited = new com.google.gson.JsonArray();
		endCitiesVisited.forEach(visited::add);
		o.add("endCitiesVisited", visited);
		o.addProperty("acceptTpaFromOwner", acceptTpaFromOwner);
		o.addProperty("acceptTradeFromOwner", acceptTradeFromOwner);
		o.addProperty("namedAccept", namedAccept);
		o.addProperty("keepAnimals", keepAnimals);
		o.addProperty("webExploreSeconds", webExploreSeconds);
		o.addProperty("mineMode", mineMode);
		o.addProperty("caveSearchRadius", caveSearchRadius);
		o.addProperty("caveExploreSeconds", caveExploreSeconds);
		o.addProperty("minToolDurabilityPercent", minToolDurabilityPercent);
		o.addProperty("minEnchantedToolDurability", minEnchantedToolDurability);
		o.add("craft", craft.toJson());
		o.add("smelt", smelt.toJson());
		o.add("xp", xp.toJson());
		if (field != null) {
			o.add("field", boxJson(field));
		}
		if (pen != null) {
			o.add("pen", boxJson(pen));
		}
		o.add("breeze", breeze.toJson());
		o.add("raid", raid.toJson());
		o.add("mobfarm", mobfarm.toJson());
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

	private static JsonObject boxJson(dev.farmbot.logic.Box b) {
		JsonObject j = new JsonObject();
		j.addProperty("minX", b.minX());
		j.addProperty("minY", b.minY());
		j.addProperty("minZ", b.minZ());
		j.addProperty("maxX", b.maxX());
		j.addProperty("maxY", b.maxY());
		j.addProperty("maxZ", b.maxZ());
		j.addProperty("dimension", b.dimension());
		return j;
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

		dev.farmbot.logic.Box box(String key) {
			if (!o.has(key) || o.get(key).isJsonNull()) {
				return null;
			}
			try {
				JsonObject b = o.get(key).getAsJsonObject();
				dev.farmbot.logic.Box box = new dev.farmbot.logic.Box(b.get("minX").getAsInt(), b.get("minY").getAsInt(),
						b.get("minZ").getAsInt(), b.get("maxX").getAsInt(), b.get("maxY").getAsInt(), b.get("maxZ").getAsInt(),
						b.get("dimension").getAsString());
				if (!box.reasonable()) {
					throw new IllegalArgumentException("too large");
				}
				return box;
			} catch (RuntimeException ex) {
				warn.accept("'" + key + "' is invalid (" + ex.getMessage() + ") - cleared");
				return null;
			}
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
