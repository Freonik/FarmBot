package dev.farmbot.protect;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.util.Ids;
import dev.farmbot.util.Look;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;

/**
 * Test-only hooks proving the farm protection guard works, available ONLY when the JVM runs with
 * {@code -Dfarmbot.e2e=true} (without it {@link #handle} returns false and the commands do not exist):
 * <ul>
 * <li>{@code debug break x y z}: the real {@code MultiPlayerGameMode.startDestroyBlock} on that block, then
 * {@code continueDestroyBlock} every tick until it is gone (max 10 s);</li>
 * <li>{@code debug place x y z}: the real {@code useItemOn} on the top face of that block with the held item;</li>
 * <li>{@code debug zone x y z radius [raid|mobfarm]} / {@code debug zone clear}: a test protection zone (owner raid by
 * default).</li>
 * </ul>
 * Results: {@code FARMBOT_EVENT DEBUG_BREAK pos=x,y,z result=broken|blocked|timeout|no_block} and
 * {@code FARMBOT_EVENT DEBUG_PLACE pos=x,y,z result=placed|blocked|not_placed}. Blocks refused by the guard
 * here do not stop a running raid (they are not counted as task actions).
 */
public final class ProtectDebug {
	private static final int BREAK_TIMEOUT = 200;
	private static final int PLACE_CHECK = 10;

	private enum Kind { BREAK, PLACE }

	private record Job(Kind kind, BlockPos pos, long started, String before, Direction face, long blockedAtStart) {
	}

	private static Job job;
	private static boolean tickRegistered;
	private static long ticks;

	private ProtectDebug() {
	}

	public static boolean enabled() {
		return "true".equalsIgnoreCase(System.getProperty("farmbot.e2e"));
	}

	/** True if the line was a debug command (only with -Dfarmbot.e2e=true). */
	public static boolean handle(BotContext ctx, String line, ReplyTarget reply) {
		if (!enabled() || line == null) {
			return false;
		}
		String[] w = line.trim().toLowerCase(Locale.ROOT).split("\\s+");
		if (w.length < 2 || !w[0].equals("debug")) {
			return false;
		}
		try {
			if (w[1].equals("zone")) {
				if (w.length == 3 && w[2].equals("clear")) {
					FarmProtection.clear("debug");
					ctx.chat().reply(reply, "debug zone cleared");
					return true;
				}
				int x = Integer.parseInt(w[2]);
				int y = Integer.parseInt(w[3]);
				int z = Integer.parseInt(w[4]);
				int r = Integer.parseInt(w[5]);
				// owner raid (default) or mobfarm: the event is RAID_/MOBFARM_PROTECT_BLOCKED like for a running farm
				String owner = w.length >= 7 && w[6].equals("mobfarm") ? "mobfarm" : "raid";
				FarmProtection.register("debug", List.of(new FarmZone(owner, "debug", ctx.dimension(), x, y, z, r, r)), () -> true);
				ctx.chat().reply(reply, "debug zone (" + owner + ") at " + x + " " + y + " " + z + " r=" + r);
				return true;
			}
			if (!w[1].equals("break") && !w[1].equals("place") || w.length != 5) {
				ctx.chat().reply(reply, "usage: debug break|place x y z, debug zone x y z r | clear");
				return true;
			}
			BlockPos pos = new BlockPos(Integer.parseInt(w[2]), Integer.parseInt(w[3]), Integer.parseInt(w[4]));
			if (job != null) {
				ctx.chat().reply(reply, "a debug action is still running");
				return true;
			}
			ensureTick();
			Vec3 c = Vec3.atCenterOf(pos);
			Direction face = w[1].equals("place") ? Direction.UP : Direction.getApproximateNearest(ctx.player().getEyePosition().subtract(c));
			Look.at(ctx.player(), w[1].equals("place") ? Vec3.atBottomCenterOf(pos.above()) : c);
			job = new Job(w[1].equals("break") ? Kind.BREAK : Kind.PLACE, pos, -1, "", face, FarmProtection.blockedEventCount());
			ctx.chat().reply(reply, "debug " + w[1] + " " + pos.toShortString());
		} catch (RuntimeException e) {
			ctx.chat().reply(reply, "debug: " + e);
		}
		return true;
	}

	private static void ensureTick() {
		if (!tickRegistered) {
			tickRegistered = true;
			ClientTickEvents.END_CLIENT_TICK.register(ProtectDebug::tick);
		}
	}

	private static void tick(Minecraft mc) {
		ticks++;
		Job j = job;
		if (j == null) {
			return;
		}
		try {
			if (mc.player == null || mc.level == null || mc.gameMode == null) {
				job = null;
				return;
			}
			String id = Ids.of(mc.level.getBlockState(j.pos()).getBlock());
			String above = Ids.of(mc.level.getBlockState(j.pos().above()).getBlock());
			if (j.started() < 0) {
				// the rotation set by the command reaches the server first; act one tick later
				job = new Job(j.kind(), j.pos(), ticks, j.kind() == Kind.BREAK ? id : above, j.face(), j.blockedAtStart());
				return;
			}
			boolean blocked = FarmProtection.blockedEventCount() > j.blockedAtStart();
			long age = ticks - j.started();
			FarmProtection.debugAction = true;
			try {
				if (j.kind() == Kind.BREAK) {
					if (j.before().equals("minecraft:air")) {
						finish("DEBUG_BREAK", j, "no_block");
					} else if (id.equals("minecraft:air")) {
						finish("DEBUG_BREAK", j, "broken");
					} else if (blocked) {
						mc.gameMode.stopDestroyBlock();
						finish("DEBUG_BREAK", j, "blocked");
					} else if (age > BREAK_TIMEOUT) {
						mc.gameMode.stopDestroyBlock();
						finish("DEBUG_BREAK", j, "timeout");
					} else if (age == 1) {
						mc.gameMode.startDestroyBlock(j.pos(), j.face());
					} else {
						mc.gameMode.continueDestroyBlock(j.pos(), j.face());
					}
				} else {
					if (age == 1) {
						mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND,
								new BlockHitResult(Vec3.atBottomCenterOf(j.pos().above()), Direction.UP, j.pos(), false));
					} else if (blocked) {
						finish("DEBUG_PLACE", j, "blocked");
					} else if (!above.equals(j.before())) {
						finish("DEBUG_PLACE", j, "placed");
					} else if (age > PLACE_CHECK) {
						finish("DEBUG_PLACE", j, "not_placed");
					}
				}
			} finally {
				FarmProtection.debugAction = false;
			}
		} catch (RuntimeException | LinkageError e) {
			job = null;
			Log.error("debug action failed", e);
		}
	}

	private static void finish(String event, Job j, String result) {
		job = null;
		Log.info("FARMBOT_EVENT " + event + " pos=" + j.pos().getX() + "," + j.pos().getY() + "," + j.pos().getZ() + " result=" + result);
	}
}
