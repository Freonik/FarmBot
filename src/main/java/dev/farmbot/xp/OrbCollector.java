package dev.farmbot.xp;

import dev.farmbot.core.BotContext;
import dev.farmbot.util.EntityFetcher;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.phys.Vec3;

/**
 * Walks over XP orbs that did not fly to the bot by themselves. Orbs near a player normally move to it
 * on their own; only an orb that is still lying around {@link #STUCK_TICKS} after it was first seen is
 * fetched. Bounded: one small entity query per call, {@link #FETCH_TIMEOUT} ticks per orb, then that orb is
 * ignored for a while. (A thin wrapper around the shared {@link EntityFetcher}.)
 */
final class OrbCollector {
	static final int STUCK_TICKS = 40;
	static final int FETCH_TIMEOUT = 100;
	static final int IGNORE_TICKS = 600;
	static final int REPATH_TICKS = EntityFetcher.REPATH_TICKS;

	enum Result { RUNNING, DONE }

	private final EntityFetcher<ExperienceOrb> fetcher = new EntityFetcher<>(ExperienceOrb.class, STUCK_TICKS, FETCH_TIMEOUT,
			IGNORE_TICKS, o -> true, orb -> XpEvents.event(XpEvents.Type.XP_ORB_FETCH, "id=" + orb.getId() + " value=" + orb.getValue()
					+ " at=" + orb.blockPosition().getX() + "," + orb.blockPosition().getY() + "," + orb.blockPosition().getZ()));

	/**
	 * Nearest orb (to the bot) that has been lying for {@link #STUCK_TICKS}, within {@code radius} blocks of
	 * {@code center} and at most {@code maxDy} above/below it; null if none.
	 */
	ExperienceOrb findStuck(BotContext ctx, Vec3 center, double radius, double maxDy) {
		return fetcher.findStuck(ctx, center, radius, maxDy);
	}

	/** Starts walking onto the orb. */
	void begin(BotContext ctx, ExperienceOrb orb) {
		fetcher.begin(ctx, orb);
	}

	boolean active() {
		return fetcher.active();
	}

	/** DONE when the orb is gone (picked up or merged) or after {@link #FETCH_TIMEOUT} ticks (then ignored). */
	Result tick(BotContext ctx) {
		return fetcher.tick(ctx) == EntityFetcher.Result.DONE ? Result.DONE : Result.RUNNING;
	}

	/** Forgets the current orb (the caller stops Baritone). */
	void stop() {
		fetcher.stop();
	}

	void reset() {
		fetcher.reset();
	}
}
