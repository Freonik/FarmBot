package dev.farmbot.xp;

import dev.farmbot.core.Log;

/**
 * Machine-readable XP events, same line format as {@link dev.farmbot.logic.Events}:
 * {@code FARMBOT_EVENT XP_<TYPE> <details>}.
 */
public final class XpEvents {
	public enum Type { XP_STARTED, XP_ORES, XP_REFUSED, XP_LEVEL, XP_REACHED, XP_ORB_FETCH, XP_AT_SPOT, XP_LEFT_SPOT,
		XP_SPOT_SET, XP_SPOT_CLEARED, XP_GUARD }

	private XpEvents() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}

	public static void event(Type type, String details) {
		Log.LOGGER.info(format(type, details));
	}
}
