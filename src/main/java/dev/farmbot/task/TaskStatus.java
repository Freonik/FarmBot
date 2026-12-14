package dev.farmbot.task;

/**
 * Result of one task tick.
 *
 * @param neededTool for a no-tool failure: the tool class that is missing ("pickaxe", "shears" = shears
 *                   or sword), or null
 * @param neededTier minimum tier ({@link dev.farmbot.logic.ItemRanks} TIER_*) of {@code neededTool}, 0 = any
 */
public record TaskStatus(State state, String message, boolean noTool, String neededTool, int neededTier) {
	public TaskStatus(State state, String message) {
		this(state, message, false, null, 0);
	}

	public enum State { RUNNING, DONE, FAILED }

	public static final TaskStatus RUNNING = new TaskStatus(State.RUNNING, "");

	public static TaskStatus done(String msg) {
		return new TaskStatus(State.DONE, msg);
	}

	public static TaskStatus failed(String msg) {
		return new TaskStatus(State.FAILED, msg);
	}

	/** Failure because no usable (non-retired) tool is left: the bot then goes home and waits. */
	public static TaskStatus failedNoTool(String msg) {
		return new TaskStatus(State.FAILED, msg, true, null, 0);
	}

	/** No-tool failure that names the missing tool, so it can be crafted (craft.autoReplace). */
	public static TaskStatus failedNoTool(String msg, String tool, int tier) {
		return new TaskStatus(State.FAILED, msg, true, tool, tier);
	}
}
