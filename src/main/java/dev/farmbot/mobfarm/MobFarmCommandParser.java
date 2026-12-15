package dev.farmbot.mobfarm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Parser for the mob-farm commands (Minecraft-free, unit tested):
 * {@code setmobspot [x y z | clear]}, {@code setmobchest [clear]} and {@code mobfarm [minutes | <item> <count>]}.
 * Returns null for any other verb so the main command parser handles it.
 */
public final class MobFarmCommandParser {
	public static final int MAX_MINUTES = 10_080; // one week
	public static final int MAX_COUNT = 1_000_000;
	public static final String USAGE = "mobfarm [minutes | <item> <count>], setmobspot [x y z | clear], setmobchest [clear]";
	private static final Pattern ITEM = Pattern.compile("([a-z0-9_.-]+:)?[a-z0-9_./-]+");

	public enum Kind { START, SET_SPOT_HERE, SET_SPOT_AT, CLEAR_SPOT, SET_CHEST, CLEAR_CHEST, ERROR }

	/**
	 * @param minutes time limit for START (0 = none)
	 * @param item    namespaced item id of the target for START, or null
	 * @param count   target item count for START (0 = none)
	 */
	public record Parsed(Kind kind, int x, int y, int z, int minutes, String item, int count, String error) {
		/** Canonical command line (re-parsed on resume after death / auto-replace). */
		public String describe() {
			return switch (kind) {
				case START -> item != null ? "mobfarm " + item + " " + count : minutes > 0 ? "mobfarm " + minutes : "mobfarm";
				case SET_SPOT_HERE -> "setmobspot";
				case SET_SPOT_AT -> "setmobspot " + x + " " + y + " " + z;
				case CLEAR_SPOT -> "setmobspot clear";
				case SET_CHEST -> "setmobchest";
				case CLEAR_CHEST -> "setmobchest clear";
				case ERROR -> "error";
			};
		}
	}

	private MobFarmCommandParser() {
	}

	/** Lower-cased first word, "" for an empty line. */
	public static String verb(String line) {
		List<String> a = tokenize(line);
		return a.isEmpty() ? "" : a.get(0).toLowerCase(Locale.ROOT);
	}

	public static boolean handles(String line) {
		String v = verb(line);
		return v.equals("mobfarm") || v.equals("setmobspot") || v.equals("setmobchest");
	}

	/** Parses a mob-farm command; null if the verb is not one of ours. */
	public static Parsed parse(String line) {
		if (!handles(line)) {
			return null;
		}
		List<String> args = tokenize(line);
		String verb = args.get(0).toLowerCase(Locale.ROOT);
		List<String> rest = args.subList(1, args.size());
		switch (verb) {
			case "setmobspot" -> {
				if (rest.isEmpty()) {
					return of(Kind.SET_SPOT_HERE, 0, 0, 0);
				}
				if (rest.size() == 1 && rest.get(0).equalsIgnoreCase("clear")) {
					return of(Kind.CLEAR_SPOT, 0, 0, 0);
				}
				if (rest.size() == 3) {
					Integer x = coord(rest.get(0), 30_000_000);
					Integer y = coord(rest.get(1), 4096);
					Integer z = coord(rest.get(2), 30_000_000);
					if (x != null && y != null && z != null) {
						return of(Kind.SET_SPOT_AT, x, y, z);
					}
				}
				return fail("usage: setmobspot [x y z | clear] (stand on the AFK spot of your mob farm, or give whole-block coordinates)");
			}
			case "setmobchest" -> {
				if (rest.isEmpty()) {
					return of(Kind.SET_CHEST, 0, 0, 0);
				}
				if (rest.size() == 1 && rest.get(0).equalsIgnoreCase("clear")) {
					return of(Kind.CLEAR_CHEST, 0, 0, 0);
				}
				return fail("usage: setmobchest [clear] (stand within 6 blocks of the chest for the mob farm's drops)");
			}
			default -> {
				return parseStart(rest);
			}
		}
	}

	private static Parsed parseStart(List<String> rest) {
		if (rest.isEmpty()) {
			return new Parsed(Kind.START, 0, 0, 0, 0, null, 0, null);
		}
		if (rest.size() == 1) {
			Integer m = number(rest.get(0), MAX_MINUTES);
			if (m == null) {
				return fail("minutes must be a number 1-" + MAX_MINUTES + ", got '" + rest.get(0) + "'. usage: mobfarm [minutes | <item> <count>]");
			}
			return new Parsed(Kind.START, 0, 0, 0, m, null, 0, null);
		}
		if (rest.size() == 2) {
			String item = itemId(rest.get(0));
			if (item == null) {
				return fail("'" + rest.get(0) + "' is not an item id. usage: mobfarm <item> <count>, e.g. mobfarm gunpowder 640");
			}
			Integer n = number(rest.get(1), MAX_COUNT);
			if (n == null) {
				return fail("count must be a number 1-" + MAX_COUNT + ", got '" + rest.get(1) + "'. usage: mobfarm <item> <count>");
			}
			return new Parsed(Kind.START, 0, 0, 0, 0, item, n, null);
		}
		return fail("usage: mobfarm [minutes | <item> <count>]");
	}

	/** "gunpowder" -> "minecraft:gunpowder"; null if it is not a plausible item id (or only digits). */
	static String itemId(String s) {
		String t = s.toLowerCase(Locale.ROOT);
		if (!ITEM.matcher(t).matches() || t.chars().allMatch(Character::isDigit)) {
			return null;
		}
		return t.indexOf(':') >= 0 ? t : "minecraft:" + t;
	}

	static Integer number(String s, int max) {
		if (s == null || s.isEmpty() || s.length() > 9) {
			return null;
		}
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) < '0' || s.charAt(i) > '9') {
				return null;
			}
		}
		int v = Integer.parseInt(s);
		return v >= 1 && v <= max ? v : null;
	}

	static Integer coord(String s, int maxAbs) {
		if (s == null || s.isEmpty() || s.length() > 9) {
			return null;
		}
		int start = s.charAt(0) == '-' ? 1 : 0;
		if (start == s.length()) {
			return null;
		}
		for (int i = start; i < s.length(); i++) {
			if (s.charAt(i) < '0' || s.charAt(i) > '9') {
				return null;
			}
		}
		int v = Integer.parseInt(s);
		return Math.abs(v) <= maxAbs ? v : null;
	}

	private static Parsed of(Kind k, int x, int y, int z) {
		return new Parsed(k, x, y, z, 0, null, 0, null);
	}

	private static Parsed fail(String msg) {
		return new Parsed(Kind.ERROR, 0, 0, 0, 0, null, 0, msg);
	}

	static List<String> tokenize(String input) {
		List<String> out = new ArrayList<>();
		if (input == null) {
			return out;
		}
		for (String part : input.trim().split("\\s+")) {
			if (!part.isEmpty()) {
				out.add(part);
			}
		}
		return out;
	}
}
