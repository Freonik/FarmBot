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
import net.minecraft.world.level.block.Blocks;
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

	/**
	 * Blocks FarmBot's Baritone may never break: every container ({@link #isProtectedContainer}) plus trial
	 * spawners and vaults (one block class each; "ominous" is a block state, so it is covered too).
	 */
	public static boolean isProtectedBlock(Block b) {
		return isProtectedContainer(b) || b instanceof net.minecraft.world.level.block.TrialSpawnerBlock
				|| b instanceof net.minecraft.world.level.block.VaultBlock
				// the End City ship's dragon head: taken on purpose, never mined away while walking past it
				|| b == net.minecraft.world.level.block.Blocks.DRAGON_HEAD || b == net.minecraft.world.level.block.Blocks.DRAGON_WALL_HEAD;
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
			// cheap blocks Baritone may build with (pillars, bridges): vanilla list + what the End / deep caves give
			java.util.List<net.minecraft.world.item.Item> throwaway = new ArrayList<>(s.acceptableThrowawayItems.value);
			for (var it : java.util.List.of(net.minecraft.world.item.Items.END_STONE, net.minecraft.world.item.Items.COBBLED_DEEPSLATE,
					net.minecraft.world.item.Items.BLACKSTONE, net.minecraft.world.item.Items.ANDESITE, net.minecraft.world.item.Items.DIORITE,
					net.minecraft.world.item.Items.GRANITE, net.minecraft.world.item.Items.TUFF)) {
				if (!throwaway.contains(it)) {
					throwaway.add(it);
				}
			}
			set(s.acceptableThrowawayItems, throwaway);
			appliedThreshold = cfg.minToolDurability;
			// Never use a tool down to its last uses; Baritone then switches to another tool.
			set(s.itemSaver, true);
			set(s.itemSaverThreshold, cfg.minToolDurability);
			// Let Baritone move tools/throwaway blocks from the main inventory into the hotbar.
			set(s.allowInventory, true);
			// Never break containers (the deposit chests at home), trial spawners or vaults.
			List<Block> protect = new ArrayList<>(s.blocksToDisallowBreaking.value);
			for (Block b : BuiltInRegistries.BLOCK) {
				if (isProtectedBlock(b) && !protect.contains(b)) {
					protect.add(b);
				}
			}
			set(s.blocksToDisallowBreaking, protect);
			// Swim instead of walking along river/lake bottoms; keep sprinting.
			set(s.allowSwimming, true);
			set(s.allowSprint, true);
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

	private static List<Block> areaBlocks;
	private static java.util.Set<Block> areaExcept;

	/** Farmland, crops, fences and fence gates (what a field or pen is made of). */
	private static List<Block> areaBlocks() {
		if (areaBlocks == null) {
			List<Block> l = new ArrayList<>();
			for (Block b : BuiltInRegistries.BLOCK) {
				if (b == Blocks.FARMLAND || b instanceof net.minecraft.world.level.block.CropBlock
						|| b instanceof net.minecraft.world.level.block.FenceBlock || b instanceof net.minecraft.world.level.block.FenceGateBlock) {
					l.add(b);
				}
			}
			areaBlocks = l;
		}
		return areaBlocks;
	}

	/**
	 * Mining inside a field/pen: Baritone may break blocks, but never farmland, crops, fences or gates
	 * unless they are the task's own targets ({@code except}); {@code null} lifts the extra protection.
	 */
	public static void protectAreaBlocks(java.util.Set<Block> except) {
		if (!available() || java.util.Objects.equals(except, areaExcept)) {
			return;
		}
		try {
			Settings s = BaritoneAPI.getSettings();
			@SuppressWarnings("unchecked")
			List<Block> base = saved.containsKey(s.blocksToDisallowBreaking)
					? new ArrayList<>((List<Block>) saved.get(s.blocksToDisallowBreaking)) : new ArrayList<>(s.blocksToDisallowBreaking.value);
			for (Block b : BuiltInRegistries.BLOCK) {
				if (isProtectedBlock(b) && !base.contains(b)) {
					base.add(b);
				}
			}
			if (except != null) {
				for (Block b : areaBlocks()) {
					if (!except.contains(b) && !base.contains(b)) {
						base.add(b);
					}
				}
			}
			set(s.blocksToDisallowBreaking, base);
			areaExcept = except == null ? null : java.util.Set.copyOf(except);
		} catch (Throwable t) {
			fail("protectAreaBlocks", t);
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
			areaExcept = null;
			avoidingTriggers = false;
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

	/**
	 * Baritone's itemSaver uses ONE global threshold (a tool is skipped when damage + threshold >= max):
	 * FarmBot sets it to the strictest per-tool threshold of the current inventory while it drives Baritone.
	 */
	public static void setItemSaverThreshold(int threshold) {
		if (!available()) {
			return;
		}
		try {
			Settings s = BaritoneAPI.getSettings();
			set(s.itemSaver, true);
			if (s.itemSaverThreshold.value != threshold) {
				set(s.itemSaverThreshold, threshold);
			}
		} catch (Throwable t) {
			fail("setItemSaverThreshold", t);
		}
	}

	/**
	 * Strip/branch mining at a Y level: when no target block is known, Baritone's mine process (with
	 * exploreForBlocks) walks a straight tunnel while keeping {@code legitMineYLevel}.
	 */
	public static void setMiningLayer(int y) {
		if (!available()) {
			return;
		}
		try {
			Settings s = BaritoneAPI.getSettings();
			set(s.exploreForBlocks, true);
			set(s.legitMineYLevel, y);
		} catch (Throwable t) {
			fail("setMiningLayer", t);
		}
	}

	/** Cobweb mode: Baritone gives up when none is known (FarmBot then explores, time limited). */
	public static void setExploreForBlocks(boolean explore) {
		try {
			if (available()) {
				set(BaritoneAPI.getSettings().exploreForBlocks, explore);
			}
		} catch (Throwable t) {
			fail("setExploreForBlocks", t);
		}
	}

	/** Baritone only mines target blocks with lo <= y <= hi (its min setting is relative to the world bottom). */
	public static void setMiningYRange(int lo, int hi, int worldMinY) {
		try {
			if (available()) {
				Settings s = BaritoneAPI.getSettings();
				set(s.minYLevelWhileMining, Math.max(0, lo - worldMinY));
				set(s.maxYLevelWhileMining, hi);
			}
		} catch (Throwable t) {
			fail("setMiningYRange", t);
		}
	}

	public static void clearMiningYRange() {
		try {
			if (available()) {
				Settings s = BaritoneAPI.getSettings();
				restore(s.minYLevelWhileMining);
				restore(s.maxYLevelWhileMining);
			}
		} catch (Throwable t) {
			fail("clearMiningYRange", t);
		}
	}

	public static void clearMiningLayer() {
		try {
			if (available()) {
				Settings s = BaritoneAPI.getSettings();
				restore(s.exploreForBlocks);
				restore(s.legitMineYLevel);
			}
		} catch (Throwable t) {
			fail("clearMiningLayer", t);
		}
	}

	/** True while Baritone's mine process is branch-mining (no known target, goal is a run-away/Y-level goal). */
	public static boolean isBranchMining() {
		try {
			if (!available() || !baritone().getMineProcess().isActive()) {
				return false;
			}
			Goal g = baritone().getPathingBehavior().getGoal();
			return g instanceof GoalRunAway || g instanceof baritone.api.pathing.goals.GoalYLevel;
		} catch (Throwable t) {
			return fail("isBranchMining", t);
		}
	}

	/** Baritone's own inventory moves (tools into the hotbar); off while retired tools exist. */
	public static void setAllowInventory(boolean allow) {
		try {
			if (available() && BaritoneAPI.getSettings().allowInventory.value != allow) {
				set(BaritoneAPI.getSettings().allowInventory, allow);
			}
		} catch (Throwable t) {
			fail("setAllowInventory", t);
		}
	}

	/** Prefer shears over swords for cobwebs (Baritone's ToolSet otherwise may pick a sword). */
	public static void setUseSwordToMine(boolean allow) {
		try {
			if (available()) {
				set(BaritoneAPI.getSettings().useSwordToMine, allow);
			}
		} catch (Throwable t) {
			fail("setUseSwordToMine", t);
		}
	}

	public static void restoreUseSwordToMine() {
		try {
			if (available()) {
				restore(BaritoneAPI.getSettings().useSwordToMine);
			}
		} catch (Throwable t) {
			fail("restoreUseSwordToMine", t);
		}
	}

	/**
	 * XP ore mining while a Silk Touch pickaxe is in the inventory: {@code false} stops Baritone from
	 * switching tools itself (it would take the fastest pickaxe, possibly the Silk Touch one), FarmBot then
	 * holds the pickaxe; {@code true} restores the previous value (also restored by {@link #restoreSettings}).
	 */
	public static void setAutoTool(boolean auto) {
		try {
			if (!available()) {
				return;
			}
			Settings s = BaritoneAPI.getSettings();
			if (auto) {
				restore(s.autoTool);
			} else if (!saved.containsKey(s.autoTool) || s.autoTool.value) {
				set(s.autoTool, false);
			}
		} catch (Throwable t) {
			fail("setAutoTool", t);
		}
	}

	/**
	 * Field/pen/farm-spot mode: no block breaking or placing by Baritone at all and no jumping where avoidable
	 * (jumping or falling onto farmland tramples it), no parkour and no water-bucket falls. {@code false}
	 * restores the previous values (parkour / bucket falls only when FarmBot goes idle).
	 */
	public static void setGentleMovement(boolean gentle) {
		try {
			if (!available()) {
				return;
			}
			Settings s = BaritoneAPI.getSettings();
			if (gentle) {
				set(s.allowPlace, false);
				set(s.sprintJumping, false);
				set(s.sprintJumpingDiagonals, false);
				set(s.jumpPenalty, Math.max(10.0, s.jumpPenalty.value));
				// no multi-block drops onto farmland (Baritone still walks single steps down)
				set(s.maxFallHeightNoWater, 0);
				// no parkour and no water-bucket landings (a bucket would place water). Only switched off here;
				// they are put back by restoreSettings when FarmBot goes idle, never in between.
				if (s.allowParkour.value) {
					set(s.allowParkour, false);
				}
				if (s.allowParkourPlace.value) {
					set(s.allowParkourPlace, false);
				}
				if (s.allowWaterBucketFall.value) {
					set(s.allowWaterBucketFall, false);
				}
			} else {
				restore(s.maxFallHeightNoWater);
				restore(s.allowPlace);
				restore(s.sprintJumping);
				restore(s.sprintJumpingDiagonals);
				restore(s.jumpPenalty);
				// allowBreak is handled by setBreakingAllowed (home guard)
			}
		} catch (Throwable t) {
			fail("setGentleMovement", t);
		}
	}

	private static List<Block> triggerBlocks;

	/** Doors, gates, trapdoors, buttons, levers, pressure plates, tripwire (+hooks), farmland, turtle eggs, sculk sensors ... */
	static List<Block> triggerBlocks() {
		if (triggerBlocks == null) {
			List<Block> l = new ArrayList<>();
			for (Block b : BuiltInRegistries.BLOCK) {
				if (isTriggerBlock(b)) {
					l.add(b);
				}
			}
			triggerBlocks = l;
		}
		return triggerBlocks;
	}

	/** A block whose state changes when walked through/on or touched (a farm's mechanics). */
	public static boolean isTriggerBlock(Block b) {
		return b instanceof net.minecraft.world.level.block.DoorBlock || b instanceof net.minecraft.world.level.block.FenceGateBlock
				|| b instanceof net.minecraft.world.level.block.TrapDoorBlock || b instanceof net.minecraft.world.level.block.ButtonBlock
				|| b instanceof net.minecraft.world.level.block.LeverBlock || b instanceof net.minecraft.world.level.block.BasePressurePlateBlock
				|| b instanceof net.minecraft.world.level.block.TripWireBlock || b instanceof net.minecraft.world.level.block.TripWireHookBlock
				|| b == Blocks.FARMLAND || b instanceof net.minecraft.world.level.block.TurtleEggBlock
				|| b instanceof net.minecraft.world.level.block.SculkSensorBlock || b instanceof net.minecraft.world.level.block.SculkShriekerBlock
				|| b instanceof net.minecraft.world.level.block.BigDripleafBlock || b instanceof net.minecraft.world.level.block.SmallDripleafBlock
				|| b instanceof net.minecraft.world.level.block.TargetBlock
				|| b instanceof net.minecraft.world.level.block.DetectorRailBlock || b instanceof net.minecraft.world.level.block.ObserverBlock
				|| b instanceof net.minecraft.world.level.block.NoteBlock || b instanceof net.minecraft.world.level.block.BellBlock;
	}

	private static boolean avoidingTriggers;

	/**
	 * Farm protection: Baritone avoids trigger blocks ({@code blocksToAvoid}) so it never walks through a
	 * farm's doors or onto its pressure plates; {@code false} restores the previous list.
	 */
	public static void setAvoidTriggerBlocks(boolean avoid) {
		try {
			if (!available() || avoid == avoidingTriggers) {
				return;
			}
			Settings s = BaritoneAPI.getSettings();
			if (avoid) {
				List<Block> l = new ArrayList<>(s.blocksToAvoid.value);
				for (Block b : triggerBlocks()) {
					if (!l.contains(b)) {
						l.add(b);
					}
				}
				set(s.blocksToAvoid, l);
			} else {
				restore(s.blocksToAvoid);
			}
			avoidingTriggers = avoid;
		} catch (Throwable t) {
			fail("setAvoidTriggerBlocks", t);
		}
	}

	/** Explores unloaded/unseen chunks starting at (x, z) (used when no cobwebs are known). */
	public static boolean explore(int x, int z) {
		if (!available()) {
			return false;
		}
		try {
			baritone().getExploreProcess().explore(x, z);
			return true;
		} catch (Throwable t) {
			return fail("explore", t);
		}
	}

	public static boolean isExploring() {
		try {
			return available() && baritone().getExploreProcess().isActive();
		} catch (Throwable t) {
			return fail("isExploring", t);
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

	/** Long trip to an x/z column (Baritone plans it in segments as chunks load). */
	public static boolean goXZ(int x, int z) {
		return goal(new baritone.api.pathing.goals.GoalXZ(x, z));
	}

	/** No parkour jumps (over the End void a missed jump is death); bridging stays allowed. */
	public static void setVoidSafe(boolean on) {
		try {
			if (!available()) {
				return;
			}
			Settings s = BaritoneAPI.getSettings();
			if (on) {
				set(s.allowParkour, false);
				set(s.allowParkourPlace, false);
				set(s.allowPlace, true);
			} else {
				restore(s.allowParkour);
				restore(s.allowParkourPlace);
				restore(s.allowPlace);
			}
		} catch (Throwable t) {
			fail("setVoidSafe", t);
		}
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
