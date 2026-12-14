package dev.farmbot.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognises TPA and trade requests in server (system) messages and finds the clickable "accept"
 * part. Pure Java: the Minecraft layer flattens the component tree into {@link Part}s.
 */
public final class OfferMatcher {
	public enum Type { TPA, TRADE }

	/** One node of the message: its own text and the click event it carries (own or inherited). */
	public record Part(String text, String clickAction, String clickValue) {
		public boolean runsCommand() {
			return clickValue != null && ("run_command".equals(clickAction) || "suggest_command".equals(clickAction));
		}
	}

	/** A recognised request. {@code acceptCommand} is null if no usable accept part was found. */
	public record Offer(Type type, String sender, boolean fromOwner, String acceptCommand) {
	}

	private static final String NAME = "([A-Za-z0-9_]{1,16})";
	/** Optional plugin prefix such as "Obchodování » " (no chat-like "<" or ":" so player chat cannot pose as it). */
	private static final String PREFIX = "^(?:[^<>:]{0,40}?\u00bb\\s*)?";
	private static final List<Pattern> TRADE = List.of(
			Pattern.compile(PREFIX + "(?:Hr\u00e1\u010d\\s+)?" + NAME + "\\s+chce\\s+s\\s+v\u00e1mi\\s+obchodovat", Pattern.CASE_INSENSITIVE),
			Pattern.compile(PREFIX + "(?:Player\\s+)?" + NAME + "\\s+(?:wants\\s+to\\s+trade\\s+with\\s+you|has\\s+requested\\s+to\\s+trade\\s+with\\s+you|sent\\s+you\\s+a\\s+trade\\s+request)",
					Pattern.CASE_INSENSITIVE));
	private static final List<Pattern> TPA = List.of(
			Pattern.compile(PREFIX + NAME + "\\s+ti\\s+poslal[a]?\\s+\u017e\u00e1dost\\s+o\\s+teleport", Pattern.CASE_INSENSITIVE),
			Pattern.compile(PREFIX + NAME + "\\s+t\u011b\\s+\u017e\u00e1d\u00e1\\s+o\\s+teleport", Pattern.CASE_INSENSITIVE),
			Pattern.compile(PREFIX + NAME + "\\s+po\u017e\u00e1dal[a]?\\s+o\\s+teleport", Pattern.CASE_INSENSITIVE),
			Pattern.compile(PREFIX + NAME + "\\s+has\\s+requested\\s+to\\s+teleport\\s+to\\s+you", Pattern.CASE_INSENSITIVE),
			Pattern.compile(PREFIX + NAME + "\\s+has\\s+requested\\s+that\\s+you\\s+teleport\\s+to\\s+them", Pattern.CASE_INSENSITIVE));
	private static final List<String> ACCEPT_LABELS = List.of("p\u0159ijmout", "prijmout", "\u2714", "\u2713", "accept",
			"ano", "yes", "potvrdit");

	private OfferMatcher() {
	}

	/** Strips formatting codes and collapses whitespace. */
	public static String normalize(String s) {
		return ChatLineParser.stripFormatting(s == null ? "" : s).replaceAll("\\s+", " ").trim();
	}

	/**
	 * @param plainText the whole message as plain text
	 * @param parts     the message's nodes (may be empty)
	 * @return the offer, or null if this is not a TPA/trade request
	 */
	public static Offer match(String plainText, List<Part> parts) {
		String text = normalize(plainText);
		Type type = null;
		String sender = null;
		for (Pattern p : TRADE) {
			Matcher m = p.matcher(text);
			if (m.find()) {
				type = Type.TRADE;
				sender = m.group(1);
				break;
			}
		}
		if (type == null) {
			for (Pattern p : TPA) {
				Matcher m = p.matcher(text);
				if (m.find()) {
					type = Type.TPA;
					sender = m.group(1);
					break;
				}
			}
		}
		if (type == null) {
			return null;
		}
		boolean owner = OwnerPolicy.isOwnerName(sender);
		return new Offer(type, sender, owner, owner ? findAccept(parts) : null);
	}

	private static String label(String text) {
		return normalize(text).replace("[", "").replace("]", "").replace("|", "").trim().toLowerCase(Locale.ROOT);
	}

	/**
	 * The command behind the accept button: preferably a part labelled Přijmout/✔/Accept; otherwise the
	 * only part whose command the {@link OutgoingGuard} accepts. Always re-checked by the guard.
	 */
	public static String findAccept(List<Part> parts) {
		if (parts == null) {
			return null;
		}
		for (Part p : parts) {
			if (p != null && p.runsCommand() && ACCEPT_LABELS.contains(label(p.text()))) {
				String cmd = stripSlash(p.clickValue());
				if (OutgoingGuard.checkAccept(cmd).allowed()) {
					return cmd;
				}
			}
		}
		List<String> candidates = new ArrayList<>();
		for (Part p : parts) {
			if (p != null && p.runsCommand()) {
				String cmd = stripSlash(p.clickValue());
				if (OutgoingGuard.checkAccept(cmd).allowed() && !candidates.contains(cmd)) {
					candidates.add(cmd);
				}
			}
		}
		return candidates.size() == 1 ? candidates.get(0) : null;
	}

	static String stripSlash(String s) {
		String t = s.trim();
		return t.startsWith("/") ? t.substring(1) : t;
	}
}
