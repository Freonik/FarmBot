package dev.farmbot.util;

/**
 * Parses one coordinate word typed in chat into a block coordinate. Accepts whole numbers and
 * decimals as F3 shows them ("123", "-5", "123.32", "-0.5", "12,7"); decimals are floored like
 * Minecraft does (123.32 -> 123, -0.5 -> -1). Returns null for anything else. Minecraft-free.
 */
public final class CoordParse {
	private CoordParse() {
	}

	public static Long block(String s) {
		if (s == null || s.isEmpty() || s.length() > 20) {
			return null;
		}
		String t = s.replace(',', '.');
		if (t.charAt(0) == '+') {
			t = t.substring(1);
			if (t.isEmpty() || t.charAt(0) == '-') {
				return null;
			}
		}
		int i = t.charAt(0) == '-' ? 1 : 0;
		int digits = 0;
		boolean dot = false;
		for (; i < t.length(); i++) {
			char c = t.charAt(i);
			if (c == '.') {
				if (dot) {
					return null;
				}
				dot = true;
			} else if (c >= '0' && c <= '9') {
				digits++;
			} else {
				return null;
			}
		}
		if (digits == 0 || t.endsWith(".") || t.startsWith(".") || t.startsWith("-.")) {
			return null;
		}
		double v = Double.parseDouble(t);
		if (Math.abs(v) > 1.0e9) {
			return null;
		}
		return (long) Math.floor(v);
	}

	/** Like {@link #block} but throws NumberFormatException instead of returning null. */
	public static int blockOrThrow(String s) {
		Long v = block(s);
		if (v == null) {
			throw new NumberFormatException(s);
		}
		return v.intValue();
	}
}
