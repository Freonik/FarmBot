package dev.farmbot.chat;

import com.mojang.authlib.GameProfile;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.core.Log;
import dev.farmbot.logic.AcceptGate;
import dev.farmbot.logic.ChatLineParser;
import dev.farmbot.logic.OfferRace;
import dev.farmbot.logic.ChatSanitizer;
import dev.farmbot.logic.ChatTrust;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.InboundMessage;
import dev.farmbot.logic.OutgoingGuard;
import dev.farmbot.logic.OwnerPolicy;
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
 * Chat input/output under the hard privacy lock:
 * <ul>
 *   <li>Commands are accepted only from private messages of the owner ({@link OwnerPolicy#OWNER}): the
 *       vanilla signed {@code /msg} (player chat of type {@code msg_command_incoming}), or - only with
 *       {@code trustUnsignedChat} - plugin whisper lines such as "[Freonik -> ja] ...". Public chat and
 *       every other player are ignored without any reaction (logged as MSG_IGNORED).</li>
 *   <li>Console lines need {@code allowConsole} (tests only).</li>
 *   <li>Everything FarmBot sends goes through {@link OutgoingGuard}: only {@code msg Freonik <text>} and
 *       whitelisted TPA/trade accept commands. FarmBot never sends public chat.</li>
 * </ul>
 * Incoming lines are only queued here and executed on the next client tick; outgoing lines are rate
 * limited (one per {@code chatIntervalMs}, at least 1.5 s).
 */
public final class ChatIO {
	/** A command line that passed the owner/console check. */
	public record PendingCommand(String text, ReplyTarget reply, String sender) {
	}

	private static final int MAX_QUEUE = 24;
	private static final int MAX_INBOUND = 16;

	private final Supplier<FarmBotConfig> config;
	private final RateLimiter limiter;
	/** Complete commands (without '/') waiting to be sent; each was approved by the guard when queued. */
	private final Deque<String> outbox = new ArrayDeque<>();
	private final Queue<PendingCommand> inbound = new ConcurrentLinkedQueue<>();

	public ChatIO(Supplier<FarmBotConfig> config) {
		this.config = config;
		this.limiter = new RateLimiter(FarmBotConfig.MIN_CHAT_INTERVAL_MS, System::currentTimeMillis);
	}

	// ------------------------------------------------------------------ inbound

	/** Fabric CHAT event (player chat, whispers, disguised console chat). */
	public void onChat(Component message, PlayerChatMessage signed, GameProfile sender, ChatType.Bound params) {
		FarmBotConfig cfg = config.get();
		String self = selfName();
		if (sender != null) {
			String name = sender.name();
			if (name == null || name.equalsIgnoreCase(self)) {
				return;
			}
			boolean whisper = params != null && params.chatType().is(ChatType.MSG_COMMAND_INCOMING);
			if (signed == null) {
				ignored("player chat without content", name, message.getString(), cfg);
				return;
			}
			ChatTrust.Source src = signed.signature() != null ? ChatTrust.Source.SIGNED_PLAYER_CHAT : ChatTrust.Source.UNSIGNED_PLAYER_CHAT;
			InboundMessage.Kind kind = whisper ? InboundMessage.Kind.WHISPER : InboundMessage.Kind.PUBLIC;
			if (!ChatTrust.accept(src, kind, cfg.trustUnsignedChat, cfg.allowConsole)) {
				ignored(src == ChatTrust.Source.UNSIGNED_PLAYER_CHAT ? "unsigned chat" : "untrusted chat", name, signed.signedContent(), cfg);
				return;
			}
			accept(name, signed.signedContent(), kind, cfg);
			return;
		}
		InboundMessage parsed = ChatLineParser.parse(message.getString());
		if (parsed == null || parsed.sender().equalsIgnoreCase(self)) {
			return;
		}
		route(parsed, cfg);
	}

	/** Fabric GAME event: system messages (plugin whispers, console, tellraw). */
	public void onGame(Component message, boolean overlay) {
		if (overlay) {
			return;
		}
		FarmBotConfig cfg = config.get();
		String text = message.getString();
		InboundMessage parsed = ChatLineParser.parse(text);
		if (parsed != null) {
			if (!parsed.sender().equalsIgnoreCase(selfName())) {
				route(parsed, cfg);
			}
			return;
		}
		// A bare system message with the prefix (tellraw, plugins) is never a command: console commands
		// are only accepted as a private message from the console ("Server whispers to you: ...").
		if (ChatLineParser.stripPrefix(text, cfg.commandPrefix) != null) {
			Log.event(Events.Type.MSG_IGNORED, "from=system reason=not_a_whisper");
		}
	}

	/** Text-only messages (no verified sender). */
	private void route(InboundMessage parsed, FarmBotConfig cfg) {
		if (parsed.kind() == InboundMessage.Kind.CONSOLE_PUBLIC) {
			ignored("public console message", parsed.sender(), parsed.body(), cfg);
		} else if (parsed.kind() == InboundMessage.Kind.CONSOLE) {
			accept(parsed.sender(), parsed.body(), InboundMessage.Kind.CONSOLE, cfg); // allowConsole checked there
		} else if (ChatTrust.accept(ChatTrust.Source.UNVERIFIED_TEXT, parsed.kind(), cfg.trustUnsignedChat, cfg.allowConsole)) {
			accept(parsed.sender(), parsed.body(), parsed.kind(), cfg);
		} else {
			ignored("unverified text", parsed.sender(), parsed.body(), cfg);
		}
	}

	/** Silently drops a message; only command-looking ones are logged (MSG_IGNORED). Never replies. */
	private static void ignored(String why, String sender, String body, FarmBotConfig cfg) {
		if (body != null && ChatLineParser.stripPrefix(body, cfg.commandPrefix) != null) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + sender + " reason=" + why.replace(' ', '_'));
		}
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
				Log.event(Events.Type.MSG_IGNORED, "from=console reason=allowConsole_off");
				return;
			}
			reply = ReplyTarget.CONSOLE;
		} else if (kind != InboundMessage.Kind.WHISPER) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + sender + " reason=public_chat");
			return;
		} else if (!cfg.isOwner(sender)) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + sender + " reason=not_owner");
			return;
		} else {
			reply = ReplyTarget.owner(OwnerPolicy.OWNER);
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

	/** Sends a reply: whisper to the owner (rate limited, guarded) or local chat. Always logged. */
	public void reply(ReplyTarget target, String text) {
		Log.info("FarmBot reply [" + target.label() + "]: " + text);
		if (target.whisperTo() == null || "off".equals(config.get().ownerMessages)) {
			local(text);
			return;
		}
		whisperOwner(text);
	}

	/** Like {@link #reply} but ignores ownerMessages (used to confirm the msgs setting itself). */
	public void replyAlways(ReplyTarget target, String text) {
		Log.info("FarmBot reply [" + target.label() + "]: " + text);
		if (target.whisperTo() == null) {
			local(text);
			return;
		}
		whisperOwner(text);
	}

	/** Tells the owner (if online and still allowed by the config); always shown locally too. */
	public void notifyOwners(String text) {
		Log.info("FarmBot notice: " + text);
		local(text);
		if (!"all".equals(config.get().ownerMessages)) {
			return;
		}
		ClientPacketListener conn = Minecraft.getInstance().getConnection();
		if (conn == null || !config.get().isOwner(OwnerPolicy.OWNER) || conn.getPlayerInfoIgnoreCase(OwnerPolicy.OWNER) == null) {
			return;
		}
		whisperOwner(text);
	}

	private void whisperOwner(String text) {
		if (!config.get().isOwner(OwnerPolicy.OWNER)) {
			local(text);
			return;
		}
		for (String part : ChatSanitizer.split(text, ChatSanitizer.MAX_PAYLOAD)) {
			enqueue("msg " + OwnerPolicy.OWNER + " " + part);
		}
	}

	private final Deque<AcceptGate.PendingAccept> accepts = new ArrayDeque<>();
	private OfferRace race = new OfferRace();
	private java.util.function.Consumer<AcceptGate.PendingAccept> onAcceptSent = a -> { };

	public void setOfferRace(OfferRace race, java.util.function.Consumer<AcceptGate.PendingAccept> onSent) {
		this.race = race;
		this.onAcceptSent = onSent;
	}

	/**
	 * Queues an accept command taken from a server message (TPA/trade). It is sent ahead of replies as soon
	 * as the rate limit allows, after a final check ({@link AcceptGate}: not older than 10 s, no competing
	 * request since, owner online, guard). Returns false (OUTGOING_BLOCKED logged) if the guard refuses it.
	 */
	public boolean queueAccept(AcceptGate.PendingAccept a) {
		OutgoingGuard.Decision d = OutgoingGuard.checkCommand(a.command());
		if (!d.allowed()) {
			Log.event(Events.Type.OUTGOING_BLOCKED, "command=" + a.command().replace(' ', '_') + " reason=" + d.reason().replace(' ', '_'));
			return false;
		}
		accepts.addLast(a);
		return true;
	}

	/** The tab list has an entry whose profile name is exactly the owner's (so /msg cannot partial-match). */
	public static boolean ownerOnline() {
		ClientPacketListener conn = Minecraft.getInstance().getConnection();
		if (conn == null) {
			return false;
		}
		var info = conn.getPlayerInfo(OwnerPolicy.OWNER);
		return info != null && OwnerPolicy.OWNER.equals(info.getProfile().name());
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

	private void enqueue(String command) {
		OutgoingGuard.Decision d = OutgoingGuard.checkCommand(command);
		if (!d.allowed()) {
			Log.event(Events.Type.OUTGOING_BLOCKED, "reason=" + d.reason().replace(' ', '_'));
			return;
		}
		if (outbox.size() >= MAX_QUEUE) {
			String dropped = outbox.pollLast();
			Log.warn("Chat queue full, dropping: " + dropped);
		}
		outbox.addLast(command);
	}

	/** Sends at most one queued command, respecting the rate limit. Call every client tick. */
	public void tick() {
		limiter.setInterval(Math.max(FarmBotConfig.MIN_CHAT_INTERVAL_MS, config.get().chatIntervalMs));
		ClientPacketListener conn = Minecraft.getInstance().getConnection();
		if (conn == null) {
			return;
		}
		if (!accepts.isEmpty() && sendAccept(conn)) {
			return;
		}
		if (outbox.isEmpty()) {
			return;
		}
		if (!ownerOnline()) {
			// /msg partial-matches names on some servers: never send unless the exact owner is online
			String dropped = outbox.pollFirst();
			Log.info("Owner offline - reply not sent: " + dropped);
			return;
		}
		if (!limiter.tryAcquire()) {
			return;
		}
		String cmd = outbox.pollFirst();
		if (cmd == null) {
			return;
		}
		// Re-check at the last moment: nothing reaches the network without the guard's approval.
		OutgoingGuard.Decision d = OutgoingGuard.checkCommand(cmd);
		if (!d.allowed()) {
			Log.event(Events.Type.OUTGOING_BLOCKED, "reason=" + d.reason().replace(' ', '_'));
			return;
		}
		try {
			conn.sendCommand(cmd);
		} catch (RuntimeException e) {
			Log.error("failed to send command", e);
		}
	}

	/** @return true if the rate-limit slot of this tick was used (or an accept is waiting for it) */
	private boolean sendAccept(ClientPacketListener conn) {
		AcceptGate.PendingAccept a = accepts.peekFirst();
		AcceptGate.Verdict v = AcceptGate.check(a, System.currentTimeMillis(), race, ownerOnline());
		if (v != AcceptGate.Verdict.SEND) {
			accepts.pollFirst();
			Log.event(Events.Type.OUTGOING_BLOCKED, "command=" + a.command().replace(' ', '_') + " reason="
					+ v.name().toLowerCase(java.util.Locale.ROOT).replace("drop_", ""));
			if (v == AcceptGate.Verdict.DROP_RACE) {
				whisperOwner("another " + a.type().name().toLowerCase(java.util.Locale.ROOT) + " request arrived, resend yours");
			}
			return false;
		}
		if (!limiter.tryAcquire()) {
			return true;
		}
		accepts.pollFirst();
		try {
			conn.sendCommand(a.command());
			onAcceptSent.accept(a);
		} catch (RuntimeException e) {
			Log.error("failed to send accept command", e);
		}
		return true;
	}

	public void clear() {
		outbox.clear();
		inbound.clear();
		accepts.clear();
	}

	/** Drops pending outgoing lines only (keeps commands that are waiting to be executed). */
	public void clearOutbound() {
		outbox.clear();
		accepts.clear();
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
