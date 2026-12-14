package dev.farmbot.logic;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Hard privacy lock: the only player who may ever command the bot is {@link #OWNER}. The config
 * {@code owners} list can only narrow this (keep it, or remove it so nobody can command by chat);
 * any other name in the config is ignored.
 */
public final class OwnerPolicy {
	/** Compiled-in owner. Not configurable on purpose. */
	public static final String OWNER = "Freonik";

	private OwnerPolicy() {
	}

	/**
	 * @param configured the config {@code owners} list; empty or null means "default" (= the owner)
	 * @return the players allowed to command the bot (either [Freonik] or nobody)
	 */
	public static List<String> effectiveOwners(Collection<String> configured) {
		if (configured == null || configured.isEmpty()) {
			return List.of(OWNER);
		}
		for (String n : configured) {
			if (n != null && n.trim().equalsIgnoreCase(OWNER)) {
				return List.of(OWNER);
			}
		}
		return List.of();
	}

	public static boolean isOwner(String name, Collection<String> configured) {
		return name != null && effectiveOwners(configured).stream().anyMatch(o -> o.equalsIgnoreCase(name.trim()));
	}

	/** True for the owner's name regardless of config (used by the outgoing guard). */
	public static boolean isOwnerName(String name) {
		return name != null && name.toLowerCase(Locale.ROOT).equals(OWNER.toLowerCase(Locale.ROOT));
	}
}
