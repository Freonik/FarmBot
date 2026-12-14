package dev.farmbot.logic;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The single gate for everything FarmBot sends to the server. Only two things are ever allowed:
 * <ol>
 *   <li>a private reply to the owner: exactly {@code msg Freonik <text>};</li>
 *   <li>an accept command for a TPA/trade request taken from a server message's click event: an
 *       accept-type command whose other arguments are only the owner's name or an opaque token.</li>
 * </ol>
 * Public chat is never allowed. Pure Java so the policy can be unit tested.
 */
public final class OutgoingGuard {
	public record Decision(boolean allowed, String reason) {
		static Decision allow(String why) {
			return new Decision(true, why);
		}

		static Decision deny(String why) {
			return new Decision(false, why);
		}
	}

	/** Commands that accept a request. Plugin namespaces ("essentials:tpaccept") are stripped first. */
	static final Set<String> ACCEPT_VERBS = Set.of("tpaccept", "tpyes", "tpaaccept", "etpaccept", "etpyes",
			"tradeaccept", "tpahereaccept");
	/** Verbs that need an accept word as a sub-command ("trade accept", "obchod prijmout"). */
	static final Set<String> SUB_VERBS = Set.of("trade", "obchod", "obchodovani", "tpa", "tpahere", "etrade");
	static final Set<String> ACCEPT_WORDS = Set.of("accept", "yes", "prijmout", "přijmout", "potvrdit", "ano");
	static final Set<String> DENY_WORDS = Set.of("deny", "decline", "no", "cancel", "tpdeny", "tpno", "tpadeny",
			"odmitnout", "odmítnout", "zrusit", "zrušit", "ne", "reject");
	private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{7,63}");
	private static final int MAX_COMMAND = 100;

	private OutgoingGuard() {
	}

	/**
	 * An opaque request id: 8-64 chars of letters/digits/dashes that can never be a player name
	 * (player names are at most 16 chars and never contain '-').
	 */
	static boolean isToken(String a) {
		return TOKEN.matcher(a).matches() && (a.length() > 16 || a.indexOf('-') >= 0);
	}

	/** Public chat: always refused. */
	public static Decision checkChat(String text) {
		return Decision.deny("public chat is never sent");
	}

	/**
	 * @param command command without the leading '/'
	 */
	public static Decision checkCommand(String command) {
		if (command == null) {
			return Decision.deny("null command");
		}
		String c = command.startsWith("/") ? command.substring(1) : command;
		if (c.isEmpty() || c.length() > 256 || c.indexOf('\n') >= 0 || c.indexOf('\r') >= 0 || c.indexOf('§') >= 0) {
			return Decision.deny("malformed command");
		}
		List<String> parts = List.of(c.split(" ", -1));
		if (parts.isEmpty() || parts.get(0).isEmpty()) {
			return Decision.deny("empty command");
		}
		String verb = parts.get(0).toLowerCase(Locale.ROOT);
		if (verb.equals("msg")) {
			if (parts.size() < 3 || !parts.get(1).equals(OwnerPolicy.OWNER) || parts.get(2).isBlank()) {
				return Decision.deny("msg only to " + OwnerPolicy.OWNER);
			}
			return Decision.allow("reply to owner");
		}
		return checkAccept(c);
	}

	/**
	 * {@code namedAccept}: a bare accept ("tpaccept", "trade accept") names the owner explicitly so the
	 * plugin cannot pick someone else's (later) request. Commands with arguments are kept as they are.
	 */
	public static String withOwnerName(String command) {
		String c = command.startsWith("/") ? command.substring(1) : command;
		String[] t = c.toLowerCase(Locale.ROOT).split(" ");
		String verb = t[0].substring(t[0].indexOf(':') + 1);
		boolean bare = ACCEPT_VERBS.contains(verb) ? t.length == 1 : SUB_VERBS.contains(verb) && t.length == 2 && ACCEPT_WORDS.contains(t[1]);
		return bare ? c + " " + OwnerPolicy.OWNER : c;
	}

	/** True for an accept command without any argument ("tpaccept", "trade accept"). */
	public static boolean isBareAccept(String command) {
		return isBare(command);
	}

	/** Same as {@link #isBareAccept}. */
	public static boolean isBare(String command) {
		String c = command.startsWith("/") ? command.substring(1) : command;
		return checkAccept(c).allowed() && !withOwnerName(c).equals(c);
	}

	/** "tpa" or "trade" for an accept command, null otherwise. */
	public static String acceptType(String command) {
		String c = (command.startsWith("/") ? command.substring(1) : command).toLowerCase(Locale.ROOT);
		String verb = c.split(" ")[0];
		verb = verb.substring(verb.indexOf(':') + 1);
		if (verb.startsWith("tp") || verb.startsWith("etp")) {
			return "tpa";
		}
		if (verb.contains("trade") || verb.startsWith("obchod")) {
			return "trade";
		}
		return null;
	}

	/** True if the (accept) command names the owner as an argument. */
	public static boolean namesOwner(String command) {
		String c = command.startsWith("/") ? command.substring(1) : command;
		String[] t = c.split(" ");
		for (int i = 1; i < t.length; i++) {
			if (OwnerPolicy.isOwnerName(t[i])) {
				return true;
			}
		}
		return false;
	}

	/** Accept commands from click events (see class doc). */
	public static Decision checkAccept(String command) {
		String c = command.startsWith("/") ? command.substring(1) : command;
		if (c.length() > MAX_COMMAND) {
			return Decision.deny("accept command too long");
		}
		if (!c.matches("[A-Za-z0-9_:\\- áířýš]+") || c.contains("  ") || c.startsWith(" ") || c.endsWith(" ")) {
			return Decision.deny("unexpected characters");
		}
		String[] t = c.toLowerCase(Locale.ROOT).split(" ");
		String verb = t[0];
		int colon = verb.indexOf(':');
		if (colon >= 0) {
			verb = verb.substring(colon + 1);
		}
		int argStart;
		if (ACCEPT_VERBS.contains(verb)) {
			argStart = 1;
		} else if (SUB_VERBS.contains(verb) && t.length >= 2 && ACCEPT_WORDS.contains(t[1])) {
			argStart = 2;
		} else {
			return Decision.deny("not an accept command");
		}
		for (String word : t) {
			if (DENY_WORDS.contains(word)) {
				return Decision.deny("contains a deny word");
			}
		}
		String[] original = c.split(" ");
		for (int i = argStart; i < original.length; i++) {
			String a = original[i];
			if (OwnerPolicy.isOwnerName(a)) {
				continue;
			}
			if (isToken(a)) {
				continue; // UUID / opaque request id
			}
			return Decision.deny("argument '" + a + "' is not the owner or a token");
		}
		return Decision.allow("accept command");
	}
}
