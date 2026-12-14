package dev.farmbot.logic;

import java.util.ArrayList;
import java.util.List;

/** Makes outgoing text safe for the vanilla chat packet (no section signs / control chars, length cap). */
public final class ChatSanitizer {
	/** Vanilla limit is 256 for chat and command packets; leave room for "/msg Name ". */
	public static final int MAX_PAYLOAD = 200;

	private ChatSanitizer() {
	}

	public static String sanitize(String s) {
		if (s == null) {
			return "";
		}
		StringBuilder b = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\u00a7') {
				b.append('&');
			} else if (c < 32 || c == 127) {
				b.append(' ');
			} else {
				b.append(c);
			}
		}
		return b.toString().replaceAll(" {2,}", " ").trim();
	}

	/** Sanitizes and splits into chunks of at most {@code max} chars, preferring to split at spaces. */
	public static List<String> split(String s, int max) {
		if (max < 8) {
			throw new IllegalArgumentException("max too small");
		}
		List<String> out = new ArrayList<>();
		String rest = sanitize(s);
		while (rest.length() > max) {
			int cut = rest.lastIndexOf(' ', max);
			if (cut < max / 2) {
				cut = max;
			}
			// Do not split a surrogate pair.
			if (Character.isHighSurrogate(rest.charAt(cut - 1))) {
				cut--;
			}
			out.add(rest.substring(0, cut).trim());
			rest = rest.substring(cut).trim();
		}
		if (!rest.isEmpty()) {
			out.add(rest);
		}
		return out;
	}
}
