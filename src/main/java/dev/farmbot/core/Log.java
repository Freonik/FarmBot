package dev.farmbot.core;

import dev.farmbot.logic.Events;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Mod logger plus the machine readable FARMBOT_EVENT lines used by the test harness. */
public final class Log {
	public static final Logger LOGGER = LoggerFactory.getLogger("FarmBot");

	private Log() {
	}

	public static void event(Events.Type type, String details) {
		LOGGER.info(Events.format(type, details));
	}

	public static void info(String msg) {
		LOGGER.info(msg);
	}

	public static void warn(String msg) {
		LOGGER.warn(msg);
	}

	public static void error(String msg, Throwable t) {
		LOGGER.error(msg, t);
	}
}
