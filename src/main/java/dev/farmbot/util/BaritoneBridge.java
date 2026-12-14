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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The only class that talks to Baritone. Every call is made on the client thread and is wrapped so a
 * Baritone problem (missing mod, API mismatch, internal exception) is logged and reported as "false"
 * instead of crashing the game.
 */
public final class BaritoneBridge {
	private static Boolean available;
	private static boolean settingsApplied;
	private static int appliedThreshold = -1;

	private BaritoneBridge() {
	}

	static final String WRONG_JAR = "Baritone is missing or the wrong jar is installed: FarmBot needs the readable-API build"
			+ " baritone-api-fabric-26.4-SNAPSHOT.jar (the 'standalone' jar has an obfuscated API)";

	/** True if the Baritone API is on the classpath, has the expected (non-obfuscated) API and initialises. */
	public static boolean available() {
		if (available == null) {
			try {
				Class.forName("baritone.api.BaritoneAPI");
				BaritoneAPI.getProvider().getPrimaryBaritone();
				BaritoneAPI.getSettings();
				available = true;
			} catch (LinkageError e) {
				disable(e);
			} catch (Throwable t) {
				Log.error("Baritone API not available - movement/mining disabled", t);
				available = false;
			}
		}
		return available;
	}

	/** Called for an API mismatch (NoSuchMethodError, ...): Baritone is unusable for this session. */
	private static void disable(LinkageError e) {
		boolean first = available == null || available;
		available = false;
		if (first) {
			Log.error(WRONG_JAR + " - movement/mining disabled", e);
			try {
				net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
				if (mc.player != null) {
					mc.gui.chatListener().handleSystemMessage(
							net.minecraft.network.chat.Component.literal("[FarmBot] " + WRONG_JAR), false);
				}
			} catch (RuntimeException ignored) {
				// the log line above is the important part
			}
		}
	}

	private static IBaritone baritone() {
		return BaritoneAPI.getProvider().getPrimaryBaritone();
	}

	private static boolean fail(String what, Throwable t) {
		if (t instanceof LinkageError le) {
			disable(le);
			return false;
		}
		Log.error("Baritone call failed: " + what, t);
		return false;
	}

	/** Original values of every Baritone setting FarmBot changed (restored by {@link #restoreSettings}). */
	private static final Map<Settings.Setting<?>, Object> saved = new LinkedHashMap<>();

	private static <T> void set(Settings.Setting<T> setting, T value) {
		if (!saved.containsKey(setting)) {
			saved.put(setting, setting.value);
		}
		setting.value = value;
	}

	@SuppressWarnings("unchecked")
	private static <T> void restore(Settings.Setting<T> setting) {
		if (saved.containsKey(setting)) {
			setting.value = (T) saved.remove(setting);
		}
	}

	/** Every container block (all ChestBlock subclasses incl. copper chests, barrels, ender chests, shulker boxes). */
	public static boolean isProtectedContainer(Block b) {
		return b instanceof ChestBlock || b instanceof BarrelBlock || b instanceof EnderChestBlock || b instanceof ShulkerBoxBlock;
	}

	/**
	 * Applies FarmBot's Baritone settings (only if {@code baritoneTweaks}); turning the option off
	 * restores Baritone's original values. Safe to call repeatedly.
	 */
	public static void applySettings(FarmBotConfig cfg) {
		if (!available()) {
			return;
		}
		if (!cfg.baritoneTweaks) {
			restoreSettings();
			return;
		}
		if (settingsApplied && appliedThreshold == cfg.minToolDurability) {
			return; // already active
		}
		try {
			Settings s = BaritoneAPI.getSettings();
			appliedThreshold = cfg.minToolDurability;
			// Never use a tool down to its last uses; Baritone then switches to another tool.
			set(s.itemSaver, true);
			set(s.itemSaverThreshold, cfg.minToolDurability);
			// Let Baritone move tools/throwaway blocks from the main inventory into the hotbar.
			set(s.allowInventory, true);
			// Never break containers (the deposit chests at home).
			List<Block> protect = new ArrayList<>(s.blocksToDisallowBreaking.value);
			for (Block b : BuiltInRegistries.BLOCK) {
				if (isProtectedContainer(b) && !protect.contains(b)) {
					protect.add(b);
				}
			}
			set(s.blocksToDisallowBreaking, protect);
			// Risky movement stays off (Baritone's defaults, set explicitly to be sure).
			set(s.allowParkour, false);
			set(s.allowParkourPlace, false);
			if (!settingsApplied) {
				Log.info("Applied FarmBot Baritone settings (itemSaver, allowInventory, protected containers, no parkour)");
			}
			settingsApplied = true;
		} catch (Throwable t) {
			fail("applySettings", t);
		}
	}

	/** Puts every Baritone setting FarmBot changed back to its original value. */
	public static void restoreSettings() {
		if (saved.isEmpty() || !available()) {
			return;
		}
		try {
			for (Settings.Setting<?> setting : new ArrayList<>(saved.keySet())) {
				restore(setting);
			}
			if (settingsApplied) {
				Log.info("Restored original Baritone settings");
			}
			settingsApplied = false;
		} catch (Throwable t) {
			fail("restoreSettings", t);
		}
	}

	/**
	 * Home protection: while {@code allow} is false Baritone may not break blocks (movement only).
	 * {@code true} restores the previous value.
	 */
	public static void setBreakingAllowed(boolean allow) {
		if (!available()) {
			return;
		}
		try {
			Settings s = BaritoneAPI.getSettings();
			if (allow) {
				restore(s.allowBreak);
			} else if (!saved.containsKey(s.allowBreak) || s.allowBreak.value) {
				set(s.allowBreak, false);
			}
		} catch (Throwable t) {
			fail("setBreakingAllowed", t);
		}
	}

	public static boolean breakingAllowed() {
		try {
			return !available() || BaritoneAPI.getSettings().allowBreak.value;
		} catch (Throwable t) {
			return true;
		}
	}

	/** Items Baritone uses to pillar/bridge (cobblestone, dirt, netherrack, ...). */
	public static Set<Item> throwawayItems() {
		try {
			if (available()) {
				return new HashSet<>(BaritoneAPI.getSettings().acceptableThrowawayItems.value);
			}
		} catch (Throwable t) {
			fail("throwawayItems", t);
		}
		return Set.of();
	}

	/** Hard stop: cancels all processes and the path currently being executed or calculated. */
	public static boolean forceStop() {
		if (!available()) {
			return false;
		}
		try {
			baritone().getPathingBehavior().forceCancel();
			return true;
		} catch (Throwable t) {
			return fail("forceCancel", t);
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
