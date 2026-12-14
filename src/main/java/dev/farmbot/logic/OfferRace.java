package dev.farmbot.logic;

import java.util.EnumMap;
import java.util.Map;

/**
 * Detects a competing request: plugins that accept "the latest request" would otherwise accept a
 * request another player sent right after the owner's. Every recognised offer gets a sequence number;
 * an owner offer is "raced" if any non-owner offer of the same type came after it.
 */
public final class OfferRace {
	private long seq;
	private final Map<OfferMatcher.Type, Long> lastOther = new EnumMap<>(OfferMatcher.Type.class);

	/** Records an offer and returns its sequence number. */
	public synchronized long record(OfferMatcher.Type type, boolean fromOwner) {
		seq++;
		if (!fromOwner) {
			lastOther.put(type, seq);
		}
		return seq;
	}

	public synchronized boolean raced(OfferMatcher.Type type, long ownerSeq) {
		Long other = lastOther.get(type);
		return other != null && other > ownerSeq;
	}

	public synchronized void reset() {
		lastOther.clear();
	}
}
