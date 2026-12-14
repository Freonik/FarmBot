package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class RateLimiterTest {
	@Test
	void enforcesInterval() {
		AtomicLong now = new AtomicLong(10_000);
		RateLimiter r = new RateLimiter(1500, now::get);
		assertTrue(r.tryAcquire());
		assertFalse(r.tryAcquire());
		now.addAndGet(1499);
		assertFalse(r.tryAcquire());
		now.addAndGet(1);
		assertTrue(r.tryAcquire());
		assertFalse(r.tryAcquire());
	}

	@Test
	void firstCallAlwaysAllowedEvenAtTimeZero() {
		RateLimiter r = new RateLimiter(1500, () -> 0L);
		assertTrue(r.tryAcquire());
		assertFalse(r.tryAcquire());
	}
}
