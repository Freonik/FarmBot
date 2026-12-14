package dev.farmbot.xp;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;
import dev.farmbot.survival.Threats;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.SweepGuard;
import dev.farmbot.util.ToolGuard;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Stand-still melee at the xp spot with DefendModule's rules: best usable weapon by
 * {@link ToolPolicy#chooseWeapon} (never a retired tool, no sword while its sweep could hit bystanders -
 * then an axe or bare hands), attack only at >= 90 % attack strength, and only one tick after turning to
 * the target. Never moves the bot.
 */
final class XpCombat {
	/** Same as DefendModule. */
	static final float MIN_ATTACK_STRENGTH = 0.9f;
	/** Entity query radius (attack reach is about 3 blocks). */
	static final double SCAN_RADIUS = 6.0;

	private int aimedId = -1;
	private long aimedSince;

	/**
	 * Monster/Enemy types only (neutral mobs only while aggressive or after they hurt the bot, see
	 * {@link Threats#isHostile}); never players, named, owned (tamed) or leashed mobs.
	 */
	static boolean attackable(Entity e, LivingEntity self) {
		if (!Threats.isHostile(e, self) || e instanceof Player || e.hasCustomName()) {
			return false;
		}
		if (e instanceof OwnableEntity o && o.getOwnerReference() != null) {
			return false;
		}
		return !(e instanceof Leashable l && l.isLeashed());
	}

	/** In attack reach and visible (same test as DefendModule). */
	static boolean hittable(LocalPlayer p, LivingEntity t) {
		return p.isWithinEntityInteractionRange(t, 0.0) && p.hasLineOfSight(t);
	}

	/** Nearest attackable mob that can be hit from where the bot stands, or null. */
	static LivingEntity target(BotContext ctx) {
		for (LivingEntity e : Threats.near(ctx, SCAN_RADIUS)) {
			if (attackable(e, ctx.player()) && hittable(ctx.player(), e)) {
				return e;
			}
		}
		return null;
	}

	/** Best usable weapon slot (0-35) or -1 (DefendModule's choice). */
	static int bestWeapon(BotContext ctx, boolean allowSwords) {
		List<ToolPolicy.Tool> tools = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && s.isDamageableItem()) {
				tools.add(ToolGuard.describe(i, s));
			}
		}
		return ToolPolicy.chooseWeapon(tools, ctx.cfg().toolLimits(), allowSwords);
	}

	void reset() {
		aimedId = -1;
	}

	/**
	 * Fights the nearest attackable mob in reach without moving.
	 *
	 * @return true if a target is engaged (turning, waiting for the cooldown or hitting)
	 */
	boolean tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		LivingEntity t = target(ctx);
		if (t == null) {
			aimedId = -1;
			return false;
		}
		boolean sweep = SweepGuard.wouldSweepBystanders(ctx, t);
		int slot = bestWeapon(ctx, !sweep);
		if (slot >= 0) {
			if (p.getInventory().getSelectedSlot() != slot) {
				InventoryUtil.select(ctx.mc(), p, slot);
			}
		} else {
			bareHands(ctx);
		}
		Look.at(p, new Vec3(t.getX(), t.getY() + t.getBbHeight() * 0.5, t.getZ()));
		if (aimedId != t.getId()) {
			aimedId = t.getId();
			aimedSince = ctx.tick();
			return true; // the rotation reaches the server with the next player tick: hit next tick at the earliest
		}
		if (ctx.tick() <= aimedSince || p.getAttackStrengthScale(0.5f) < MIN_ATTACK_STRENGTH) {
			return true;
		}
		ItemStack held = p.getMainHandItem();
		if (held.isDamageableItem() && !ToolGuard.usable(held, ctx.cfg().toolLimits())) {
			return true; // never hit with a retired tool (the switch above happens first)
		}
		if (sweep && ItemRanks.isSword(Ids.of(held))) {
			return true;
		}
		ctx.mc().gameMode.attack(p, t);
		p.swing(InteractionHand.MAIN_HAND, held.getAttackAnimation(), false);
		p.connection.send(ServerboundPunchPacket.INSTANCE);
		ctx.bot().stats().attacks++;
		Log.event(Events.Type.ATTACKED, typeId(t) + " id=" + t.getId() + " hp=" + Math.round(t.getHealth())
				+ " weapon=" + (held.isEmpty() ? "hand" : Ids.shortId(Ids.of(held))) + " xp=true");
		return true;
	}

	/** Like DefendModule: switch away from a damageable item to an empty / non-damageable hotbar slot. */
	private static void bareHands(BotContext ctx) {
		LocalPlayer p = ctx.player();
		ItemStack held = p.getMainHandItem();
		if (held.isEmpty() || !held.isDamageableItem()) {
			return;
		}
		for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
			ItemStack s = InventoryUtil.get(p, h);
			if (s.isEmpty() || !s.isDamageableItem()) {
				p.getInventory().setSelectedSlot(h);
				return;
			}
		}
	}

	static String typeId(Entity t) {
		var key = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(t.getType());
		return key == null ? "unknown" : key.toString();
	}
}
