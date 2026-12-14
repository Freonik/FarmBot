package dev.farmbot.smelt;

import dev.farmbot.core.Log;

/**
 * Machine readable smelting events, same format as {@link dev.farmbot.logic.Events}:
 * {@code FARMBOT_EVENT SMELT_<TYPE> <details>}.
 */
public final class SmeltEvents {
	public enum Type { SMELT_FETCHED, SMELT_LOADED, SMELT_WAIT, SMELT_COLLECTED, SMELT_STUCK, SMELT_DONE, SMELT_NO_FURNACE,
		SMELT_FURNACE_PLACED, SMELT_STORED, SMELT_ABORTED }

	private SmeltEvents() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}

	public static void log(Type type, String details) {
		Log.LOGGER.info(format(type, details));
	}
}
