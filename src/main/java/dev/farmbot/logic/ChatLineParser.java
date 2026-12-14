package dev.farmbot.logic;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses plain-text chat lines (used only when the client did not get a verified sender, i.e. for
 * system / "disguised" chat). Recognises vanilla and the common Essentials/Paper formats.
 */
public final class ChatLineParser {
	private static final String NAME = "([A-Za-z0-9_]{1,16})";
	private static final Pattern FORMAT_CODES = Pattern.compile("\u00a7[0-9a-fk-orA-FK-OR]");
	private static final Pattern PUBLIC = Pattern.compile("^<" + NAME + "> (.*)$", Pattern.DOTALL);
	private static final Pattern VANILLA_WHISPER = Pattern.compile("^" + NAME + " whispers to you: (.*)$", Pattern.DOTALL);
	private static final String ME = "(?:me|you|ja|j\u00e1|ty|tebe|m\u011b)";
	private static final Pattern ESSENTIALS_WHISPER = Pattern.compile("^\\[" + NAME + " -> " + ME + "\\] (.*)$",
			Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
	/** "Freonik -> ty: text" style (plugin /msg). */
	private static final Pattern ARROW_WHISPER = Pattern.compile("^" + NAME + " -> " + ME + "\\s*[:\u00bb] ?(.*)$",
			Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
	private static final Pattern CONSOLE_SAY = Pattern.compile("^\\[(Server|Rcon)\\] (.*)$", Pattern.DOTALL);

	private ChatLineParser() {
	}

	public static String stripFormatting(String s) {
		return s == null ? "" : FORMAT_CODES.matcher(s).replaceAll("");
	}

	/**
	 * @param line plain chat line
	 * @return the parsed message, or null if the line has no recognisable sender
	 */
	public static InboundMessage parse(String line) {
		if (line == null) {
			return null;
		}
		String s = stripFormatting(line).trim();
		Matcher m = CONSOLE_SAY.matcher(s);
		if (m.matches()) {
			return new InboundMessage(m.group(1), m.group(2), InboundMessage.Kind.CONSOLE_PUBLIC);
		}
		m = VANILLA_WHISPER.matcher(s);
		if (m.matches()) {
			String who = m.group(1);
			return new InboundMessage(who, m.group(2), isConsoleName(who) ? InboundMessage.Kind.CONSOLE : InboundMessage.Kind.WHISPER);
		}
		m = ESSENTIALS_WHISPER.matcher(s);
		if (m.matches()) {
			String who = m.group(1);
			return new InboundMessage(who, m.group(2), isConsoleName(who) ? InboundMessage.Kind.CONSOLE : InboundMessage.Kind.WHISPER);
		}
		m = ARROW_WHISPER.matcher(s);
		if (m.matches()) {
			String who = m.group(1);
			return new InboundMessage(who, m.group(2), isConsoleName(who) ? InboundMessage.Kind.CONSOLE : InboundMessage.Kind.WHISPER);
		}
		m = PUBLIC.matcher(s);
		if (m.matches()) {
			return new InboundMessage(m.group(1), m.group(2), InboundMessage.Kind.PUBLIC);
		}
		return null;
	}

	public static boolean isConsoleName(String name) {
		if (name == null) {
			return false;
		}
		String n = name.toLowerCase(Locale.ROOT);
		return n.equals("server") || n.equals("rcon") || n.equals("console");
	}

	/**
	 * If {@code body} starts with {@code prefix} (case-insensitive) followed by whitespace or end,
	 * returns the remainder (trimmed); otherwise null.
	 */
	public static String stripPrefix(String body, String prefix) {
		if (body == null || prefix == null || prefix.isEmpty()) {
			return null;
		}
		String b = stripFormatting(body).trim();
		if (b.length() < prefix.length() || !b.regionMatches(true, 0, prefix, 0, prefix.length())) {
			return null;
		}
		if (b.length() == prefix.length()) {
			return "";
		}
		char next = b.charAt(prefix.length());
		if (!Character.isWhitespace(next)) {
			return null;
		}
		return b.substring(prefix.length()).trim();
	}
}
