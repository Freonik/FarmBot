package dev.farmbot.logic;

/**
 * A chat line that might contain a command.
 *
 * @param sender sender name ("Server"/"Rcon" for the console)
 * @param body   message text after the sender decoration
 * @param kind   where it came from
 */
public record InboundMessage(String sender, String body, Kind kind) {
	public enum Kind {
		/** public chat from a player */
		PUBLIC,
		/** private message (/msg, /tell, /w) from a player */
		WHISPER,
		/** private message from the server console / rcon ("Server whispers to you: ...") */
		CONSOLE,
		/** public console broadcast ("[Server] ...", /say) - never accepted as a command */
		CONSOLE_PUBLIC
	}
}
