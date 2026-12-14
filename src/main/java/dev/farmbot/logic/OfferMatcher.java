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
	/** Clickable "[...]" buttons that may follow on the same line. */
	private static final String BUTTONS = "\\.?!?(?:\\s*\\[[^\\]]*\\])*\\s*$";
	/**
	 * Exact, anchored plugin formats (no free-form prefix: public chat relayed as a system message, e.g.
	 * "Mallory » Freonik ti poslal ...", cannot match).
	 */
	private static final List<Pattern> TRADE = List.of(
			Pattern.compile("^Obchodov\u00e1n\u00ed \u00bb Hr\u00e1\u010d " + NAME + " chce s v\u00e1mi obchodovat" + BUTTONS));
	private static final List<Pattern> TPA = List.of(
			Pattern.compile("^" + NAME + " ti poslal \u017e\u00e1dost o teleport" + BUTTONS),
			Pattern.compile("^" + NAME + " has requested to teleport to you" + BUTTONS),
			Pattern.compile("^" + NAME + " has requested that you teleport to them" + BUTTONS));
	private static final Pattern OWNER_TOKEN = Pattern.compile("(?<![A-Za-z0-9_])" + OwnerPolicy.OWNER + "(?![A-Za-z0-9_])");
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
		// The owner's name must appear exactly (case too) inside ONE text run: a name assembled from
		// differently styled pieces or containing formatting codes ("Fre\u00a7aonik") is not the owner.
		boolean owner = OwnerPolicy.OWNER.equals(sender) && nameInOneRun(parts);
		return new Offer(type, sender, owner, owner ? findAccept(parts) : null);
	}

	static boolean nameInOneRun(List<Part> parts) {
		if (parts == null || parts.isEmpty()) {
			return false;
		}
		for (Part p : parts) {
			// formatting codes become separators, so "Fre\u00a7aonik" no longer contains the token
			if (p != null && p.text() != null && OWNER_TOKEN.matcher(p.text().replaceAll("\u00a7.?", " ")).find()) {
				return true;
			}
		}
		return false;
	}

	/** Follow-up buttons (separate message): only an accept that names the owner, never bare or token-only. */
	public static String findNamedAccept(List<Part> parts) {
		String cmd = findAccept(parts);
		return cmd != null && OutgoingGuard.namesOwner(cmd) ? cmd : null;
	}

	/**
	 * Follow-up buttons for a pending owner request of {@code type}: an accept of the same type that
	 * names the owner, or - with {@code namedAccept}, which rewrites it to the named form, plus the race
	 * check - a bare accept. Never one that names someone else or only carries a token.
	 */
	public static String findFollowUpAccept(List<Part> parts, Type type, boolean namedAccept) {
		String cmd = findAccept(parts);
		if (cmd == null || !(type == Type.TPA ? "tpa" : "trade").equals(OutgoingGuard.acceptType(cmd))) {
			return null;
		}
		if (OutgoingGuard.namesOwner(cmd)) {
			return cmd;
		}
		return namedAccept && OutgoingGuard.isBare(cmd) ? cmd : null;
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
