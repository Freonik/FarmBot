package dev.farmbot.mobfarm;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.ToolPolicy;
import dev.farmbot.survival.Threats;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.SweepGuard;
import dev.farmbot.util.ToolGuard;
import dev.farmbot.xp.XpCombat;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Mob-farm rules for the shared stand-still melee ({@link XpCombat}): targets by {@link MobFarmRules#attackable}
 * (in reach and visible), weapons by {@link MobWeapons} (Looting preferred), sweep check that also protects
 * mobs the farm must not anger, and aim points that never look at the eyes of an enderman other than the
 * target ({@link EnderSafety}).
 */
final class MobFarmCombat implements XpCombat.Rules {
	/** Entity query radius (attack reach is about 3 blocks). */
	static final double SCAN_RADIUS = 6.0;
	/** Aim heights (fraction of the target's height): body centre first, then lower. */
	private static final double[] AIM_HEIGHTS = {0.5, 0.25, 0.1};

	private final boolean attackEndermen;
	private final boolean goldFarm;
	private final Consumer<LivingEntity> onHit;
	private long headsTick = Long.MIN_VALUE;
	private final List<Integer> headIds = new ArrayList<>();
	private final List<EnderSafety.V> heads = new ArrayList<>();

	MobFarmCombat(boolean attackEndermen, boolean goldFarm, Consumer<LivingEntity> onHit) {
		this.attackEndermen = attackEndermen;
		this.goldFarm = goldFarm;
		this.onHit = onHit;
	}

	static boolean isEnderman(Entity e) {
		return MobFarmRules.ENDERMAN.equals(XpCombat.typeId(e));
	}

	static MobFarmRules.Candidate candidate(LivingEntity e, LivingEntity self) {
		boolean aggressive = e instanceof Mob m && m.isAggressive() || self != null && self.getLastHurtByMob() == e
				|| e instanceof Enderman em && em.isCreepy();
		boolean owned = e instanceof OwnableEntity o && o.getOwnerReference() != null;
		boolean leashed = e instanceof Leashable l && l.isLeashed();
		return new MobFarmRules.Candidate(XpCombat.typeId(e), e.isAlive() && !e.isRemoved(), e instanceof Enemy,
				Threats.neutralUntilProvoked(e), aggressive, e instanceof Player, e.hasCustomName(), owned, leashed);
	}

	boolean attackable(Entity e, LivingEntity self) {
		return e instanceof LivingEntity le && MobFarmRules.attackable(candidate(le, self), attackEndermen, goldFarm);
	}

	@Override
	public LivingEntity target(BotContext ctx) {
		var p = ctx.player();
		List<Entity> found = new ArrayList<>(ctx.level().getEntities(p, p.getBoundingBox().inflate(SCAN_RADIUS),
				e -> e instanceof LivingEntity && e.isAlive() && !e.isRemoved()));
		found.sort(Comparator.comparingDouble(e -> e.distanceToSqr(p)));
		for (Entity e : found) {
			LivingEntity le = (LivingEntity) e;
			if (attackable(le, p) && XpCombat.hittable(p, le) && aim(ctx, le) != null) {
				return le;
			}
		}
		return null;
	}

	@Override
	public int weapon(BotContext ctx, boolean allowSwords) {
		return weaponSlot(ctx, allowSwords);
	}

	/** Best usable weapon slot (0-35), Looting preferred among similar ones; -1 = bare hands. */
	static int weaponSlot(BotContext ctx, boolean allowSwords) {
		List<MobWeapons.Weapon> ws = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && s.isDamageableItem()) {
				ToolPolicy.Tool t = ToolGuard.describe(i, s);
				ws.add(new MobWeapons.Weapon(i, t.itemId(), t.remaining(), t.maxDurability(), t.enchanted(), hasLooting(s)));
			}
		}
		return MobWeapons.choose(ws, ctx.cfg().toolLimits(), allowSwords);
	}

	static boolean hasLooting(ItemStack s) {
		ItemEnchantments e = s.get(DataComponents.ENCHANTMENTS);
		if (e == null) {
			return false;
		}
		for (var holder : e.keySet()) {
			if (holder.is(Enchantments.LOOTING)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public Vec3 aim(BotContext ctx, LivingEntity t) {
		Vec3 eye = ctx.player().getEyePosition();
		EnderSafety.V from = new EnderSafety.V(eye.x, eye.y, eye.z);
		List<EnderSafety.V> others = headsExcept(ctx, t.getId());
		for (double f : AIM_HEIGHTS) {
			Vec3 a = new Vec3(t.getX(), t.getY() + t.getBbHeight() * f, t.getZ());
			if (EnderSafety.safeAim(from, new EnderSafety.V(a.x, a.y, a.z), others)) {
				return a;
			}
		}
		return null; // every aim point would look an enderman in the eyes: not now
	}

	@Override
	public boolean sweepUnsafe(BotContext ctx, LivingEntity t) {
		return SweepGuard.wouldSweepBystanders(ctx, t, e -> attackable(e, ctx.player()));
	}

	@Override
	public String eventSuffix() {
		return " mobfarm=true";
	}

	@Override
	public void onAttack(BotContext ctx, LivingEntity t) {
		onHit.accept(t);
	}

	/** Idle rotation {yaw, pitch}: at the ground, never into an enderman's eyes. */
	float[] idleLook(BotContext ctx) {
		Vec3 eye = ctx.player().getEyePosition();
		return EnderSafety.idleLook(new EnderSafety.V(eye.x, eye.y, eye.z), ctx.player().getYRot(), headsExcept(ctx, Integer.MIN_VALUE));
	}

	/** Eye positions of the endermen within {@link EnderSafety#RANGE} (one entity query per tick), except one id. */
	private List<EnderSafety.V> headsExcept(BotContext ctx, int exceptId) {
		if (headsTick != ctx.tick()) {
			headsTick = ctx.tick();
			headIds.clear();
			heads.clear();
			var p = ctx.player();
			for (Entity e : ctx.level().getEntities(p, p.getBoundingBox().inflate(EnderSafety.RANGE),
					x -> x.isAlive() && !x.isRemoved() && isEnderman(x))) {
				headIds.add(e.getId());
				heads.add(new EnderSafety.V(e.getX(), e.getEyeY(), e.getZ()));
			}
		}
		if (!headIds.contains(exceptId)) {
			return heads;
		}
		List<EnderSafety.V> out = new ArrayList<>(heads.size());
		for (int i = 0; i < heads.size(); i++) {
			if (headIds.get(i) != exceptId) {
				out.add(heads.get(i));
			}
		}
		return out;
	}
}
