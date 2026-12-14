package dev.farmbot.logic;

/** Last check before an accept command is sent (pure; called from ChatIO.tick). */
public final class AcceptGate {
	public static final long MAX_AGE_MS = 10_000;

	public enum Verdict { SEND, DROP_STALE, DROP_RACE, DROP_OWNER_OFFLINE, DROP_GUARD }

	/** An accept waiting to be sent. */
	public record PendingAccept(OfferMatcher.Type type, String command, long offerSeq, long queuedAtMs) {
	}

	private AcceptGate() {
	}

	/**
	 * @param ownerOnline the tab list has an entry whose profile name is exactly the owner's
	 */
	public static Verdict check(PendingAccept a, long nowMs, OfferRace race, boolean ownerOnline) {
		if (nowMs - a.queuedAtMs() > MAX_AGE_MS) {
			return Verdict.DROP_STALE;
		}
		if (race.raced(a.type(), a.offerSeq())) {
			return Verdict.DROP_RACE;
		}
		if (!ownerOnline) {
			return Verdict.DROP_OWNER_OFFLINE;
		}
		if (!OutgoingGuard.checkCommand(a.command()).allowed()) {
			return Verdict.DROP_GUARD;
		}
		return Verdict.SEND;
	}
}
