package dev.farmbot.seed;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;

/**
 * {@code seed <number|clear>} stores the world seed (only in the local config, never sent anywhere);
 * {@code endcities [count]} lists the nearest End Cities computed from it, with a ship mark. The
 * computation runs off the render thread.
 */
public final class SeedCommands {
	public static final int SEARCH_RADIUS = 6000;
	private static final AtomicBoolean BUSY = new AtomicBoolean();
	private static EndCitySeed cached;

	private SeedCommands() {
	}

	/** @return true if the line was a seed command */
	public static boolean handle(BotContext ctx, String line, ReplyTarget reply) {
		String[] w = line.trim().split("\\s+");
		if (w.length == 0) {
			return false;
		}
		String verb = w[0].toLowerCase(Locale.ROOT);
		if (verb.equals("seed")) {
			if (w.length == 1) {
				ctx.chat().reply(reply, ctx.cfg().worldSeed.isEmpty() ? "No seed set (seed <number>)" : "Seed is set (seed clear to remove it)");
			} else if (w[1].equalsIgnoreCase("clear")) {
				ctx.cfg().worldSeed = "";
				ctx.chat().reply(reply, "Seed cleared" + saved(ctx));
			} else {
				try {
					long s = Long.parseLong(w[1]);
					ctx.cfg().worldSeed = Long.toString(s);
					ctx.chat().reply(reply, "Seed saved" + saved(ctx));
				} catch (NumberFormatException e) {
					ctx.chat().reply(reply, "usage: seed <number> (the numeric world seed) | seed clear");
				}
			}
			return true;
		}
		if ((verb.equals("endcities") || verb.equals("endcity")) && w.length > 1 && w[1].equalsIgnoreCase("reset")) {
			int n = ctx.cfg().endCitiesVisited.size();
			ctx.cfg().endCitiesVisited.clear();
			ctx.chat().reply(reply, "Forgot " + n + " visited End Cities" + saved(ctx));
			return true;
		}
		if (verb.equals("endcities") || verb.equals("endcity")) {
			int n = 5;
			if (w.length > 1) {
				try {
					n = Math.max(1, Math.min(10, Integer.parseInt(w[1])));
				} catch (NumberFormatException e) {
					ctx.chat().reply(reply, "usage: endcities [count 1-10]");
					return true;
				}
			}
			Long seed = seed(ctx);
			if (seed == null) {
				ctx.chat().reply(reply, "No seed set (seed <number>)");
				return true;
			}
			boolean inEnd = ctx.dimension().equals("minecraft:the_end");
			double x = inEnd ? ctx.player().getX() : 0, z = inEnd ? ctx.player().getZ() : 0;
			if (!BUSY.compareAndSet(false, true)) {
				ctx.chat().reply(reply, "Still computing the last request...");
				return true;
			}
			ctx.chat().reply(reply, "Computing End Cities near " + (inEnd ? "me" : "0 0 (I am not in the End)") + "...");
			int count = n;
			Thread t = new Thread(() -> {
				String msg;
				try {
					List<EndCitySeed.City> cities = forSeed(seed).nearest(x, z, SEARCH_RADIUS, count, false);
					msg = format(cities, x, z);
				} catch (Throwable e) {
					Log.error("endcities failed", e);
					msg = "End City search failed: " + e;
				} finally {
					BUSY.set(false);
				}
				String m = msg;
				Minecraft.getInstance().execute(() -> ctx.chat().reply(reply, m));
			}, "FarmBot-EndCities");
			t.setDaemon(true);
			t.start();
			return true;
		}
		return false;
	}

	static String format(List<EndCitySeed.City> cities, double x, double z) {
		if (cities.isEmpty()) {
			return "No End City within " + SEARCH_RADIUS + " blocks";
		}
		List<String> parts = new ArrayList<>();
		for (EndCitySeed.City c : cities) {
			parts.add(c.x() + " " + c.y() + " " + c.z() + (c.ship() ? " SHIP" : "") + " (" + (int) Math.sqrt(c.distSq(x, z)) + "m)");
		}
		return "End Cities: " + String.join(", ", parts);
	}

	public static Long seed(BotContext ctx) {
		try {
			return ctx.cfg().worldSeed.isEmpty() ? null : Long.parseLong(ctx.cfg().worldSeed);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	public static synchronized EndCitySeed forSeed(long seed) {
		if (cached == null || cached.seed() != seed) {
			cached = new EndCitySeed(seed);
		}
		return cached;
	}

	private static String saved(BotContext ctx) {
		return ctx.bot().saveConfig() ? "" : " (WARNING: could not save config)";
	}
}
