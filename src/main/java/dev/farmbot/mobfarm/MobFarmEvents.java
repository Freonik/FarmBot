package dev.farmbot.mobfarm;

import dev.farmbot.core.Log;

/**
 * Machine-readable mob-farm events, same line format as {@link dev.farmbot.logic.Events}:
 * {@code FARMBOT_EVENT MOBFARM_<TYPE> <details>}.
 */
public final class MobFarmEvents {
	public enum Type { MOBFARM_STARTED, MOBFARM_REFUSED, MOBFARM_AT_SPOT, MOBFARM_KILL, MOBFARM_PICKUP, MOBFARM_DEPOSIT,
		MOBFARM_DONE, MOBFARM_SPOT_SET, MOBFARM_CHEST_SET, MOBFARM_PROTECT_BLOCKED }

	private MobFarmEvents() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}

	public static void event(Type type, String details) {
		Log.LOGGER.info(format(type, details));
	}
}
