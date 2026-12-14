package dev.farmbot.util;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalRunAway;
import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.core.Log;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The only class that talks to Baritone. Every call is made on the client thread and is wrapped so a
 * Baritone problem (missing mod, API mismatch, internal exception) is logged and reported as "false"
 * instead of crashing the game.
 */
public final class BaritoneBridge {
	private static Boolean available;
	private static boolean settingsApplied;

	private BaritoneBridge() {
	}

	/** True if the Baritone API is on the classpath and initialises. */
	public static boolean available() {
		if (available == null) {
			try {
				Class.forName("baritone.api.BaritoneAPI");
				BaritoneAPI.getProvider();
				available = true;
			} catch (Throwable t) {
				Log.error("Baritone API not available - movement/mining disabled", t);
				available = false;
			}
		}
		return available;
	}

	private static IBaritone baritone() {
		return BaritoneAPI.getProvider().getPrimaryBaritone();
	}

	private static boolean fail(String what, Throwable t) {
		Log.error("Baritone call failed: " + what, t);
		return false;
	}

	/** Applies FarmBot's Baritone settings once per session (only if {@code baritoneTweaks}). */
	public static void applySettings(FarmBotConfig cfg) {
		if (!available() || !cfg.baritoneTweaks) {
			return;
		}
		try {
			Settings s = BaritoneAPI.getSettings();
			// Never use a tool down to its last uses; Baritone then switches to another tool.
			s.itemSaver.value = true;
			s.itemSaverThreshold.value = cfg.minToolDurability;
			// Let Baritone move tools/throwaway blocks from the main inventory into the hotbar.
			s.allowInventory.value = true;
			// Protect the deposit containers at home.
			List<Block> protect = new ArrayList<>(s.blocksToDisallowBreaking.value);
			for (Block b : List.of(Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.BARREL, Blocks.ENDER_CHEST)) {
				if (!protect.contains(b)) {
					protect.add(b);
				}
			}
			s.blocksToDisallowBreaking.value = protect;
			// Risky movement stays off (these are Baritone's defaults, set explicitly to be sure).
			s.allowParkour.value = false;
			s.allowParkourPlace.value = false;
			if (!settingsApplied) {
				Log.info("Applied FarmBot Baritone settings (itemSaver, allowInventory, protected containers)");
			}
			settingsApplied = true;
		} catch (Throwable t) {
			fail("applySettings", t);
		}
	}

	public static boolean cancelAll() {
		if (!available()) {
			return false;
		}
		try {
			baritone().getPathingBehavior().cancelEverything();
			return true;
		} catch (Throwable t) {
			return fail("cancelEverything", t);
		}
	}

	/** Mines the given blocks without a Baritone-side quantity (FarmBot counts progress itself). */
	public static boolean mine(List<Block> blocks) {
		if (!available() || blocks.isEmpty()) {
			return false;
		}
		try {
			baritone().getMineProcess().mine(0, blocks.toArray(new Block[0]));
			return true;
		} catch (Throwable t) {
			return fail("mine " + blocks, t);
		}
	}

	public static boolean isMining() {
		try {
			return available() && baritone().getMineProcess().isActive();
		} catch (Throwable t) {
			return fail("isMining", t);
		}
	}

	private static boolean goal(Goal g) {
		if (!available()) {
			return false;
		}
		try {
			baritone().getCustomGoalProcess().setGoalAndPath(g);
			return true;
		} catch (Throwable t) {
			return fail("setGoalAndPath " + g, t);
		}
	}

	public static boolean goTo(BlockPos pos) {
		return goal(new GoalBlock(pos));
	}

	public static boolean goNear(BlockPos pos, int range) {
		return goal(new GoalNear(pos, range));
	}

	/** Walks next to a block (e.g. a chest) so it can be used. */
	public static boolean goAdjacent(BlockPos pos) {
		return goal(new GoalGetToBlock(pos));
	}

	public static boolean runAway(double distance, BlockPos... from) {
		if (from.length == 0) {
			return false;
		}
		return goal(new GoalRunAway(distance, from));
	}

	public static boolean isGoalActive() {
		try {
			return available() && baritone().getCustomGoalProcess().isActive();
		} catch (Throwable t) {
			return fail("isGoalActive", t);
		}
	}

	public static boolean isPathing() {
		try {
			return available() && baritone().getPathingBehavior().isPathing();
		} catch (Throwable t) {
			return fail("isPathing", t);
		}
	}

	public static boolean follow(String playerName) {
		if (!available()) {
			return false;
		}
		final String wanted = playerName.toLowerCase(Locale.ROOT);
		try {
			baritone().getFollowProcess().follow(e -> e instanceof Player p
					&& p.getGameProfile().name().toLowerCase(Locale.ROOT).equals(wanted));
			return true;
		} catch (Throwable t) {
			return fail("follow " + playerName, t);
		}
	}
}
