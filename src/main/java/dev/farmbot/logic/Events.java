package dev.farmbot.logic;

/** Machine readable event lines for the test harness: "FARMBOT_EVENT <TYPE> <details>". */
public final class Events {
	public enum Type { TASK_STARTED, TASK_DONE, TASK_FAILED, ATE, ATTACKED, DIED, DEPOSITED }

	private Events() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}
}
