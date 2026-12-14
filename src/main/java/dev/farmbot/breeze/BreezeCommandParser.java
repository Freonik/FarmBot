package dev.farmbot.breeze;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses the breeze commands ({@code breeze [rods]}, {@code setbreeze [x y z]}). Returns null for any
 * other command so the main parser handles it. Never throws. Minecraft-free.
 */
public final class BreezeCommandParser {
	public static final int DEFAULT_RODS = 16;
	/** A full inventory of rods (36 stacks). */
	public static final int MAX_RODS = 36 * 64;
	public static final String USAGE = "breeze [rods 1-" + MAX_RODS + "] (default " + DEFAULT_RODS
			+ "), setbreeze [x y z] (no coordinates: where you stand if I can see you, else where I stand)";

	public enum Kind { START, SET_HERE, SET_AT, ERROR }

	/** {@code count} for START; x/y/z for SET_AT; {@code error} for ERROR. */
	public record Parsed(Kind kind, int count, int x, int y, int z, String error) {
		static Parsed error(String msg) {
			return new Parsed(Kind.ERROR, 0, 0, 0, 0, msg);
		}
	}

	private BreezeCommandParser() {
	}

	/** Null if the line is not a breeze command. */
	public static Parsed parse(String line) {
		if (line == null) {
			return null;
		}
		List<String> args = tokenize(line);
		if (args.isEmpty()) {
			return null;
		}
		String verb = args.get(0).toLowerCase(Locale.ROOT);
		List<String> rest = args.subList(1, args.size());
		switch (verb) {
			case "breeze", "breezes", "breezerods": {
				if (rest.isEmpty()) {
					return new Parsed(Kind.START, DEFAULT_RODS, 0, 0, 0, null);
				}
				Long n = rest.size() == 1 ? number(rest.get(0)) : null;
				if (n == null || n < 1 || n > MAX_RODS) {
					return Parsed.error("usage: " + USAGE);
				}
				return new Parsed(Kind.START, n.intValue(), 0, 0, 0, null);
			}
			case "setbreeze": {
				if (rest.isEmpty()) {
					return new Parsed(Kind.SET_HERE, 0, 0, 0, 0, null);
				}
				if (rest.size() != 3) {
					return Parsed.error("usage: setbreeze [x y z]");
				}
				Long x = signed(rest.get(0));
				Long y = signed(rest.get(1));
				Long z = signed(rest.get(2));
				if (x == null || y == null || z == null) {
					return Parsed.error("setbreeze: x y z must be whole numbers");
				}
				if (!BreezeConfig.validCoords(x, y, z)) {
					return Parsed.error("setbreeze: coordinates out of range");
				}
				return new Parsed(Kind.SET_AT, 0, x.intValue(), y.intValue(), z.intValue(), null);
			}
			default:
				return null;
		}
	}

	/** First word of a command line, lower case ("" if none). */
	public static String verb(String line) {
		List<String> args = line == null ? List.of() : tokenize(line);
		return args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
	}

	private static List<String> tokenize(String s) {
		List<String> out = new ArrayList<>();
		for (String t : s.trim().split("\\s+")) {
			if (!t.isEmpty()) {
				out.add(t);
			}
		}
		return out;
	}

	private static Long number(String s) {
		if (s.isEmpty() || s.length() > 7) {
			return null;
		}
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c < '0' || c > '9') {
				return null;
			}
		}
		return Long.parseLong(s);
	}

	private static Long signed(String s) {
		if (s.startsWith("-")) {
			Long v = s.length() > 1 ? number(s.substring(1)) : null;
			return v == null ? null : -v;
		}
		return number(s.startsWith("+") ? s.substring(1) : s);
	}
}
