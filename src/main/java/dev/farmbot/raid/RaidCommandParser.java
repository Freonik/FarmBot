package dev.farmbot.raid;

import java.util.Locale;

/**
 * Parses {@code raid [count|<minutes>m]}, {@code setraidspot [x y z]} and {@code setraidchest}. Returns null
 * for any other verb. Minecraft-free.
 */
public final class RaidCommandParser {
	public static final String USAGE = "raid [raids | <minutes>m], setraidspot [x y z | clear], setraidchest [clear], unsetraidspot, setraidkill [x y z | clear]";
	public static final int MAX_RAIDS = 1000;
	public static final int MAX_MINUTES = 24 * 60;

	public enum Kind { RAID, SET_SPOT, SET_SPOT_AT, SET_CHEST, CLEAR_SPOT, CLEAR_CHEST, SET_KILL, SET_KILL_AT, CLEAR_KILL, ERROR }

	/** {@code raids}/{@code minutes}: 0 = no limit. */
	public record Parsed(Kind kind, int raids, int minutes, int x, int y, int z, String error) {
		static Parsed error(String e) {
			return new Parsed(Kind.ERROR, 0, 0, 0, 0, 0, e);
		}

		/** Canonical command line (BotCommand target, resume). */
		public String describe() {
			return switch (kind) {
				case RAID -> "raid" + (raids > 0 ? " " + raids : minutes > 0 ? " " + minutes + "m" : "");
				case SET_SPOT -> "setraidspot";
				case SET_SPOT_AT -> "setraidspot " + x + " " + y + " " + z;
				case SET_CHEST -> "setraidchest";
				case CLEAR_SPOT -> "setraidspot clear";
				case CLEAR_CHEST -> "setraidchest clear";
				case SET_KILL -> "setraidkill";
				case SET_KILL_AT -> "setraidkill " + x + " " + y + " " + z;
				case CLEAR_KILL -> "setraidkill clear";
				case ERROR -> "";
			};
		}
	}

	private RaidCommandParser() {
	}

	public static Parsed parse(String line) {
		if (line == null) {
			return null;
		}
		String[] w = line.trim().split("\\s+");
		if (w.length == 0 || w[0].isEmpty()) {
			return null;
		}
		String verb = w[0].toLowerCase(Locale.ROOT);
		switch (verb) {
			case "raid", "raids" -> {
				if (w.length == 1) {
					return new Parsed(Kind.RAID, 0, 0, 0, 0, 0, null);
				}
				if (w.length > 3) {
					return Parsed.error("usage: " + USAGE);
				}
				String a = (w[1] + (w.length == 3 ? w[2] : "")).toLowerCase(Locale.ROOT);
				boolean minutes = a.endsWith("min") || a.endsWith("m");
				String num = a.endsWith("min") ? a.substring(0, a.length() - 3) : minutes ? a.substring(0, a.length() - 1) : a;
				int n;
				try {
					n = Integer.parseInt(num);
				} catch (NumberFormatException e) {
					return Parsed.error("usage: " + USAGE);
				}
				if (minutes) {
					return n < 1 || n > MAX_MINUTES ? Parsed.error("minutes must be 1-" + MAX_MINUTES)
							: new Parsed(Kind.RAID, 0, n, 0, 0, 0, null);
				}
				return n < 1 || n > MAX_RAIDS ? Parsed.error("raids must be 1-" + MAX_RAIDS)
						: new Parsed(Kind.RAID, n, 0, 0, 0, 0, null);
			}
			case "setraidkill" -> {
				if (w.length == 2 && w[1].equalsIgnoreCase("clear")) {
					return new Parsed(Kind.CLEAR_KILL, 0, 0, 0, 0, 0, null);
				}
				if (w.length == 4) {
					try {
						return new Parsed(Kind.SET_KILL_AT, 0, 0, dev.farmbot.util.CoordParse.blockOrThrow(w[1]), dev.farmbot.util.CoordParse.blockOrThrow(w[2]), dev.farmbot.util.CoordParse.blockOrThrow(w[3]), null);
					} catch (NumberFormatException e) {
						return Parsed.error("usage: setraidkill [x y z | clear]");
					}
				}
				return w.length == 1 ? new Parsed(Kind.SET_KILL, 0, 0, 0, 0, 0, null) : Parsed.error("usage: setraidkill [x y z | clear]");
			}
			case "unsetraidspot" -> {
				return w.length == 1 ? new Parsed(Kind.CLEAR_SPOT, 0, 0, 0, 0, 0, null) : Parsed.error("usage: unsetraidspot");
			}
			case "setraidspot" -> {
				if (w.length == 2 && w[1].equalsIgnoreCase("clear")) {
					return new Parsed(Kind.CLEAR_SPOT, 0, 0, 0, 0, 0, null);
				}
				if (w.length == 1) {
					return new Parsed(Kind.SET_SPOT, 0, 0, 0, 0, 0, null);
				}
				if (w.length != 4) {
					return Parsed.error("usage: setraidspot [x y z]");
				}
				try {
					int x = dev.farmbot.util.CoordParse.blockOrThrow(w[1]);
					int y = dev.farmbot.util.CoordParse.blockOrThrow(w[2]);
					int z = dev.farmbot.util.CoordParse.blockOrThrow(w[3]);
					if (Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000 || Math.abs(y) > 4096) {
						return Parsed.error("coordinates out of range");
					}
					return new Parsed(Kind.SET_SPOT_AT, 0, 0, x, y, z, null);
				} catch (NumberFormatException e) {
					return Parsed.error("usage: setraidspot [x y z]");
				}
			}
			case "setraidchest" -> {
				if (w.length == 2 && w[1].equalsIgnoreCase("clear")) {
					return new Parsed(Kind.CLEAR_CHEST, 0, 0, 0, 0, 0, null);
				}
				return w.length == 1 ? new Parsed(Kind.SET_CHEST, 0, 0, 0, 0, 0, null) : Parsed.error("usage: setraidchest [clear]");
			}
			default -> {
				return null;
			}
		}
	}
}
