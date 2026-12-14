package dev.farmbot.logic;

import java.util.regex.Pattern;

/** Trade window partner verification: the title or a slot name must contain exactly "Freonik". */
public final class PartnerCheck {
	private static final Pattern OWNER = Pattern.compile("(?<![A-Za-z0-9_])" + OwnerPolicy.OWNER + "(?![A-Za-z0-9_])");

	private PartnerCheck() {
	}

	/** Exact-case whole-token match after turning formatting codes into separators. */
	public static boolean namesOwner(String text) {
		return text != null && OWNER.matcher(text.replaceAll("§.?", " ")).find();
	}

	/** True if any of the texts names the owner. */
	public static boolean anyNamesOwner(Iterable<String> texts) {
		for (String t : texts) {
			if (namesOwner(t)) {
				return true;
			}
		}
		return false;
	}
}
