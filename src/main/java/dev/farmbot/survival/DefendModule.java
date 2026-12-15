package dev.farmbot.survival;

import dev.farmbot.task.SpotHolder;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import dev.farmbot.util.SweepGuard;
import dev.farmbot.util.UseKey;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;


/**
 * Melee defence: picks the nearest hostile within {@code defendRadius} (wider right after taking
 * damage), equips the best weapon, faces it and attacks only when the attack cooldown is (almost)
 * full. Raises an offhand shield while waiting for the cooldown. Backs away from creepers that are
 * about to explode or when no good weapon is available.
 */
public final class DefendModule implements SurvivalModule {
	private static final float MIN_ATTACK_STRENGTH = 0.9f;
	private static final double HURT_RADIUS = 8;
	private static final int APPROACH_REPATH = 10;

	private LivingEntity target;
	private long lastPath = -1000;
	private boolean shieldUp;
	private String mode = "";
	/** entity id -> tick until which it is ignored (unreachable targets). */
	private final java.util.Map<Integer, Long> ignored = new java.util.HashMap<>();
	private int engagedId = -1;
	private long engagedSince;
	private long lastHit;
	private static final int GIVE_UP_TICKS = 200;
	private static final int MAX_CREEPER_CYCLES = 4;
	private int aimedId = -1;
	private long aimedSince;
	private int creeperId = -1;
	private int creeperCycles;
	private boolean creeperEvading;
	private static final int IGNORE_TICKS = 600;

	@Override
	public String name() {
		return "defend";
	}

	@Override
	public int priority() {
		return 90;
	}

	private double radius(BotContext ctx) {
		return ctx.player().hurtTime > 0 ? Math.max(HURT_RADIUS, ctx.cfg().defendRadius) : ctx.cfg().defendRadius;
	}

	/** Unarmoured at a farm with raiders around and no farm task (e.g. after respawning): leave, never fight. */
	private boolean leaving;
	private java.util.List<BlockPos> leaveFrom = java.util.List.of();

	@Override
	public boolean wantsControl(BotContext ctx) {
		if (!ctx.cfg().fightBack || ctx.player().isSpectator()) {
			return false;
		}
		leaving = false;
		var p = ctx.player();
		if (p.getArmorValue() <= 0 && dev.farmbot.protect.FarmProtection.nearAnyZone(ctx)) {
			java.util.List<BlockPos> raiders = new java.util.ArrayList<>();
			for (LivingEntity e : Threats.near(ctx, 16)) {
				if (dev.farmbot.raid.RaidTask.isRaider(e)) {
					raiders.add(e.blockPosition());
				}
			}
			if (dev.farmbot.raid.RaidCombatLogic.leaveFarm(p.getArmorValue(), true, SpotHolder.protectsSpotNow(ctx), raiders.size())) {
				leaving = true;
				leaveFrom = raiders;
				return true;
			}
		}
		ignored.values().removeIf(until -> until < ctx.tick());
		target = null;
		for (LivingEntity e : Threats.near(ctx, radius(ctx))) {
			// a spot-holding task fights some mobs itself (breezes, raiders); the xp mob farm guard
			// handles mobs that cannot be hit from the xp spot (walking there would leave the spot)
			if (SpotHolder.defendShouldIgnore(ctx, e)) {
				continue;
			}
			if (!ignored.containsKey(e.getId())) {
				target = e;
				break;
			}
		}
		if (target != null && target.getId() != engagedId) {
			engagedId = target.getId();
			engagedSince = ctx.tick();
			lastHit = ctx.tick();
		}
		return target != null;
	}

	private static SpotHolder spotHolder(BotContext ctx) {
		return ctx.bot().tasks().current() instanceof SpotHolder h ? h : null;
	}

	/** The current spot-holding task while it limits movement (breeze area, raid/mob farm), else null. */
	private static SpotHolder constrained(BotContext ctx) {
		SpotHolder h = spotHolder(ctx);
		return h != null && h.constrainsMovement(ctx) ? h : null;
	}

	@Override
	public void onGainControl(BotContext ctx) {
		BaritoneBridge.cancelAll();
		lastPath = -1000;
	}

	@Override
	public void tickControl(BotContext ctx) {
		if (leaving) {
			// no armour (respawned) next to a raid: walk home / away (no breaking near the farm), never fight
			lowerShield(ctx);
			mode = "leaving the farm (no armour)";
			if (ctx.tick() - lastPath >= 40) {
				lastPath = ctx.tick();
				var h = ctx.cfg().home;
				if (h != null && ctx.inHomeDimension()) {
					BaritoneBridge.goNear(new BlockPos(h.x(), h.y(), h.z()), 2);
				} else {
					BaritoneBridge.runAway(48, leaveFrom.toArray(BlockPos[]::new));
				}
			}
			return;
		}
		LivingEntity t = target;
		if (t == null || !t.isAlive()) {
			return;
		}
		var p = ctx.player();
		if (ctx.tick() - Math.max(engagedSince, lastHit) > GIVE_UP_TICKS) {
			// could not land a hit for 10 s: probably unreachable (behind a wall, flying...)
			ignored.put(t.getId(), ctx.tick() + IGNORE_TICKS);
			Log.info("giving up on unreachable " + typeId(t) + " id=" + t.getId());
			return;
		}
		int weaponSlot = bestWeapon(ctx, !SweepGuard.wouldSweepBystanders(ctx, t));
		String weaponId = weaponSlot >= 0 ? Ids.of(InventoryUtil.get(p, weaponSlot)) : "";
		boolean goodWeapon = ItemRanks.isGoodWeapon(weaponId);

		if (weaponSlot >= 0 && p.getInventory().getSelectedSlot() != weaponSlot) {
			InventoryUtil.select(ctx.mc(), p, weaponSlot);
		} else if (weaponSlot < 0) {
			ItemStack held = p.getMainHandItem();
			if (held.isDamageableItem() && !dev.farmbot.util.ToolGuard.usable(held, ctx.cfg().toolLimits())) {
				// never hit with a retired tool: switch to an empty / non-damageable hotbar slot (bare hands)
				for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
					ItemStack s = InventoryUtil.get(p, h);
					if (s.isEmpty() || !s.isDamageableItem()) {
						p.getInventory().setSelectedSlot(h);
						break;
					}
				}
			}
		}
		Vec3 aim = new Vec3(t.getX(), t.getY() + t.getBbHeight() * 0.5, t.getZ());
		Look.at(p, aim);
		if (aimedId != t.getId()) {
			aimedId = t.getId();
			aimedSince = ctx.tick();
		}
		// The rotation is sent to the server during the next player tick: never hit in the tick we turned.
		boolean aimed = ctx.tick() > aimedSince;
		boolean inReach = p.isWithinEntityInteractionRange(t, 0.0) && p.hasLineOfSight(t);
		boolean ready = p.getAttackStrengthScale(0.5f) >= MIN_ATTACK_STRENGTH;

		if (t instanceof Creeper c) {
			if (creeperId != c.getId()) {
				creeperId = c.getId();
				creeperCycles = 0;
				creeperEvading = false;
			}
			// A hit knocks the creeper back and interrupts its fuse, so hit whenever possible.
			if (inReach && aimed && ready && handSafe(ctx)) {
				attack(ctx, t, weaponId);
				return;
			}
			boolean evade = c.getSwelling(1.0f) > 0.0f || c.getSwellDir() > 0 || !goodWeapon;
			if (evade && !creeperEvading && ++creeperCycles > MAX_CREEPER_CYCLES) {
				ignored.put(c.getId(), ctx.tick() + IGNORE_TICKS);
				Log.warn("creeper id=" + c.getId() + ": gave up after " + MAX_CREEPER_CYCLES
						+ " approach/evade cycles; ignoring it for " + IGNORE_TICKS / 20 + "s");
				ctx.chat().notifyOwners("A creeper keeps chasing me and I cannot kill it safely; ignoring it for a while.");
				return;
			}
			creeperEvading = evade;
			if (evade) {
				lowerShield(ctx);
				mode = "evading creeper (" + creeperCycles + "/" + MAX_CREEPER_CYCLES + ")";
				if (ctx.tick() - lastPath >= APPROACH_REPATH) {
					lastPath = ctx.tick();
					SpotHolder area = constrained(ctx);
					if (area == null) {
						BaritoneBridge.runAway(8, c.blockPosition());
					} else {
						// farm/breeze area: only to a cell the task allows (safe ground, the farm spot)
						BlockPos away = area.evadeCell(ctx, c.blockPosition());
						if (away != null) {
							BaritoneBridge.goTo(away);
						} else if (area.mayRunAway()) {
							BaritoneBridge.runAway(8, c.blockPosition()); // an explosion is worse than a ledge
						} else if (BaritoneBridge.isPathing()) {
							BaritoneBridge.cancelAll();
						}
					}
				}
				return;
			}
		}

		if (!inReach) {
			SpotHolder area = constrained(ctx);
			if (area != null) {
				// spot-holding task: approach only onto a cell it allows (breeze: safe ground), else stay
				if (ctx.tick() - lastPath >= APPROACH_REPATH) {
					lastPath = ctx.tick();
					BlockPos cell = area.approachCell(ctx, t.position());
					if (cell != null) {
						BaritoneBridge.goTo(cell);
					} else if (BaritoneBridge.isPathing()) {
						BaritoneBridge.cancelAll();
					}
					mode = (cell != null ? "approaching " : "waiting on safe ground for ") + Ids.shortId(typeId(t));
				}
				raiseShield(ctx);
				return;
			}
			lowerShield(ctx);
			mode = "approaching " + Ids.shortId(typeId(t));
			if (ctx.tick() - lastPath >= APPROACH_REPATH) {
				lastPath = ctx.tick();
				BaritoneBridge.goNear(t.blockPosition(), 1);
			}
			return;
		}
		if (BaritoneBridge.isPathing()) {
			BaritoneBridge.cancelAll();
		}
		if (ready && aimed && handSafe(ctx)) {
			attack(ctx, t, weaponId);
		} else {
			raiseShield(ctx);
		}
	}

	/**
	 * The held item may be used to hit: not a retired tool, and not a sword while its sweep would hit
	 * bystanders (animals, named/tamed mobs, players) - then the bot switches to bare hands first.
	 */
	private boolean handSafe(BotContext ctx) {
		var p = ctx.player();
		ItemStack held = p.getMainHandItem();
		if (held.isDamageableItem() && !dev.farmbot.util.ToolGuard.usable(held, ctx.cfg().toolLimits())) {
			return false;
		}
		if (target != null && ItemRanks.isSword(Ids.of(held)) && SweepGuard.wouldSweepBystanders(ctx, target)) {
			for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
				ItemStack s = InventoryUtil.get(p, h);
				if (s.isEmpty() || !s.isDamageableItem()) {
					p.getInventory().setSelectedSlot(h);
					break;
				}
			}
			return false;
		}
		return true;
	}

	private void attack(BotContext ctx, LivingEntity t, String weaponId) {
		var p = ctx.player();
		lowerShield(ctx);
		mode = "fighting " + Ids.shortId(typeId(t));
		ItemStack weapon = p.getMainHandItem();
		ctx.mc().gameMode.attack(p, t);
		swing(p, weapon);
		ctx.bot().stats().attacks++;
		lastHit = ctx.tick();
		Log.event(Events.Type.ATTACKED, typeId(t) + " id=" + t.getId() + " hp=" + Math.round(t.getHealth())
				+ " weapon=" + (weaponId.isEmpty() ? "hand" : Ids.shortId(weaponId)));
	}

	private static String typeId(LivingEntity t) {
		var key = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(t.getType());
		return key == null ? "unknown" : key.toString();
	}

	/** Same as vanilla Minecraft.startAttack after an entity hit: local swing + punch packet. */
	private static void swing(net.minecraft.client.player.LocalPlayer p, ItemStack weapon) {
		p.swing(InteractionHand.MAIN_HAND, weapon.getAttackAnimation(), false);
		p.connection.send(ServerboundPunchPacket.INSTANCE);
	}

	/** Best usable (not retired) weapon slot in inventory 0-35, or -1 for bare hands. */
	private static int bestWeapon(BotContext ctx, boolean allowSwords) {
		var tools = new java.util.ArrayList<dev.farmbot.logic.ToolPolicy.Tool>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && s.isDamageableItem()) {
				tools.add(dev.farmbot.util.ToolGuard.describe(i, s));
			}
		}
		return dev.farmbot.logic.ToolPolicy.chooseWeapon(tools, ctx.cfg().toolLimits(), allowSwords);
	}

	private void raiseShield(BotContext ctx) {
		var p = ctx.player();
		if (shieldUp || p.getOffhandItem().getItem() != Items.SHIELD
				|| !dev.farmbot.util.ToolGuard.usable(p.getOffhandItem(), ctx.cfg().toolLimits())) {
			return;
		}
		if (p.isUsingItem()) {
			return;
		}
		ctx.mc().gameMode.useItem(p, InteractionHand.OFF_HAND);
		if (p.isUsingItem()) {
			UseKey.hold(ctx.mc());
			shieldUp = true;
			mode = "blocking";
		}
	}

	private void lowerShield(BotContext ctx) {
		if (shieldUp) {
			shieldUp = false;
			UseKey.release(ctx.mc());
			if (ctx.player().isUsingItem()) {
				ctx.mc().gameMode.releaseUsingItem(ctx.player());
			}
		}
	}

	@Override
	public void onLoseControl(BotContext ctx) {
		lowerShield(ctx);
		BaritoneBridge.cancelAll();
		target = null;
	}

	@Override
	public void reset() {
		target = null;
		ignored.clear();
		engagedId = -1;
		aimedId = -1;
		creeperId = -1;
		creeperCycles = 0;
		shieldUp = false;
		mode = "";
	}

	@Override
	public String describe() {
		return "defend: " + mode;
	}
}
