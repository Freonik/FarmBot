package dev.farmbot.util;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.ToolPolicy;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One durability policy for every damageable item (tools, weapons, shears, shield, armor), see
 * {@link ToolPolicy}. Tracks warnings (TOOL_LOW once below 25 %, TOOL_RETIRED once at the threshold) and
 * keeps Baritone's single itemSaver threshold at the strictest per-tool value.
 */
public final class ToolGuard {
	private enum Level { OK, LOW, RETIRED }

	/** key "slot:item" -> last reported level. */
	private final Map<String, Level> reported = new HashMap<>();

	public static boolean isEnchanted(ItemStack s) {
		ItemEnchantments e = s.get(DataComponents.ENCHANTMENTS);
		return e != null && !e.isEmpty();
	}

	public static boolean hasMending(ItemStack s) {
		ItemEnchantments e = s.get(DataComponents.ENCHANTMENTS);
		if (e == null) {
			return false;
		}
		for (var holder : e.keySet()) {
			if (holder.is(Enchantments.MENDING)) {
				return true;
			}
		}
		return false;
	}

	public static int remaining(ItemStack s) {
		return InventoryUtil.remainingDurability(s);
	}

	/** True if the item may be used (not damageable, or above its threshold). */
	public static boolean usable(ItemStack s, ToolPolicy.Limits limits) {
		if (s.isEmpty() || !s.isDamageableItem()) {
			return true;
		}
		return ToolPolicy.usable(remaining(s), s.getMaxDamage(), isEnchanted(s), limits);
	}

	public static ToolPolicy.Tool describe(int slot, ItemStack s) {
		return new ToolPolicy.Tool(slot, Ids.of(s), s.isDamageableItem() ? remaining(s) : 0,
				s.isDamageableItem() ? s.getMaxDamage() : 0, isEnchanted(s));
	}

	/** Damageable items in inventory slots 0-35 and the offhand. */
	public static List<ToolPolicy.Tool> tools(BotContext ctx) {
		List<ToolPolicy.Tool> out = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && s.isDamageableItem()) {
				out.add(describe(i, s));
			}
		}
		ItemStack off = InventoryUtil.get(ctx.player(), InventoryUtil.OFFHAND_INDEX);
		if (!off.isEmpty() && off.isDamageableItem()) {
			out.add(describe(InventoryUtil.OFFHAND_INDEX, off));
		}
		return out;
	}

	/** Called every second while connected. */
	public void tick(BotContext ctx) {
		ToolPolicy.Limits limits = ctx.cfg().toolLimits();
		List<String> seen = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			check(ctx, "slot " + i, InventoryUtil.get(ctx.player(), i), limits, false, seen);
		}
		check(ctx, "offhand", InventoryUtil.get(ctx.player(), InventoryUtil.OFFHAND_INDEX), limits, false, seen);
		for (EquipmentSlot es : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
			check(ctx, es.name().toLowerCase(java.util.Locale.ROOT), ctx.player().getItemBySlot(es), limits, true, seen);
		}
		reported.keySet().retainAll(seen);
	}

	/**
	 * Every tick while FarmBot drives Baritone: keeps Baritone's single itemSaver threshold just high
	 * enough to exclude every retired breaking tool ({@link ToolPolicy#baritoneThreshold}), and stops a
	 * block break at once if a retired tool is in the hand anyway (per-tool limit enforced by FarmBot).
	 */
	public void tickBaritone(BotContext ctx) {
		ToolPolicy.Limits limits = ctx.cfg().toolLimits();
		BaritoneBridge.setItemSaverThreshold(ToolPolicy.baritoneThreshold(tools(ctx), limits));
		ItemStack held = ctx.player().getMainHandItem();
		if (ctx.mc().gameMode != null && ctx.mc().gameMode.isDestroying() && held.isDamageableItem() && !usable(held, limits)) {
			ctx.mc().gameMode.stopDestroyBlock();
			Log.info("stopped breaking with retired " + Ids.of(held) + " (" + remaining(held) + "/" + held.getMaxDamage() + ")");
		}
	}

	private void check(BotContext ctx, String where, ItemStack s, ToolPolicy.Limits limits, boolean armor, List<String> seen) {
		if (s.isEmpty() || !s.isDamageableItem()) {
			return;
		}
		String key = where + ":" + Ids.of(s);
		seen.add(key);
		int rem = remaining(s);
		int max = s.getMaxDamage();
		boolean ench = isEnchanted(s);
		Level now = !ToolPolicy.usable(rem, max, ench, limits) ? Level.RETIRED : ToolPolicy.low(rem, max) ? Level.LOW : Level.OK;
		Level before = reported.getOrDefault(key, Level.OK);
		reported.put(key, now);
		if (now.ordinal() <= before.ordinal()) {
			return; // nothing new (or repaired)
		}
		String name = Ids.shortId(Ids.of(s)).replace('_', ' ');
		String mending = hasMending(s) ? " (Mending: collect XP to repair it)" : "";
		if (now == Level.RETIRED) {
			Log.event(Events.Type.TOOL_RETIRED, Ids.of(s) + " " + rem + "/" + max + " armor=" + armor);
			ctx.chat().notifyOwners(name + " has " + rem + "/" + max + " durability left, "
					+ (armor ? "replace it soon (armor is not removed)" : "stopping using it") + mending);
		} else {
			Log.event(Events.Type.TOOL_LOW, Ids.of(s) + " " + rem + "/" + max);
			ctx.chat().notifyOwners(name + " is below 25% durability (" + rem + "/" + max + ")" + mending);
		}
	}

	/** Status text about worn tools, incl. Mending hints. */
	public static String wornSummary(BotContext ctx) {
		ToolPolicy.Limits limits = ctx.cfg().toolLimits();
		List<String> parts = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (s.isEmpty() || !s.isDamageableItem()) {
				continue;
			}
			int rem = remaining(s);
			if (!usable(s, limits) || ToolPolicy.low(rem, s.getMaxDamage())) {
				parts.add(Ids.shortId(Ids.of(s)) + " " + rem + "/" + s.getMaxDamage() + (usable(s, limits) ? "" : " RETIRED")
						+ (hasMending(s) ? " (Mending)" : ""));
			}
		}
		return parts.isEmpty() ? "" : "worn: " + String.join(", ", parts);
	}

	public void reset() {
		reported.clear();
	}

	/** Best usable pickaxe tier, honouring the per-tool threshold. */
	public static int bestUsablePickaxeTier(BotContext ctx) {
		int best = 0;
		ToolPolicy.Limits limits = ctx.cfg().toolLimits();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			int tier = s.isEmpty() ? 0 : ItemRanks.pickaxeTier(Ids.of(s));
			if (tier > best && usable(s, limits)) {
				best = tier;
			}
		}
		return best;
	}
}
