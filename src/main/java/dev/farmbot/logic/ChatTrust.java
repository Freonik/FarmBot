package dev.farmbot.logic;

/**
 * Which incoming chat is allowed to carry an owner's identity.
 *
 * <ul>
 *   <li>Signed player chat (server-named sender + chat signature): trusted.</li>
 *   <li>Unsigned player chat, and plain text that only <em>looks</em> like "&lt;Name&gt; ..." or a whisper
 *       (system / disguised messages - plugins, /nick, chat bridges can fake these): only with
 *       {@code trustUnsignedChat}.</li>
 *   <li>Console lines ("[Server] ...", "[Rcon] ..."): only with {@code allowConsole}.</li>
 * </ul>
 */
public final class ChatTrust {
	public enum Source { SIGNED_PLAYER_CHAT, UNSIGNED_PLAYER_CHAT, UNVERIFIED_TEXT }

	private ChatTrust() {
	}

	public static boolean accept(Source source, InboundMessage.Kind kind, boolean trustUnsignedChat, boolean allowConsole) {
		if (kind == InboundMessage.Kind.CONSOLE_PUBLIC) {
			return false; // public "[Server] ..." lines are never commands
		}
		if (kind == InboundMessage.Kind.CONSOLE) {
			return source == Source.UNVERIFIED_TEXT && allowConsole;
		}
		return switch (source) {
			// (kind is PUBLIC or WHISPER here)
			case SIGNED_PLAYER_CHAT -> true;
			case UNSIGNED_PLAYER_CHAT, UNVERIFIED_TEXT -> trustUnsignedChat;
		};
	}
}
