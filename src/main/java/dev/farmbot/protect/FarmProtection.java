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

	/** Replaces the zones of {@code owner}; they apply while {@code alive} is true. */
	public static void register(String owner, List<FarmZone> zones, BooleanSupplier alive) {
		REGISTRATIONS.put(owner, new Registration(List.copyOf(zones), alive));
	}

	public static void clear(String owner) {
		REGISTRATIONS.remove(owner);
	}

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
		if (opensMenu) {
			return null;
		}
		FarmZone z = zoneAt(zones, dim, cx, cy, cz);
		return z != null ? z : zoneAt(zones, dim, px, py, pz);
	}

	// ---------------------------------------------------------------- runtime (client thread)

	public static boolean nearAnyZone(dev.farmbot.core.BotContext ctx) {
		List<FarmZone> zs = zones();
		return !zs.isEmpty() && nearAny(zs, ctx.dimension(), ctx.player().getX(), ctx.player().getY(), ctx.player().getZ());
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
			FarmZone z = zoneAt(zones(), mc.level.dimension().identifier().toString(), pos.getX(), pos.getY(), pos.getZ());
			if (z == null) {
				return false;
			}
			blocked(z, "break " + blockName(mc.level, pos) + " at " + pos.toShortString());
			return true;
		} catch (RuntimeException | LinkageError e) {
			Log.error("farm protection: break check failed", e);
			return false;
		}
	}

	/** Mixin hook for use-on-block: true = cancel. Never throws. */
	public static boolean onUseItemOn(BlockHitResult hit) {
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
			boolean opensMenu = opensMenu(mc.level, c, st);
			FarmZone z = decideUseOn(zones(), mc.level.dimension().identifier().toString(), c.getX(), c.getY(), c.getZ(),
					placed.getX(), placed.getY(), placed.getZ(), opensMenu);
			if (z == null) {
				return false;
			}
			blocked(z, "use/place on " + blockName(mc.level, c) + " at " + c.toShortString());
			return true;
		} catch (RuntimeException | LinkageError e) {
			Log.error("farm protection: use check failed", e);
			return false;
		}
	}

	private static boolean opensMenu(Level level, BlockPos pos, BlockState st) {
		Block b = st.getBlock();
		return b instanceof ChestBlock || b instanceof BarrelBlock || st.getMenuProvider(level, pos) != null;
	}

	private static String blockName(Level level, BlockPos pos) {
		return dev.farmbot.util.Ids.shortId(dev.farmbot.util.Ids.of(level.getBlockState(pos).getBlock()));
	}

	/** "FARMBOT_EVENT RAID_PROTECT_BLOCKED what=..." (owner upper-cased as the event prefix). */
	static String eventLine(FarmZone z, String what) {
		String prefix = z.owner().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
		return "FARMBOT_EVENT " + prefix + "_PROTECT_BLOCKED zone=" + z.name() + " what=" + what.replace(' ', '_');
	}

	private static void blocked(FarmZone z, String what) {
		blockedEventCount++;
		if (!debugAction) {
			blockedCount++;
		}
		lastBlocked = what + " (" + z.describe() + ")";
		BaritoneBridge.forceStop();
		long now = System.nanoTime();
		if (debugAction || now - lastLogNanos > 1_000_000_000L) { // continueDestroyBlock repeats every tick: log once a second
			lastLogNanos = now;
			Log.info(eventLine(z, what));
		}
	}
}
