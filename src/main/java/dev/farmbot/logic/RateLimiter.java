package dev.farmbot.logic;

import java.util.function.LongSupplier;

/** Minimal "at most one action per interval" gate with an injectable clock (milliseconds). */
public final class RateLimiter {
	private final LongSupplier clock;
	private long intervalMs;
	private long last = Long.MIN_VALUE;

	public RateLimiter(long intervalMs, LongSupplier clock) {
		this.intervalMs = Math.max(0, intervalMs);
		this.clock = clock;
	}

	public void setInterval(long intervalMs) {
		this.intervalMs = Math.max(0, intervalMs);
	}

	/** Returns true and records the time if an action is allowed now. */
	public boolean tryAcquire() {
		long now = clock.getAsLong();
		if (last != Long.MIN_VALUE && now - last < intervalMs) {
			return false;
		}
		last = now;
		return true;
	}
}
