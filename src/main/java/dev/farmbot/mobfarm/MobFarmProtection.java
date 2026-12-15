package dev.farmbot.mobfarm;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.protect.FarmProtection;
import net.minecraft.client.Minecraft;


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

	/**
	 * While {@code task} runs: its give-up after repeated refusals. The zones themselves come from the config
	 * ({@link dev.farmbot.protect.FarmZones}, always active), not from the task.
	 */
	static void register(BotContext ctx, MobFarmTask task, FarmZone zone) {
		FarmBot b = bot != null ? bot : ctx.bot();
		dev.farmbot.protect.FarmZones.sync(ctx.cfg());
		FarmProtection.setGiveUp(OWNER, msg -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc.player != null && mc.level != null && b.tasks().current() == task) {
				b.tasks().cancel(new BotContext(b, mc, mc.player, mc.level, b.config(), b.chat(), b.tickCount()), msg);
			}
		});
	}

	static void clear() {
		FarmProtection.clearGiveUp(OWNER); // the zones stay (config-scoped)
	}
}
