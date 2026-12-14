package dev.farmbot.logic;

/** Machine readable event lines for the test harness: "FARMBOT_EVENT <TYPE> <details>". */
public final class Events {
	public enum Type { TASK_STARTED, TASK_DONE, TASK_FAILED, ATE, ATTACKED, DIED, DEPOSITED,
		FARMED, BRED, KILLED, TPA_ACCEPTED, TRADE_ACCEPTED, MSG_IGNORED, OUTGOING_BLOCKED, ORE_LAYER, TOOL_LOW, TOOL_RETIRED, CAVE_REGION, ORE_FOUND,
		CRAFT_DONE, CRAFT_FAILED, CRAFT_AUTO_REPLACE }

	private Events() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}
}
