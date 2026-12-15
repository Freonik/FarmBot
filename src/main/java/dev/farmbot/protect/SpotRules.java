package dev.farmbot.protect;

import dev.farmbot.core.BotContext;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Validation of farm spots (raid spot, mob spot): standing or jumping there must not change any block's state, so
 * a spot on or directly next to farmland, turtle eggs, pressure plates, tripwire or dripleaf is refused.
 */
public final class SpotRules {
	private SpotRules() {
	}

	/** True for block ids whose state the bot would change by standing/jumping on or next to them (pure). */
	public static boolean triggerSensitive(String id) {
		String p = id.startsWith("minecraft:") ? id.substring(10) : id;
		return p.equals("farmland") || p.equals("turtle_egg") || p.endsWith("_pressure_plate") || p.equals("tripwire")
				|| p.equals("tripwire_hook") || p.equals("big_dripleaf") || p.equals("big_dripleaf_stem") || p.equals("small_dripleaf");
	}

	/** The first trigger-sensitive block id among the blocks around a spot, or null (pure). */
	public static String forbidden(List<String> idsAround) {
		for (String id : idsAround) {
			if (triggerSensitive(id)) {
				return id;
			}
		}
		return null;
	}

	/** Ids of the spot block, the blocks below/above it and their direct neighbours (3x3x3 around the feet). */
	public static List<String> around(BotContext ctx, BlockPos spot) {
		List<String> ids = new ArrayList<>();
		for (BlockPos q : BlockPos.betweenClosed(spot.offset(-1, -1, -1), spot.offset(1, 1, 1))) {
			ids.add(dev.farmbot.util.Ids.of(ctx.level().getBlockState(q).getBlock()));
		}
		return ids;
	}

	/** Refusal message for a spot, or null if it is fine. */
	public static String check(BotContext ctx, BlockPos spot) {
		String bad = forbidden(around(ctx, spot));
		return bad == null ? null : "refusing that spot: it is on or next to " + bad.replace("minecraft:", "")
				+ " (standing or jumping there would change it)";
	}
}
