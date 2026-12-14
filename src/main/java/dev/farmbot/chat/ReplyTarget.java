package dev.farmbot.chat;

/**
 * Where replies to a command go.
 *
 * @param whisperTo player to /msg, or null for local-only output
 * @param label     short description for logs ("owner Steve", "console", "local")
 */
public record ReplyTarget(String whisperTo, String label) {
	public static final ReplyTarget LOCAL = new ReplyTarget(null, "local");
	public static final ReplyTarget CONSOLE = new ReplyTarget(null, "console");

	public static ReplyTarget owner(String name) {
		return new ReplyTarget(name, "owner " + name);
	}
}
