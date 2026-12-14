package dev.farmbot.chat;

import com.mojang.authlib.GameProfile;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.core.Log;
import dev.farmbot.logic.ChatLineParser;
import dev.farmbot.logic.ChatSanitizer;
import dev.farmbot.logic.ChatTrust;
import dev.farmbot.logic.InboundMessage;
import dev.farmbot.logic.RateLimiter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * Chat input/output. Incoming lines are only queued here (they are executed on the next client tick);
 * outgoing chat is rate limited (one line per {@code chatIntervalMs}, at least 1.5 s) and sanitised.
 */
public final class ChatIO {
	/** A command line that passed the owner/console check. */
	public record PendingCommand(String text, ReplyTarget reply, String sender) {
	}

	private static final int MAX_QUEUE = 24;
	private static final int MAX_INBOUND = 16;

	private final Supplier<FarmBotConfig> config;
	private final RateLimiter limiter;
	private final Deque<String[]> outbox = new ArrayDeque<>(); // {whisperTo or null, text}
	private final Queue<PendingCommand> inbound = new ConcurrentLinkedQueue<>();

	public ChatIO(Supplier<FarmBotConfig> config) {
		this.config = config;
		this.limiter = new RateLimiter(FarmBotConfig.MIN_CHAT_INTERVAL_MS, System::currentTimeMillis);
	}

	// ------------------------------------------------------------------ inbound

	/**
	 * Fabric CHAT event. Trusted identity only comes from player chat packets: the server names the
	 * sender ({@code sender != null}) and, by default, the message must carry a chat signature.
	 * Messages without a verified sender (disguised chat: console {@code /say}, {@code /tell} from the
	 * console) are only accepted as console input when {@code allowConsole} is on.
	 */
	public void onChat(Component message, PlayerChatMessage signed, GameProfile sender, ChatType.Bound params) {
		FarmBotConfig cfg = config.get();
		String self = selfName();
		if (sender != null) {
			String name = sender.name();
			if (name == null || name.equalsIgnoreCase(self)) {
				return;
			}
			ChatTrust.Source src = signed != null && signed.signature() != null
					? ChatTrust.Source.SIGNED_PLAYER_CHAT : ChatTrust.Source.UNSIGNED_PLAYER_CHAT;
			boolean whisperType = params != null && params.chatType().is(ChatType.MSG_COMMAND_INCOMING);
			InboundMessage.Kind k = whisperType ? InboundMessage.Kind.WHISPER : InboundMessage.Kind.PUBLIC;
			if (signed == null || !ChatTrust.accept(src, k, cfg.trustUnsignedChat, cfg.allowConsole)) {
				if (looksLikeCommand(message.getString(), cfg)) {
					Log.info("Ignoring unsigned chat from " + name + " (set trustUnsignedChat=true to accept)");
				}
				return;
			}
			accept(name, signed.signedContent(), k, cfg);
			return;
		}
		InboundMessage parsed = ChatLineParser.parse(message.getString());
		if (parsed == null || parsed.sender().equalsIgnoreCase(self)) {
			return;
		}
		if (parsed.kind() == InboundMessage.Kind.CONSOLE || ChatTrust.accept(ChatTrust.Source.UNVERIFIED_TEXT,
				parsed.kind(), cfg.trustUnsignedChat, cfg.allowConsole)) {
			// console lines are checked against allowConsole in accept()
			accept(parsed.sender(), parsed.body(), parsed.kind(), cfg);
		} else if (looksLikeCommand(parsed.body(), cfg)) {
			Log.info("Ignoring unverified chat line claiming to be from " + parsed.sender()
					+ " (set trustUnsignedChat=true to accept)");
		}
	}

	/**
	 * Fabric GAME event: system messages. Player identities in system text can be faked by plugins,
	 * nicknames or chat bridges, so they are only trusted with {@code trustUnsignedChat}; console-style
	 * lines need {@code allowConsole}.
	 */
	public void onGame(Component message, boolean overlay) {
		if (overlay) {
			return;
		}
		FarmBotConfig cfg = config.get();
		String text = message.getString();
		InboundMessage parsed = ChatLineParser.parse(text);
		if (parsed != null) {
			if (parsed.sender().equalsIgnoreCase(selfName())) {
				return;
			}
			if (parsed.kind() == InboundMessage.Kind.CONSOLE || ChatTrust.accept(ChatTrust.Source.UNVERIFIED_TEXT,
					parsed.kind(), cfg.trustUnsignedChat, cfg.allowConsole)) {
				accept(parsed.sender(), parsed.body(), parsed.kind(), cfg);
			} else if (looksLikeCommand(parsed.body(), cfg)) {
				Log.info("Ignoring system message claiming to be from " + parsed.sender()
						+ " (set trustUnsignedChat=true to accept)");
			}
			return;
		}
		// A bare system message that starts with the prefix counts as console input.
		if (ChatLineParser.stripPrefix(text, cfg.commandPrefix) != null) {
			accept("Server", text, InboundMessage.Kind.CONSOLE, cfg);
		}
	}

	private static boolean looksLikeCommand(String text, FarmBotConfig cfg) {
		return text != null && text.toLowerCase(java.util.Locale.ROOT).contains(cfg.commandPrefix.toLowerCase(java.util.Locale.ROOT));
	}

	private void accept(String sender, String body, InboundMessage.Kind kind, FarmBotConfig cfg) {
		if (body == null) {
			return;
		}
		String rest = ChatLineParser.stripPrefix(body, cfg.commandPrefix);
		if (rest == null) {
			return;
		}
		ReplyTarget reply;
		if (kind == InboundMessage.Kind.CONSOLE) {
			if (!cfg.allowConsole) {
				Log.info("Ignoring console command (allowConsole=false): " + rest);
				return;
			}
			reply = ReplyTarget.CONSOLE;
		} else if (cfg.isOwner(sender)) {
			reply = ReplyTarget.owner(sender);
		} else {
			Log.info("Ignoring command from non-owner " + sender + ": " + rest);
			return;
		}
		if (inbound.size() >= MAX_INBOUND) {
			Log.warn("Dropping command from " + sender + " (too many queued)");
			return;
		}
		inbound.add(new PendingCommand(rest, reply, sender));
	}

	public PendingCommand pollCommand() {
		return inbound.poll();
	}

	// ------------------------------------------------------------------ outbound

	/** Sends a reply: whisper to the owner (rate limited) or local chat (immediate). Always logged. */
	public void reply(ReplyTarget target, String text) {
		Log.info("FarmBot reply [" + target.label() + "]: " + text);
		if (target.whisperTo() == null) {
			local(text);
			return;
		}
		for (String part : ChatSanitizer.split(text, ChatSanitizer.MAX_PAYLOAD)) {
			enqueue(target.whisperTo(), part);
		}
	}

	/** Sends a notice to every configured owner that is online; local chat if none is. */
	public void notifyOwners(String text) {
		Log.info("FarmBot notice: " + text);
		local(text);
		Minecraft mc = Minecraft.getInstance();
		ClientPacketListener conn = mc.getConnection();
		if (conn == null) {
			return;
		}
		for (String owner : config.get().owners) {
			if (owner.equalsIgnoreCase(selfName()) || conn.getPlayerInfoIgnoreCase(owner) == null) {
				continue;
			}
			for (String part : ChatSanitizer.split(text, ChatSanitizer.MAX_PAYLOAD)) {
				enqueue(owner, part);
			}
		}
	}

	/** Shows a message in the bot's own chat window only (never sent to the server). */
	public void local(String text) {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc.player != null) {
				mc.gui.chatListener().handleSystemMessage(Component.literal("[FarmBot] " + text), false);
			}
		} catch (RuntimeException e) {
			Log.error("cannot show local chat message", e);
		}
	}

	private void enqueue(String to, String text) {
		if (outbox.size() >= MAX_QUEUE) {
			String[] dropped = outbox.pollFirst();
			Log.warn("Chat queue full, dropping: " + (dropped == null ? "" : dropped[1]));
		}
		outbox.addLast(new String[] {to, text});
	}

	/** Sends at most one queued line, respecting the rate limit. Call every client tick. */
	public void tick() {
		limiter.setInterval(Math.max(FarmBotConfig.MIN_CHAT_INTERVAL_MS, config.get().chatIntervalMs));
		if (outbox.isEmpty()) {
			return;
		}
		ClientPacketListener conn = Minecraft.getInstance().getConnection();
		if (conn == null) {
			return;
		}
		if (!limiter.tryAcquire()) {
			return;
		}
		String[] msg = outbox.pollFirst();
		if (msg == null) {
			return;
		}
		try {
			String body = ChatSanitizer.sanitize(msg[1]);
			if (body.isEmpty()) {
				return;
			}
			if (msg[0] == null) {
				conn.sendChat(body);
			} else {
				conn.sendCommand(config.get().whisperCommand + " " + msg[0] + " " + body);
			}
		} catch (RuntimeException e) {
			Log.error("failed to send chat message", e);
		}
	}

	public void clear() {
		outbox.clear();
		inbound.clear();
	}

	/** Drops pending outgoing lines only (keeps commands that are waiting to be executed). */
	public void clearOutbound() {
		outbox.clear();
	}

	public int queued() {
		return outbox.size();
	}

	static String selfName() {
		Minecraft mc = Minecraft.getInstance();
		try {
			if (mc.player != null) {
				return mc.player.getGameProfile().name();
			}
			return mc.getUser().getName();
		} catch (RuntimeException e) {
			return "";
		}
	}
}
