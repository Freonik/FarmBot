package dev.farmbot.task;

/** Result of one task tick. */
public record TaskStatus(State state, String message, boolean noTool) {
	public TaskStatus(State state, String message) {
		this(state, message, false);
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
		return new TaskStatus(State.FAILED, msg, true);
	}
}
