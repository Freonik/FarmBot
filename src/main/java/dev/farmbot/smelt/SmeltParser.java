package dev.farmbot.smelt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Parses {@code smelt [item|all] [count]} (the text after the command prefix). Pure logic. Lines whose
 * first word is not "smelt" are not ours ({@link #parse} returns null) and go to the normal parser.
 */
public final class SmeltParser {
	public static final String VERB = "smelt";
	public static final int MAX_COUNT = 100_000;
	public static final String USAGE = "smelt [item|all] [count] - items: all (raw ores + raw food), ores, food, iron, gold, copper, "
			+ "raw_iron, beef, potato, kelp, ..., sand/glass, cobblestone, ancient_debris";

	/** A parsed request: {@code items} namespaced inputs, {@code count} 0 = everything available. */
	public record Request(String label, List<String> items, int count) {
		public String describe() {
			return VERB + " " + label + (count > 0 ? " " + count : "");
		}
	}

	/** {@code request} or {@code error} is set. */
	public record Result(Request request, String error) {
		public boolean ok() {
			return request != null;
		}
	}

	private SmeltParser() {
	}

	/** True if the line is a smelt command (first word "smelt", any case). */
	public static boolean isSmelt(String line) {
		List<String> t = tokens(line);
		return !t.isEmpty() && t.get(0).toLowerCase(Locale.ROOT).equals(VERB);
	}

	/**
	 * @param defaults the configured default set ({@code smelt.items})
	 * @return null if the line is not a smelt command
	 */
	public static Result parse(String line, Collection<String> defaults) {
		List<String> t = tokens(line);
		if (t.isEmpty() || !t.get(0).toLowerCase(Locale.ROOT).equals(VERB)) {
			return null;
		}
		List<String> args = t.subList(1, t.size());
		if (args.size() > 2) {
			return new Result(null, "too many arguments. usage: " + USAGE);
		}
		String what = "all";
		int count = 0;
		if (args.size() == 1) {
			Integer c = count(args.get(0));
			if (c != null) {
				count = c;
			} else {
				what = args.get(0).toLowerCase(Locale.ROOT);
			}
		} else if (args.size() == 2) {
			what = args.get(0).toLowerCase(Locale.ROOT);
			Integer c = count(args.get(1));
			if (c == null) {
				return new Result(null, "count must be a number 1-" + MAX_COUNT + ", got '" + args.get(1) + "'. usage: " + USAGE);
			}
			count = c;
		}
		if (what.length() > 64) {
			return new Result(null, "item name too long. usage: " + USAGE);
		}
		List<String> items = SmeltRules.resolve(what, defaults);
		if (items.isEmpty()) {
			if (what.equals("all")) {
				return new Result(null, "smelt.items in the config is empty - name an item. usage: " + USAGE);
			}
			return new Result(null, "cannot smelt '" + what + "'. usage: " + USAGE);
		}
		String label = SmeltRules.path(what).isEmpty() ? what : SmeltRules.path(what);
		return new Result(new Request(label, List.copyOf(items), count), null);
	}

	static Integer count(String s) {
		if (s == null || s.isEmpty() || s.length() > 6) {
			return null;
		}
		for (int i = 0; i < s.length(); i++) {
			char ch = s.charAt(i);
			if (ch < '0' || ch > '9') {
				return null;
			}
		}
		int v = Integer.parseInt(s);
		return v >= 1 && v <= MAX_COUNT ? v : null;
	}

	static List<String> tokens(String line) {
		List<String> out = new ArrayList<>();
		if (line == null) {
			return out;
		}
		for (String p : line.trim().split("\\s+")) {
			if (!p.isEmpty()) {
				out.add(p);
			}
		}
		return out;
	}
}
