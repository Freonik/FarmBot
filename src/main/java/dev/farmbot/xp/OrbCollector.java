package dev.farmbot.xp;

import dev.farmbot.core.BotContext;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Walks over XP orbs that did not fly to the bot by themselves. Orbs near a player normally move to it
 * on their own; only an orb that is still lying around {@link #STUCK_TICKS} after it was first seen is
 * fetched. Bounded: one small entity query per call, {@link #FETCH_TIMEOUT} ticks per orb, then that orb is
 * ignored for a while.
 */
final class OrbCollector {
	static final int STUCK_TICKS = 40;
	static final int FETCH_TIMEOUT = 100;
	static final int IGNORE_TICKS = 600;
	static final int REPATH_TICKS = 20;
	private static final double MAX_QUERY = 12.0;

	enum Result { RUNNING, DONE }

	private final Map<Integer, Long> firstSeen = new HashMap<>();
	private final Map<Integer, Long> ignored = new HashMap<>();
	private ExperienceOrb current;
	private long since;
	private long lastPath;

	/**
	 * Nearest orb (to the bot) that has been lying for {@link #STUCK_TICKS}, within {@code radius} blocks of
	 * {@code center} and at most {@code maxDy} above/below it; null if none.
	 */
	ExperienceOrb findStuck(BotContext ctx, Vec3 center, double radius, double maxDy) {
		long now = ctx.tick();
		ignored.values().removeIf(until -> until < now);
		LocalPlayer p = ctx.player();
		double cx = center.x - p.getX();
		double cz = center.z - p.getZ();
		double query = Math.min(MAX_QUERY, radius + Math.sqrt(cx * cx + cz * cz) + 1.0);
		List<Entity> found = ctx.level().getEntities(p, p.getBoundingBox().inflate(query, Math.max(3.0, maxDy + 2.0), query),
				e -> e instanceof ExperienceOrb && e.isAlive() && !e.isRemoved());
		Set<Integer> seen = new HashSet<>();
		ExperienceOrb best = null;
		double bestD = Double.MAX_VALUE;
		for (Entity e : found) {
			int id = e.getId();
			seen.add(id);
			Long first = firstSeen.get(id);
			if (first == null) {
				firstSeen.put(id, now);
				continue;
			}
			if (now - first < STUCK_TICKS || ignored.containsKey(id)) {
				continue;
			}
			double dx = e.getX() - center.x;
			double dy = e.getY() - center.y;
			double dz = e.getZ() - center.z;
			if (Math.abs(dy) > maxDy || dx * dx + dy * dy + dz * dz > radius * radius) {
				continue;
			}
			double d = e.distanceToSqr(p);
			if (d < bestD) {
				bestD = d;
				best = (ExperienceOrb) e;
			}
		}
		firstSeen.keySet().retainAll(seen);
		return best;
	}

	/** Starts walking onto the orb. */
	void begin(BotContext ctx, ExperienceOrb orb) {
		current = orb;
		since = ctx.tick();
		lastPath = ctx.tick();
		BaritoneBridge.goTo(orb.blockPosition());
		XpEvents.event(XpEvents.Type.XP_ORB_FETCH, "id=" + orb.getId() + " value=" + orb.getValue() + " at="
				+ orb.blockPosition().getX() + "," + orb.blockPosition().getY() + "," + orb.blockPosition().getZ());
	}

	boolean active() {
		return current != null;
	}

	/** DONE when the orb is gone (picked up or merged) or after {@link #FETCH_TIMEOUT} ticks (then ignored). */
	Result tick(BotContext ctx) {
		ExperienceOrb o = current;
		if (o == null) {
			return Result.DONE;
		}
		if (o.isRemoved() || !o.isAlive()) {
			current = null;
			return Result.DONE;
		}
		long now = ctx.tick();
		if (now - since > FETCH_TIMEOUT) {
			ignored.put(o.getId(), now + IGNORE_TICKS);
			current = null;
			return Result.DONE;
		}
		if (now - lastPath >= REPATH_TICKS && !BaritoneBridge.isPathing()) {
			lastPath = now;
			BaritoneBridge.goTo(o.blockPosition());
		}
		return Result.RUNNING;
	}

	/** Forgets the current orb (the caller stops Baritone). */
	void stop() {
		current = null;
	}

	void reset() {
		current = null;
		firstSeen.clear();
		ignored.clear();
	}
}
