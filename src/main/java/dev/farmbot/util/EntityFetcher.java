package dev.farmbot.util;

import dev.farmbot.core.BotContext;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Walks onto entities of one kind that lie around near a centre (XP orbs that did not fly to the bot, item
 * drops at a mob farm). Only an entity that is still there {@code stuckTicks} after it was first seen is
 * fetched. Bounded: one small entity query per call, {@code fetchTimeout} ticks per entity, then that entity
 * is ignored for {@code ignoreTicks}. The caller stops Baritone when it is done.
 */
public final class EntityFetcher<T extends Entity> {
	public static final int REPATH_TICKS = 20;
	private static final double MAX_QUERY = 12.0;

	public enum Result { RUNNING, DONE }

	private final Class<T> type;
	private final int stuckTicks;
	private final int fetchTimeout;
	private final int ignoreTicks;
	private final Predicate<T> wanted;
	private final Consumer<T> onBegin;
	private final Map<Integer, Long> firstSeen = new HashMap<>();
	private final Map<Integer, Long> ignored = new HashMap<>();
	private T current;
	private long since;
	private long lastPath;

	/**
	 * @param wanted  extra filter (alive/removed is checked here)
	 * @param onBegin called when a fetch starts (logging)
	 */
	public EntityFetcher(Class<T> type, int stuckTicks, int fetchTimeout, int ignoreTicks, Predicate<T> wanted, Consumer<T> onBegin) {
		this.type = type;
		this.stuckTicks = stuckTicks;
		this.fetchTimeout = fetchTimeout;
		this.ignoreTicks = ignoreTicks;
		this.wanted = wanted;
		this.onBegin = onBegin;
	}

	/**
	 * Nearest entity (to the bot) that has been lying for {@code stuckTicks}, within {@code radius} blocks of
	 * {@code center} and at most {@code maxDy} above/below it; null if none.
	 */
	public T findStuck(BotContext ctx, Vec3 center, double radius, double maxDy) {
		long now = ctx.tick();
		ignored.values().removeIf(until -> until < now);
		LocalPlayer p = ctx.player();
		double cx = center.x - p.getX();
		double cz = center.z - p.getZ();
		double query = Math.min(MAX_QUERY, radius + Math.sqrt(cx * cx + cz * cz) + 1.0);
		List<Entity> found = ctx.level().getEntities(p, p.getBoundingBox().inflate(query, Math.max(3.0, maxDy + 2.0), query),
				e -> type.isInstance(e) && e.isAlive() && !e.isRemoved() && wanted.test(type.cast(e)));
		Set<Integer> seen = new HashSet<>();
		T best = null;
		double bestD = Double.MAX_VALUE;
		for (Entity e : found) {
			int id = e.getId();
			seen.add(id);
			Long first = firstSeen.get(id);
			if (first == null) {
				firstSeen.put(id, now);
				continue;
			}
			if (now - first < stuckTicks || ignored.containsKey(id)) {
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
				best = type.cast(e);
			}
		}
		firstSeen.keySet().retainAll(seen);
		return best;
	}

	/** Starts walking onto the entity. */
	public void begin(BotContext ctx, T target) {
		current = target;
		since = ctx.tick();
		lastPath = ctx.tick();
		BaritoneBridge.goTo(target.blockPosition());
		onBegin.accept(target);
	}

	public boolean active() {
		return current != null;
	}

	public T current() {
		return current;
	}

	/** DONE when the entity is gone (picked up, merged) or after the fetch timeout (then it is ignored for a while). */
	public Result tick(BotContext ctx) {
		T o = current;
		if (o == null) {
			return Result.DONE;
		}
		if (o.isRemoved() || !o.isAlive()) {
			current = null;
			return Result.DONE;
		}
		long now = ctx.tick();
		if (now - since > fetchTimeout) {
			ignored.put(o.getId(), now + ignoreTicks);
			current = null;
			return Result.DONE;
		}
		if (now - lastPath >= REPATH_TICKS && !BaritoneBridge.isPathing()) {
			lastPath = now;
			BaritoneBridge.goTo(o.blockPosition());
		}
		return Result.RUNNING;
	}

	/** Gives up on the current entity now and ignores it for a while (e.g. it is out of bounds). */
	public void skipCurrent(BotContext ctx) {
		if (current != null) {
			ignored.put(current.getId(), ctx.tick() + ignoreTicks);
			current = null;
		}
	}

	/** Forgets the current entity (the caller stops Baritone). */
	public void stop() {
		current = null;
	}

	public void reset() {
		current = null;
		firstSeen.clear();
		ignored.clear();
	}
}
