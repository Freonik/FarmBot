package dev.farmbot.social;

import dev.farmbot.chat.ChatIO;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.OfferMatcher;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Accepts TPA and trade requests from the owner only, by running the command behind the message's
 * own "accept" button - and only if the {@link dev.farmbot.logic.OutgoingGuard} allows it. Never sends
 * /tpa itself. The full component tree of every recognised request is logged so the patterns can be
 * adapted to the server's plugins.
 */
public final class OfferHandler {
	/** A request whose buttons may arrive in a following message (e.g. "[Přijmout | Odmítnout]"). */
	private static final int PENDING_TICKS = 60;

	private final Supplier<FarmBotConfig> config;
	private final ChatIO chat;
	private final LongSupplier tick;
	private final TradeSession trade;
	private OfferMatcher.Offer pending;
	private long pendingSince;

	public OfferHandler(Supplier<FarmBotConfig> config, ChatIO chat, LongSupplier tick, TradeSession trade) {
		this.config = config;
		this.chat = chat;
		this.tick = tick;
		this.trade = trade;
	}

	/** Flattens a component into text pieces with their (inherited) click events. */
	static List<OfferMatcher.Part> parts(Component message) {
		List<OfferMatcher.Part> out = new ArrayList<>();
		message.visitUnbounded((FormattedText.StyledContentConsumer<Object>) (style, text) -> {
			ClickEvent click = style.getClickEvent();
			String action = null;
			String value = null;
			if (click instanceof ClickEvent.RunCommand rc) {
				action = "run_command";
				value = rc.command();
			} else if (click instanceof ClickEvent.SuggestCommand sc) {
				action = "suggest_command";
				value = sc.command();
			} else if (click != null) {
				action = String.valueOf(click.action());
			}
			if (!text.isEmpty()) {
				out.add(new OfferMatcher.Part(text, action, value));
			}
			return Optional.empty();
		}, Style.EMPTY);
		return out;
	}

	private static String tree(List<OfferMatcher.Part> parts) {
		StringBuilder b = new StringBuilder();
		for (OfferMatcher.Part p : parts) {
			b.append(" [").append(p.text().replace('\n', ' '));
			if (p.clickAction() != null) {
				b.append(" -> ").append(p.clickAction()).append(':').append(p.clickValue());
			}
			b.append(']');
		}
		return b.toString();
	}

	/** System (game) message hook. Player chat never reaches this method. */
	public void onGame(Component message) {
		FarmBotConfig cfg = config.get();
		String text = message.getString();
		List<OfferMatcher.Part> parts = parts(message);
		OfferMatcher.Offer offer = OfferMatcher.match(text, parts);
		long now = tick.getAsLong();
		if (offer == null) {
			// buttons for a request that arrived in the previous message?
			if (pending != null && now - pendingSince <= PENDING_TICKS) {
				String cmd = OfferMatcher.findAccept(parts);
				if (cmd != null) {
					Log.info("Offer buttons (follow-up message):" + tree(parts));
					OfferMatcher.Offer p = pending;
					pending = null;
					accept(new OfferMatcher.Offer(p.type(), p.sender(), true, cmd), cfg);
				}
			}
			return;
		}
		Log.info("Offer message " + offer.type() + " from " + offer.sender() + ":" + tree(parts));
		if (!offer.fromOwner()) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + offer.sender() + " reason=" + offer.type().name().toLowerCase() + "_not_owner");
			return;
		}
		if (!cfg.isOwner(offer.sender())) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + offer.sender() + " reason=owner_disabled_in_config");
			return;
		}
		if (offer.acceptCommand() == null) {
			pending = offer;
			pendingSince = now;
			Log.info("No accept button found yet for " + offer.type() + " from " + offer.sender());
			return;
		}
		accept(offer, cfg);
	}

	private void accept(OfferMatcher.Offer offer, FarmBotConfig cfg) {
		boolean enabled = offer.type() == OfferMatcher.Type.TPA ? cfg.acceptTpaFromOwner : cfg.acceptTradeFromOwner;
		if (!enabled) {
			Log.info(offer.type() + " from owner not accepted (disabled in config)");
			return;
		}
		if (!chat.sendAcceptCommand(offer.acceptCommand())) {
			return; // OUTGOING_BLOCKED already logged
		}
		if (offer.type() == OfferMatcher.Type.TPA) {
			Log.event(Events.Type.TPA_ACCEPTED, "from=" + offer.sender() + " command=" + offer.acceptCommand().replace(' ', '_'));
		} else {
			Log.event(Events.Type.TRADE_ACCEPTED, "from=" + offer.sender() + " command=" + offer.acceptCommand().replace(' ', '_'));
			trade.onTradeAccepted(tick.getAsLong());
		}
	}

	public void reset() {
		pending = null;
	}
}
