package dev.farmbot.task;

/** Result of one task tick. */
public record TaskStatus(State state, String message) {
	public enum State { RUNNING, DONE, FAILED }

	public static final TaskStatus RUNNING = new TaskStatus(State.RUNNING, "");

	public static TaskStatus done(String msg) {
		return new TaskStatus(State.DONE, msg);
	}

	public static TaskStatus failed(String msg) {
		return new TaskStatus(State.FAILED, msg);
	}
}
