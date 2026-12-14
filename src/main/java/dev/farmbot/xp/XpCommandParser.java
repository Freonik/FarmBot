package dev.farmbot.xp;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parser for the XP commands (Minecraft-free, unit tested):
 * {@code xp <levels> [ores|mobfarm|auto]} and {@code setxpspot [clear]}. Returns null for any other verb
 * so the main command parser handles it.
 */
public final class XpCommandParser {
	public static final int MAX_LEVEL = 1000;
	public static final String USAGE = "xp <levels> [ores|mobfarm|auto], setxpspot [clear]";

	public enum Kind { XP, SET_SPOT, CLEAR_SPOT }

	/** @param levels target experience level (XP only), @param mode requested mode (XP only) */
	public record XpCommand(Kind kind, int levels, XpPlanner.Mode mode) {
		public String describe() {
			return switch (kind) {
				case XP -> "xp " + levels + " " + mode.id();
				case SET_SPOT -> "setxpspot";
				case CLEAR_SPOT -> "setxpspot clear";
			};
		}
	}

	public record Result(XpCommand command, String error) {
		public boolean ok() {
			return command != null;
		}
	}

	private XpCommandParser() {
	}

	/** True if the line starts with one of the XP verbs. */
	public static boolean handles(String line) {
		List<String> args = tokenize(line);
		if (args.isEmpty()) {
			return false;
		}
		String verb = args.get(0).toLowerCase(Locale.ROOT);
		return verb.equals("xp") || verb.equals("setxpspot");
	}

	/** Parses an XP command; null if the verb is not an XP verb. */
	public static Result parse(String line) {
		if (!handles(line)) {
			return null;
		}
		List<String> args = tokenize(line);
		String verb = args.get(0).toLowerCase(Locale.ROOT);
		List<String> rest = args.subList(1, args.size());
		if (verb.equals("setxpspot")) {
			if (rest.isEmpty()) {
				return new Result(new XpCommand(Kind.SET_SPOT, 0, XpPlanner.Mode.AUTO), null);
			}
			if (rest.size() == 1 && rest.get(0).equalsIgnoreCase("clear")) {
				return new Result(new XpCommand(Kind.CLEAR_SPOT, 0, XpPlanner.Mode.AUTO), null);
			}
			return fail("usage: setxpspot [clear] (stand on the AFK spot of your mob farm)");
		}
		if (rest.isEmpty() || rest.size() > 2) {
			return fail("usage: " + USAGE.substring(0, USAGE.indexOf(',')));
		}
		Integer levels = parseLevel(rest.get(0));
		if (levels == null) {
			return fail("levels must be a number 1-" + MAX_LEVEL + ", got '" + rest.get(0) + "'. usage: xp <levels> [ores|mobfarm|auto]");
		}
		XpPlanner.Mode mode = XpPlanner.Mode.AUTO;
		if (rest.size() == 2) {
			mode = XpPlanner.Mode.parse(rest.get(1));
			if (mode == null) {
				return fail("unknown xp mode '" + rest.get(1) + "' (ores, mobfarm or auto)");
			}
		}
		return new Result(new XpCommand(Kind.XP, levels, mode), null);
	}

	private static Result fail(String msg) {
		return new Result(null, msg);
	}

	static Integer parseLevel(String s) {
		if (s == null || s.isEmpty() || s.length() > 4) {
			return null;
		}
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c < '0' || c > '9') {
				return null;
			}
		}
		int v = Integer.parseInt(s);
		return v >= 1 && v <= MAX_LEVEL ? v : null;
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
