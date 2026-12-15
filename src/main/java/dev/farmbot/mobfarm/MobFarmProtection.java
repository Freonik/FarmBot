package dev.farmbot.mobfarm;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Log;
import dev.farmbot.util.BaritoneBridge;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayDeque;

/**
 * Hard guard of the mob-farm zone ({@link FarmZone}) while a {@link MobFarmTask} is the current task, whoever
 * acts (the task, a survival module, Baritone): Fabric's client-side block/item callbacks cancel (FAIL = nothing
 * is sent to the server) every block break start inside the zone, every right-click on a block in the zone
 * except opening a chest/barrel, and every use of a non-food item (bucket, block, spawn egg ...) near it. A
 * per-tick check also stops a break that is already in progress there. Each block logs
 * {@code MOBFARM_PROTECT_BLOCKED} and stops Baritone (on the next tick, outside Baritone's own call); after
 * {@link #MAX_BLOCKS} blocks within a minute the run is stopped with a report.
 *
 * <p>Baritone itself may neither break nor place while the task runs ({@link MobFarmTask#protectsSpot} via
 * FarmBot's Baritone guard), so this is the last line of defence.
 */
public final class MobFarmProtection {
	static final int MAX_BLOCKS = 5;
	private static final int WINDOW_TICKS = 1200;

	private static FarmBot bot;
	private static boolean registered;
	private static volatile boolean stopBaritone;
	private static final ArrayDeque<Long> recent = new ArrayDeque<>();
	private static long lastLogTick = Long.MIN_VALUE;
	private static int suppressed;

	private MobFarmProtection() {
	}

	/** Registers the callbacks once (idle unless a mob-farm task is current). */
	public static void ensureRegistered(FarmBot b) {
		bot = b;
		if (registered) {
			return;
		}
		registered = true;
		AttackBlockCallback.EVENT.register(MobFarmProtection::onAttackBlock);
		UseBlockCallback.EVENT.register(MobFarmProtection::onUseBlock);
		UseItemCallback.EVENT.register(MobFarmProtection::onUseItem);
		ClientTickEvents.END_CLIENT_TICK.register(MobFarmProtection::afterTick);
		Log.info("mob-farm block protection registered");
	}

	/** The zone of the current mob-farm task, or null. */
	static FarmZone zone() {
		FarmBot b = bot;
		return b != null && b.tasks().current() instanceof MobFarmTask t ? t.zone() : null;
	}

	private static boolean isBot(Player player) {
		Minecraft mc = Minecraft.getInstance();
		return mc.player != null && player == mc.player;
	}

	private static String dim(Level level) {
		return level.dimension().identifier().toString();
	}

	private static InteractionResult onAttackBlock(Player player, Level level, InteractionHand hand, BlockPos pos, net.minecraft.core.Direction dir) {
		try {
			FarmZone z = zone();
			if (z == null || !isBot(player)) {
				return InteractionResult.PASS;
			}
			if (!FarmGuard.allowBreak(z, dim(level), pos.getX(), pos.getY(), pos.getZ())) {
				blocked("break", pos);
				return InteractionResult.FAIL;
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("mobfarm: block break guard failed", e);
		}
		return InteractionResult.PASS;
	}

	private static InteractionResult onUseBlock(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
		try {
			FarmZone z = zone();
			if (z == null || !isBot(player)) {
				return InteractionResult.PASS;
			}
			BlockPos pos = hit.getBlockPos();
			BlockPos placed = pos.relative(hit.getDirection());
			boolean container = BaritoneBridge.isProtectedContainer(level.getBlockState(pos).getBlock());
			if (!FarmGuard.allowUseOn(z, dim(level), pos.getX(), pos.getY(), pos.getZ(), placed.getX(), placed.getY(), placed.getZ(),
					container, player.isShiftKeyDown())) {
				blocked("use_block", pos);
				return InteractionResult.FAIL;
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("mobfarm: block use guard failed", e);
		}
		return InteractionResult.PASS;
	}

	private static InteractionResult onUseItem(Player player, Level level, InteractionHand hand) {
		try {
			FarmZone z = zone();
			if (z == null || !isBot(player)) {
				return InteractionResult.PASS;
			}
			ItemStack held = player.getItemInHand(hand);
			boolean safe = held.isEmpty() || held.has(DataComponents.FOOD) || held.has(DataComponents.CONSUMABLE) || held.is(Items.SHIELD);
			BlockPos me = player.blockPosition();
			if (!FarmGuard.allowUseItem(z, dim(level), me.getX(), me.getY(), me.getZ(), safe)) {
				blocked("use_item", me);
				return InteractionResult.FAIL;
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("mobfarm: item use guard failed", e);
		}
		return InteractionResult.PASS;
	}

	private static void blocked(String kind, BlockPos pos) {
		long now = bot == null ? 0 : bot.tickCount();
		stopBaritone = true;
		recent.addLast(now);
		while (!recent.isEmpty() && now - recent.peekFirst() > WINDOW_TICKS) {
			recent.pollFirst();
		}
		if (now - lastLogTick >= 20) {
			MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_PROTECT_BLOCKED, "kind=" + kind + " pos=" + pos.getX() + "," + pos.getY() + ","
					+ pos.getZ() + (suppressed > 0 ? " suppressed=" + suppressed : ""));
			lastLogTick = now;
			suppressed = 0;
		} else {
			suppressed++;
		}
	}

	/** After every client tick: stop Baritone after a blocked action, stop breaks in progress, give up after repeats. */
	private static void afterTick(Minecraft mc) {
		try {
			FarmBot b = bot;
			FarmZone z = zone();
			if (z == null || b == null || mc.player == null || mc.level == null || mc.gameMode == null) {
				stopBaritone = false;
				recent.clear();
				return;
			}
			if (mc.gameMode.isDestroying() && mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
				BlockPos p = hit.getBlockPos();
				if (!FarmGuard.allowBreak(z, dim(mc.level), p.getX(), p.getY(), p.getZ())) {
					mc.gameMode.stopDestroyBlock();
					blocked("break_in_progress", p);
				}
			}
			if (stopBaritone) {
				stopBaritone = false;
				BaritoneBridge.forceStop();
			}
			if (recent.size() >= MAX_BLOCKS) {
				int n = recent.size();
				recent.clear();
				BotContext ctx = new BotContext(b, mc, mc.player, mc.level, b.config(), b.chat(), b.tickCount());
				b.tasks().cancel(ctx, "refusing to break or place blocks at the mob farm (" + n + " attempts blocked within a minute)"
						+ " - something there is not reachable without digging");
			}
		} catch (VirtualMachineError e) {
			throw e;
		} catch (Throwable t) {
			Log.error("mobfarm: protection tick failed", t);
		}
	}
}
