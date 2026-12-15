package dev.farmbot.mobfarm;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.protect.FarmProtection;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;

/**
 * The mob farm's zone in the shared farm protection ({@link FarmProtection}, owner {@code mobfarm}): the spot box
 * and (if set) the chest box of {@link FarmZone}. The shared system's hard guard (MultiPlayerGameMode mixin)
 * cancels every block break, block placement or block use (except opening a chest/barrel without sneaking) in
 * the zone and every non-food item use near it, logs {@code MOBFARM_PROTECT_BLOCKED}, stops Baritone, stops a
 * break in progress, and after {@link FarmProtection#MAX_BLOCKS} refusals within a minute cancels the run.
 */
public final class MobFarmProtection {
	static final int MAX_BLOCKS = FarmProtection.MAX_BLOCKS;
	static final String OWNER = "mobfarm";

	private static FarmBot bot;

	private MobFarmProtection() {
	}

	/** Remembers the bot (for cancelling the run after repeated refusals). */
	public static void ensureRegistered(FarmBot b) {
		bot = b;
	}

	/** Registers the zone of {@code task} while it is the current task. */
	static void register(BotContext ctx, MobFarmTask task, FarmZone zone) {
		FarmBot b = bot != null ? bot : ctx.bot();
		List<dev.farmbot.protect.FarmZone> zones = new ArrayList<>();
		zones.add(new dev.farmbot.protect.FarmZone(OWNER, "spot", zone.dimension(), zone.sx(), zone.sy(), zone.sz(), zone.radius(),
				zone.height()));
		if (zone.hasChest()) {
			zones.add(new dev.farmbot.protect.FarmZone(OWNER, "chest", zone.dimension(), zone.cx(), zone.cy(), zone.cz(), zone.radius(),
					zone.height()));
		}
		FarmProtection.register(OWNER, zones, () -> b.tasks().current() == task, msg -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc.player != null && mc.level != null && b.tasks().current() == task) {
				b.tasks().cancel(new BotContext(b, mc, mc.player, mc.level, b.config(), b.chat(), b.tickCount()), msg);
			}
		});
	}

	static void clear() {
		FarmProtection.clear(OWNER);
	}
}
