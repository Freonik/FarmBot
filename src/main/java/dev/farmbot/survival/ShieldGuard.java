package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.ToolGuard;
import dev.farmbot.util.UseKey;
import java.util.Comparator;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.projectile.ShulkerBullet;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/**
 * Blocks shulker bullets with the offhand shield: when a bullet comes within 8 blocks the shield goes up
 * and the bot faces the bullet; it goes down again a little after the last bullet. Runs every tick before
 * the survival modules (TotemKeeper decides whether the shield or a totem is in the offhand).
 */
public final class ShieldGuard {
	private static boolean up;
	private static long lastBullet = -1000;
	private static long lastShulker = -1000;

	private ShieldGuard() {
	}

	/** A shulker or one of its bullets was near in the last 10 seconds. */
	public static boolean shulkersNear(BotContext ctx) {
		return ctx.tick() - lastShulker < 20 * 10;
	}

	public static boolean isUp() {
		return up;
	}

	public static void tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (p == null || ctx.mc().gameMode == null) {
			return;
		}
		AABB around = p.getBoundingBox().inflate(20);
		if (!ctx.level().getEntitiesOfClass(Shulker.class, around, e -> e.isAlive()).isEmpty()) {
			lastShulker = ctx.tick();
		}
		ShulkerBullet bullet = ctx.level().getEntitiesOfClass(ShulkerBullet.class, p.getBoundingBox().inflate(8), e -> e.isAlive() && p.hasLineOfSight(e))
				.stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(p))).orElse(null);
		if (bullet != null) {
			lastBullet = ctx.tick();
			lastShulker = ctx.tick();
		}
		boolean canBlock = ctx.cfg().autoShield && p.getOffhandItem().is(Items.SHIELD)
				&& ToolGuard.usable(p.getOffhandItem(), ctx.cfg().toolLimits())
				&& !p.isFallFlying() && !dev.farmbot.seed.Flight.active && p.containerMenu == p.inventoryMenu;
		if (bullet != null && canBlock) {
			if (!up && !p.isUsingItem()) {
				ctx.mc().gameMode.useItem(p, InteractionHand.OFF_HAND);
				if (p.isUsingItem()) {
					UseKey.hold(ctx.mc());
					up = true;
					Log.info("shield: raised against a shulker bullet");
				}
			}
			if (up) {
				Look.at(p, bullet.position());
			}
		} else if (up && (!canBlock || ctx.tick() - lastBullet > 15)) {
			lower(ctx);
		}
	}

	public static void lower(BotContext ctx) {
		if (!up) {
			return;
		}
		up = false;
		UseKey.release(ctx.mc());
		LocalPlayer p = ctx.player();
		if (p != null && p.isUsingItem() && p.getUsedItemHand() == InteractionHand.OFF_HAND) {
			ctx.mc().gameMode.releaseUsingItem(p);
		}
	}

	/** A usable shield somewhere in the main inventory (index), or -1. */
	static int shieldSlot(BotContext ctx) {
		return InventoryUtil.find(ctx.player(), s -> s.is(Items.SHIELD) && ToolGuard.usable(s, ctx.cfg().toolLimits()));
	}
}
