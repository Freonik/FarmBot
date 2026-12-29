package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.seed.Flight;
import dev.farmbot.util.InventoryUtil;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Items;

import java.util.Set;

/**
 * Falling into the void (nothing solid anywhere below): put the elytra on, fire a rocket and fly
 * back to the last solid ground. Runs whatever the bot is doing, except during a planned flight.
 */
public final class VoidRescue {
	private static BlockPos lastGround;
	private static Flight rescue;
	private static int tries;

	private VoidRescue() {}

	public static boolean rescuing() {
		return rescue != null;
	}

	/** @return true while a rescue flight has control (the work task stays suspended) */
	public static boolean tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (rescue != null) {
			Flight.Result r = rescue.tick(ctx);
			if (r == Flight.Result.RUNNING) {
				return true;
			}
			rescue = null;
			ctx.chat().notifyOwners(r == Flight.Result.DONE ? "Saved myself from the void with the elytra - back on solid ground"
					: "Void rescue failed: " + Flight.lastMessage());
			return false;
		}
		if (Flight.active) {
			return false;
		}
		if (p.onGround() && solidBelow(p, 2)) {
			lastGround = p.blockPosition();
			tries = 0;
			return false;
		}
		if (p.getDeltaMovement().y > -0.4 || p.fallDistance < 4 || lastGround == null || tries >= 3 || solidBelow(p, 512)) {
			return false;
		}
		boolean elytra = Flight.goodElytra(p.getItemBySlot(EquipmentSlot.CHEST)) || InventoryUtil.find(p, Flight::goodElytra) >= 0;
		if (!elytra || InventoryUtil.count(p, Set.of(Items.FIREWORK_ROCKET)) < 1) {
			return false;
		}
		tries++;
		BlockPos home = lastGround;
		Log.info("void rescue: falling at " + p.blockPosition().toShortString() + " - flying back to " + home.toShortString());
		ctx.chat().notifyOwners("Falling into the void - opening the elytra, flying back to " + home.getX() + " " + home.getY() + " " + home.getZ());
		dev.farmbot.util.BaritoneBridge.cancelAll();
		rescue = Flight.rescue(home.getX(), home.getZ(), home.getY() + 20, home.below());
		return rescue.tick(ctx) == Flight.Result.RUNNING || clear();
	}

	private static boolean clear() {
		rescue = null;
		return false;
	}

	/** Anything solid in the column below the player within {@code depth} blocks. */
	private static boolean solidBelow(LocalPlayer p, int depth) {
		var level = p.level();
		BlockPos.MutableBlockPos m = p.blockPosition().mutable();
		int stop = Math.max(level.getMinY(), m.getY() - depth);
		for (int y = m.getY() - 1; y >= stop; y--) {
			m.setY(y);
			if (!level.getBlockState(m).getCollisionShape(level, m).isEmpty()) {
				return true;
			}
		}
		return false;
	}
}
