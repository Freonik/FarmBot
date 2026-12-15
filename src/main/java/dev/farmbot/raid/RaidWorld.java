package dev.farmbot.raid;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.BossEvent;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.OminousBottleAmplifier;
import net.minecraft.world.phys.AABB;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Client-side reads for the raid farm: raid boss bar, omen effects, raiders, bottles. */
final class RaidWorld {
	/** Raiders this far from the spot count as "near" (raid farms are large). */
	static final double RAIDER_RADIUS = 32;

	private static Field eventsField;
	private static boolean eventsFieldFailed;

	private RaidWorld() {
	}

	/** The raid boss bar the client shows (any raid bar; victory/defeat win over active). */
	static RaidLogic.Bar bar(Minecraft mc) {
		List<String> keys = new ArrayList<>();
		for (BossEvent e : bossEvents(mc)) {
			collectKeys(e.getName(), keys, 0);
		}
		return RaidLogic.bar(keys);
	}

	/**
	 * The boss bars currently shown. BossHealthOverlay keeps them in a private map (26.4: {@code events});
	 * it is found by type, so a rename does not break it. Empty if it cannot be read.
	 */
	@SuppressWarnings("unchecked")
	static Collection<? extends BossEvent> bossEvents(Minecraft mc) {
		try {
			BossHealthOverlay overlay = mc.gui.hud.getBossOverlay();
			if (overlay == null || eventsFieldFailed) {
				return List.of();
			}
			if (eventsField == null) {
				for (Field f : BossHealthOverlay.class.getDeclaredFields()) {
					if (Map.class.isAssignableFrom(f.getType())) {
						f.setAccessible(true);
						eventsField = f;
						break;
					}
				}
				if (eventsField == null) {
					eventsFieldFailed = true;
					Log.warn("raid: cannot read the boss bars (no map field) - raid start/end from raiders only");
					return List.of();
				}
			}
			Object m = eventsField.get(overlay);
			if (!(m instanceof Map<?, ?> map)) {
				return List.of();
			}
			List<BossEvent> out = new ArrayList<>();
			for (Object v : List.copyOf(map.values())) {
				if (v instanceof BossEvent be) {
					out.add(be);
				}
			}
			return out;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			if (!eventsFieldFailed) {
				eventsFieldFailed = true;
				Log.error("raid: cannot read the boss bars - raid start/end from raiders only", e);
			}
			return List.of();
		}
	}

	/** Translation keys of a component, its siblings and translatable arguments. */
	static void collectKeys(Component c, List<String> out, int depth) {
		if (c == null || depth > 8) {
			return;
		}
		if (c.getContents() instanceof TranslatableContents tc) {
			out.add(tc.getKey());
			for (Object arg : tc.getArgs()) {
				if (arg instanceof Component ac) {
					collectKeys(ac, out, depth + 1);
				}
			}
		}
		for (Component s : c.getSiblings()) {
			collectKeys(s, out, depth + 1);
		}
	}

	static RaidLogic.Omen omen(LocalPlayer p) {
		if (p.hasEffect(MobEffects.RAID_OMEN)) {
			return RaidLogic.Omen.RAID;
		}
		return p.hasEffect(MobEffects.BAD_OMEN) ? RaidLogic.Omen.BAD : RaidLogic.Omen.NONE;
	}

	/** False once the boss bars could not be read (then the raid end is counted from the last raider). */
	static boolean barReadable() {
		return !eventsFieldFailed;
	}

	static boolean hero(LocalPlayer p) {
		return p.hasEffect(MobEffects.HERO_OF_THE_VILLAGE);
	}

	static RaidLogic.Kind kind(Entity e) {
		if (e instanceof Raider) {
			return RaidLogic.Kind.RAIDER;
		}
		if (e instanceof Vex) {
			return RaidLogic.Kind.VEX;
		}
		if (e instanceof AbstractVillager) {
			return RaidLogic.Kind.VILLAGER;
		}
		if (e instanceof IronGolem) {
			return RaidLogic.Kind.GOLEM;
		}
		if (e instanceof Player) {
			return RaidLogic.Kind.PLAYER;
		}
		return RaidLogic.Kind.OTHER;
	}

	static boolean owned(Entity e) {
		return e instanceof TamableAnimal t && t.isTame();
	}

	/** Raid target for the fight rules (raider or vex, not named, not tamed). */
	static boolean isTarget(Entity e) {
		return e instanceof LivingEntity le && le.isAlive() && RaidLogic.attackable(
				new RaidLogic.Candidate(e.getId(), kind(e), e.hasCustomName(), owned(e), false, 0));
	}

	/** Living raiders and vexes within {@link #RAIDER_RADIUS} of the spot. */
	static List<LivingEntity> raidersNear(BotContext ctx, BlockPos spot) {
		AABB box = new AABB(spot).inflate(RAIDER_RADIUS);
		return ctx.level().getEntitiesOfClass(LivingEntity.class, box,
				e -> e.isAlive() && (e instanceof Raider || e instanceof Vex)
						&& e.distanceToSqr(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5) <= RAIDER_RADIUS * RAIDER_RADIUS);
	}

	/** Ominous bottles in inventory slots 0-35 with their level (amplifier + 1). */
	static List<RaidLogic.Bottle> bottles(LocalPlayer p) {
		List<RaidLogic.Bottle> out = new ArrayList<>();
		for (int i = 0; i < 36; i++) {
			ItemStack s = p.getInventory().getItem(i);
			if (!s.isEmpty() && dev.farmbot.util.Ids.of(s).equals("minecraft:ominous_bottle")) {
				OminousBottleAmplifier a = s.get(DataComponents.OMINOUS_BOTTLE_AMPLIFIER);
				int level = a == null ? 1 : Math.max(1, Math.min(5, a.value() + 1));
				for (int n = 0; n < s.getCount(); n++) {
					out.add(new RaidLogic.Bottle(i, level));
				}
			}
		}
		return out;
	}
}
