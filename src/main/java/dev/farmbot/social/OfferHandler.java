package dev.farmbot.social;

import dev.farmbot.chat.ChatIO;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.AcceptGate;
import dev.farmbot.logic.OfferMatcher;
import dev.farmbot.logic.OfferRace;
import dev.farmbot.logic.OutgoingGuard;
import dev.farmbot.logic.OwnerPolicy;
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
	private long pendingSeq;
	private final OfferRace race = new OfferRace();

	public OfferHandler(Supplier<FarmBotConfig> config, ChatIO chat, LongSupplier tick, TradeSession trade) {
		this.config = config;
		this.chat = chat;
		this.tick = tick;
		this.trade = trade;
		chat.setOfferRace(race, this::onSent);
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
			// buttons for the owner's request that arrived in the previous message? A follow-up accept must
			// name the owner, or be a bare accept (rewritten to the named form, race-checked); never a
			// command naming someone else or carrying only a token.
			if (pending != null && now - pendingSince <= PENDING_TICKS) {
				String cmd = OfferMatcher.findFollowUpAccept(pending.type(), parts, cfg.namedAccept);
				if (cmd == null && parts.stream().anyMatch(OfferMatcher.Part::runsCommand)) {
					Log.info("Possible offer buttons (follow-up message, not used):" + tree(parts));
				}
				if (cmd != null) {
					Log.info("Offer buttons (follow-up message):" + tree(parts));
					OfferMatcher.Offer p = pending;
					pending = null;
					queue(new OfferMatcher.Offer(p.type(), p.sender(), true, cmd), pendingSeq, cfg);
				}
			}
			return;
		}
		long seq = race.record(offer.type(), offer.fromOwner());
		pending = null; // any new request invalidates waiting follow-up buttons
		Log.info("Offer message " + offer.type() + " from " + offer.sender() + ":" + tree(parts));
		if (!offer.fromOwner()) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + offer.sender() + " reason=" + offer.type().name().toLowerCase() + "_not_owner");
			return;
		}
		if (!cfg.isOwner(offer.sender())) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + offer.sender() + " reason=owner_disabled_in_config");
			return;
		}
		if (!ChatIO.ownerOnline()) {
			Log.event(Events.Type.MSG_IGNORED, "from=" + offer.sender() + " reason=owner_not_in_tab_list");
			return;
		}
		if (offer.acceptCommand() == null) {
			// the line exactly matched a known plugin format (OfferMatcher only has anchored formats)
			pending = offer;
			pendingSince = now;
			pendingSeq = seq;
			Log.info("No accept button found yet for " + offer.type() + " from " + offer.sender());
			return;
		}
		queue(offer, seq, cfg);
	}

	private void queue(OfferMatcher.Offer offer, long seq, FarmBotConfig cfg) {
		boolean enabled = offer.type() == OfferMatcher.Type.TPA ? cfg.acceptTpaFromOwner : cfg.acceptTradeFromOwner;
		if (!enabled) {
			Log.info(offer.type() + " from owner not accepted (disabled in config)");
			return;
		}
		String cmd = cfg.namedAccept ? OutgoingGuard.withOwnerName(offer.acceptCommand()) : offer.acceptCommand();
		chat.queueAccept(new AcceptGate.PendingAccept(offer.type(), cmd, seq, System.currentTimeMillis()));
	}

	/** Called by ChatIO when an accept command was actually sent. */
	void onSent(AcceptGate.PendingAccept a) {
		if (a.type() == OfferMatcher.Type.TPA) {
			Log.event(Events.Type.TPA_ACCEPTED, "from=" + OwnerPolicy.OWNER + " command=" + a.command().replace(' ', '_'));
		} else {
			Log.event(Events.Type.TRADE_ACCEPTED, "from=" + OwnerPolicy.OWNER + " command=" + a.command().replace(' ', '_'));
			trade.onTradeAccepted(tick.getAsLong());
		}
	}

	public void reset() {
		pending = null;
		race.reset();
	}
}
