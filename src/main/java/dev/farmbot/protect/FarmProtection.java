package dev.farmbot.protect;

import dev.farmbot.core.Log;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.core.component.DataComponents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Farm protection: zones (spot of a raid/mob farm, its chest) where FarmBot never breaks or places a
 * block - neither through Baritone nor through any module. A feature registers its zones together with
 * a liveness check (normally "my task is still the current task"); stale registrations are ignored.
 *
 * <ul>
 * <li>Prevention: while the bot is in or near a zone, the home guard keeps Baritone at allowBreak=false,
 * allowPlace=false, no parkour, no multi-block drops - for every module ({@link #nearAnyZone}).</li>
 * <li>Hard guard: {@code MultiPlayerGameMode.startDestroyBlock/continueDestroyBlock/destroyBlock} on a
 * block in a zone, and {@code useItemOn} on a block in a zone (or placing into one) unless it opens a
 * chest/barrel or another menu block, are cancelled (mixin); Baritone is stopped and
 * {@code <OWNER>_PROTECT_BLOCKED} is logged.</li>
 * </ul>
 */
public final class FarmProtection {
	/** Prevention starts this far outside a zone (Baritone plans ahead). */
	public static final int APPROACH_MARGIN = 16;

	private record Registration(List<FarmZone> zones, BooleanSupplier alive) {
	}

	/** Owner -> what a running farm task does when its zone refused {@link #MAX_BLOCKS} actions within a minute. */
	private static final Map<String, java.util.function.Consumer<String>> GIVE_UPS = new ConcurrentHashMap<>();

	private static final Map<String, Registration> REGISTRATIONS = new ConcurrentHashMap<>();
	private static volatile long blockedCount;
	/** Every refused action, including test-only debug ones (ProtectDebug). */
	private static volatile long blockedEventCount;
	/** Set by ProtectDebug around its own calls: those refusals do not count as task actions. */
	static volatile boolean debugAction;
	private static volatile boolean mixinReported;
	private static volatile String lastBlocked = "";
	private static volatile long lastLogNanos;

	private FarmProtection() {
	}

	/**
	 * Replaces the zones of {@code owner}; they apply while {@code alive} is true. The farm zones come from the
	 * config ({@link FarmZones#sync}) and are always alive - idle, during any task, during survival actions.
	 */
	public static void register(String owner, List<FarmZone> zones, BooleanSupplier alive) {
		REGISTRATIONS.put(owner, new Registration(List.copyOf(zones), alive));
		RECENT.remove(owner);
		ensureTick();
		if (!zones.isEmpty()) {
			verifyMixin();
		}
	}

	public static void clear(String owner) {
		REGISTRATIONS.remove(owner);
		RECENT.remove(owner);
	}

	/**
	 * While a farm task of {@code owner} runs: called (client thread, next tick) with a message when
	 * {@link #MAX_BLOCKS} actions in that owner's zones were refused within a minute - something there cannot be
	 * reached without digging, so the run must stop. The zones themselves stay.
	 */
	public static void setGiveUp(String owner, java.util.function.Consumer<String> giveUp) {
		GIVE_UPS.put(owner, giveUp);
		RECENT.remove(owner);
	}

	public static void clearGiveUp(String owner) {
		GIVE_UPS.remove(owner);
	}

	// ---------------------------------------------------------------- mixin verification

	/** Suffixes of the guard's handler methods (Mixin prefixes merged handler names, so match the end). */
	public static final List<String> HANDLERS = List.of("farmbot$startDestroy", "farmbot$continueDestroy", "farmbot$destroy",
			"farmbot$useItemOn", "farmbot$useItem");

	/** Handler suffixes not found among {@code methodNames} (pure). */
	public static List<String> missingHandlers(java.util.Collection<String> methodNames) {
		List<String> missing = new ArrayList<>();
		for (String h : HANDLERS) {
			if (methodNames.stream().noneMatch(n -> n.endsWith(h))) {
				missing.add(h);
			}
		}
		return missing;
	}

	private static volatile List<String> missingCache;

	/** Handler suffixes missing in the loaded MultiPlayerGameMode (empty = the guard is installed). */
	public static List<String> missingInGameMode() {
		List<String> m = missingCache;
		if (m == null) {
			try {
				List<String> names = new ArrayList<>();
				for (var method : net.minecraft.client.multiplayer.MultiPlayerGameMode.class.getDeclaredMethods()) {
					names.add(method.getName());
				}
				m = List.copyOf(missingHandlers(names));
			} catch (RuntimeException | LinkageError e) {
				m = HANDLERS;
			}
			missingCache = m;
		}
		return m;
	}

	/** True when every protection handler is in MultiPlayerGameMode. */
	public static boolean guardActive() {
		return missingInGameMode().isEmpty();
	}

	private static volatile boolean missingReported;

	private static void verifyMixin() {
		List<String> missing = missingInGameMode();
		if (!missing.isEmpty() && !missingReported) {
			missingReported = true;
			Log.warn("FARMBOT_EVENT PROTECT_MIXIN_MISSING handlers=" + String.join(",", missing));
		}
	}

	/** Refused actions (not counting test-only debug ones) after which a run gives up, within {@link #WINDOW_NANOS}. */
	public static final int MAX_BLOCKS = 5;
	static final long WINDOW_NANOS = 60_000_000_000L;
	/** Using an item while within this many blocks of a zone counts as using it in the zone. */
	public static final int USE_MARGIN = 8;
	private static final Map<String, java.util.ArrayDeque<Long>> RECENT = new ConcurrentHashMap<>();
	private static volatile boolean stopBaritone;
	private static volatile String pendingGiveUp;

	/** Currently active zones (stale registrations are dropped). */
	public static List<FarmZone> zones() {
		List<FarmZone> out = new ArrayList<>();
		for (var e : REGISTRATIONS.entrySet()) {
			boolean alive;
			try {
				alive = e.getValue().alive().getAsBoolean();
			} catch (RuntimeException ex) {
				alive = false;
			}
			if (alive) {
				out.addAll(e.getValue().zones());
			} else {
				REGISTRATIONS.remove(e.getKey(), e.getValue());
			}
		}
		return out;
	}

	static long blockedEventCount() {
		return blockedEventCount;
	}

	/** Called by the mixin when MultiPlayerGameMode is created: proves the guard is installed (logged once). */
	public static void mixinActive() {
		if (!mixinReported) {
			mixinReported = true;
			Log.info("FARMBOT_EVENT PROTECT_MIXIN_ACTIVE");
		}
	}

	/** Number of blocked actions so far (tasks compare it to notice a block). */
	public static long blockedCount() {
		return blockedCount;
	}

	public static String lastBlocked() {
		return lastBlocked;
	}

	// ---------------------------------------------------------------- pure decisions

	/** The zone that contains block (x, y, z), or null. */
	public static FarmZone zoneAt(List<FarmZone> zones, String dim, int x, int y, int z) {
		for (FarmZone zn : zones) {
			if (zn.contains(dim, x, y, z)) {
				return zn;
			}
		}
		return null;
	}

	/** True if the position is inside or within {@link #APPROACH_MARGIN} of any zone. */
	public static boolean nearAny(List<FarmZone> zones, String dim, double px, double py, double pz) {
		for (FarmZone zn : zones) {
			if (zn.near(dim, px, py, pz, APPROACH_MARGIN)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Guard decision for a use-on-block click: blocked (the zone returned) when the clicked block or the
	 * block a placement would fill is in a zone - unless the clicked block opens a container/menu (a chest
	 * at the farm may still be used; vanilla opens it instead of placing).
	 */
	public static FarmZone decideUseOn(List<FarmZone> zones, String dim, int cx, int cy, int cz, int px, int py, int pz,
			boolean opensMenu) {
		return decideUseOn(zones, dim, cx, cy, cz, px, py, pz, opensMenu, false);
	}

	/** With sneaking a click on a container places the held block instead: then it is not an exception. */
	public static FarmZone decideUseOn(List<FarmZone> zones, String dim, int cx, int cy, int cz, int px, int py, int pz,
			boolean opensMenu, boolean sneaking) {
		if (opensMenu && !sneaking) {
			return null;
		}
		FarmZone z = zoneAt(zones, dim, cx, cy, cz);
		return z != null ? z : zoneAt(zones, dim, px, py, pz);
	}

	/**
	 * Using the held item into the air (buckets, blocks, spawn eggs, fire charges ...) within
	 * {@link #USE_MARGIN} of a zone: only food, drinks (incl. ominous bottles) and the shield are allowed.
	 */
	public static FarmZone decideUseItem(List<FarmZone> zones, String dim, double px, double py, double pz, boolean consumableOrShield) {
		if (consumableOrShield) {
			return null;
		}
		for (FarmZone zn : zones) {
			if (zn.near(dim, px, py, pz, USE_MARGIN)) {
				return zn;
			}
		}
		return null;
	}

	/** Adds a refusal at {@code now} to a window of timestamps; true when it holds {@link #MAX_BLOCKS} within the window. */
	static boolean countAndCheck(java.util.ArrayDeque<Long> window, long now) {
		window.addLast(now);
		while (!window.isEmpty() && now - window.peekFirst() > WINDOW_NANOS) {
			window.pollFirst();
		}
		return window.size() >= MAX_BLOCKS;
	}

	// ---------------------------------------------------------------- runtime (client thread)

	public static boolean nearAnyZone(dev.farmbot.core.BotContext ctx) {
		List<FarmZone> zs = zones();
		return !zs.isEmpty() && nearAny(zs, ctx.dimension(), ctx.player().getX(), ctx.player().getY(), ctx.player().getZ());
	}

	private static String dim(Level level) {
		return level.dimension().identifier().toString();
	}

	/** Mixin hook for block breaking: true = cancel. Never throws. */
	public static boolean onBreak(BlockPos pos) {
		try {
			if (REGISTRATIONS.isEmpty() || pos == null) {
				return false;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.level == null) {
				return false;
			}
			FarmZone z = zoneAt(zones(), dim(mc.level), pos.getX(), pos.getY(), pos.getZ());
			if (z == null) {
				return false;
			}
			blocked(z, "break", pos, "break " + blockName(mc.level, pos) + " at " + pos.toShortString());
			return true;
		} catch (RuntimeException | LinkageError e) {
			Log.error("farm protection: break check failed", e);
			return false;
		}
	}

	/** Mixin hook for use-on-block: true = cancel. Never throws. */
	public static boolean onUseItemOn(BlockHitResult hit) {
		return onUseItemOn(null, null, hit);
	}

	public static boolean onUseItemOn(Player player, InteractionHand hand, BlockHitResult hit) {
		try {
			if (REGISTRATIONS.isEmpty() || hit == null) {
				return false;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.level == null) {
				return false;
			}
			BlockPos c = hit.getBlockPos();
			BlockPos placed = c.relative(hit.getDirection());
			BlockState st = mc.level.getBlockState(c);
			boolean holdingBlock = player != null && hand != null && player.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem;
			boolean opensMenu = menuExceptionAllowed(isChestOrBarrel(st), holdingBlock);
			boolean sneaking = player != null && player.isShiftKeyDown();
			FarmZone z = decideUseOn(zones(), dim(mc.level), c.getX(), c.getY(), c.getZ(),
					placed.getX(), placed.getY(), placed.getZ(), opensMenu, sneaking);
			if (z == null) {
				return false;
			}
			blocked(z, "use_block", c, "use/place on " + blockName(mc.level, c) + " at " + c.toShortString());
			return true;
		} catch (RuntimeException | LinkageError e) {
			Log.error("farm protection: use check failed", e);
			return false;
		}
	}

	/** Mixin hook for using the held item into the air: true = cancel. Never throws. */
	public static boolean onUseItem(Player player, InteractionHand hand) {
		try {
			if (REGISTRATIONS.isEmpty() || player == null) {
				return false;
			}
			ItemStack held = player.getItemInHand(hand);
			boolean safe = held.isEmpty() || held.has(DataComponents.FOOD) || held.has(DataComponents.CONSUMABLE) || held.is(Items.SHIELD);
			FarmZone z = decideUseItem(zones(), dim(player.level()), player.getX(), player.getY(), player.getZ(), safe);
			if (z == null) {
				return false;
			}
			blocked(z, "use_item", player.blockPosition(), "use " + dev.farmbot.util.Ids.shortId(dev.farmbot.util.Ids.of(held))
					+ " near the farm");
			return true;
		} catch (RuntimeException | LinkageError e) {
			Log.error("farm protection: item use check failed", e);
			return false;
		}
	}

	private static boolean isChestOrBarrel(BlockState st) {
		Block b = st.getBlock();
		return b instanceof ChestBlock || b instanceof BarrelBlock;
	}

	/**
	 * The menu exception inside a zone: only chests and barrels (no lecterns, crafting tables, furnaces ... -
	 * some of them take or place items), and never with a block item in the hand.
	 */
	public static boolean menuExceptionAllowed(boolean chestOrBarrel, boolean holdingBlockItem) {
		return chestOrBarrel && !holdingBlockItem;
	}

	private static String blockName(Level level, BlockPos pos) {
		return dev.farmbot.util.Ids.shortId(dev.farmbot.util.Ids.of(level.getBlockState(pos).getBlock()));
	}

	/** "FARMBOT_EVENT RAID_PROTECT_BLOCKED zone=.. what=.." (owner upper-cased as the event prefix). */
	static String eventLine(FarmZone z, String what) {
		String prefix = z.owner().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
		return "FARMBOT_EVENT " + prefix + "_PROTECT_BLOCKED zone=" + z.name() + " what=" + what.replace(' ', '_');
	}

	private static void blocked(FarmZone z, String kind, BlockPos pos, String what) {
		blockedEventCount++;
		lastBlocked = what + " (" + z.describe() + ")";
		stopBaritone = true; // on the next tick, outside Baritone's own call
		if (!debugAction) {
			blockedCount++;
			java.util.ArrayDeque<Long> w = RECENT.computeIfAbsent(registrationOf(z), k -> new java.util.ArrayDeque<>());
			synchronized (w) {
				if (countAndCheck(w, System.nanoTime())) {
					w.clear();
					pendingGiveUp = registrationOf(z);
				}
			}
		}
		long now = System.nanoTime();
		if (debugAction || now - lastLogNanos > 1_000_000_000L) { // continueDestroyBlock repeats every tick: log once a second
			lastLogNanos = now;
			Log.info(eventLine(z, what) + " kind=" + kind + " pos=" + pos.getX() + "," + pos.getY() + "," + pos.getZ());
		}
	}

	/** The registration owner key holding zone {@code z}. */
	private static String registrationOf(FarmZone z) {
		for (var e : REGISTRATIONS.entrySet()) {
			if (e.getValue().zones().contains(z)) {
				return e.getKey();
			}
		}
		return z.owner();
	}

	private static volatile boolean tickRegistered;

	private static synchronized void ensureTick() {
		if (tickRegistered) {
			return;
		}
		tickRegistered = true;
		try {
			ClientTickEvents.END_CLIENT_TICK.register(FarmProtection::afterTick);
		} catch (RuntimeException | LinkageError e) {
			Log.error("farm protection: tick hook failed", e); // unit tests / no Fabric: the mixin guard still works
		}
	}

	/**
	 * After every client tick: stop Baritone after a refused action, stop a break already in progress in a
	 * zone, and stop the run after {@link #MAX_BLOCKS} refusals within a minute.
	 */
	private static void afterTick(Minecraft mc) {
		try {
			if (REGISTRATIONS.isEmpty()) {
				stopBaritone = false;
				pendingGiveUp = null;
				return;
			}
			if (mc.player != null && mc.level != null && mc.gameMode != null && mc.gameMode.isDestroying()
					&& mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
				BlockPos p = hit.getBlockPos();
				FarmZone z = zoneAt(zones(), dim(mc.level), p.getX(), p.getY(), p.getZ());
				if (z != null) {
					mc.gameMode.stopDestroyBlock();
					blocked(z, "break_in_progress", p, "break " + blockName(mc.level, p) + " at " + p.toShortString());
				}
			}
			if (stopBaritone) {
				stopBaritone = false;
				BaritoneBridge.forceStop();
			}
			String owner = pendingGiveUp;
			if (owner != null) {
				pendingGiveUp = null;
				java.util.function.Consumer<String> g = GIVE_UPS.get(owner);
				if (g != null) {
					g.accept("refusing to break or place blocks at the farm (" + MAX_BLOCKS
							+ " attempts blocked within a minute) - something there is not reachable without digging");
				}
			}
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t) {
			Log.error("farm protection: tick failed", t);
		}
	}
}
