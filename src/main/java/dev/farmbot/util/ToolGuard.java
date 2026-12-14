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

	public static boolean hasSilkTouch(ItemStack s) {
		ItemEnchantments e = s.get(DataComponents.ENCHANTMENTS);
		if (e == null) {
			return false;
		}
		for (var holder : e.keySet()) {
			if (holder.is(Enchantments.SILK_TOUCH)) {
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
		List<ToolPolicy.Tool> all = tools(ctx);
		boolean retired = ToolPolicy.anyRetired(all, limits);
		// while a retired tool exists Baritone may not move tools itself (it would pull the retired one back)
		BaritoneBridge.setAllowInventory(!retired);
		if (retired && ctx.tick() % 10 == 0) {
			rearrange(ctx, all, limits);
		}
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

	/**
	 * One inventory move per call: a retired tool out of the hotbar, or the best healthy tool of a class
	 * into it, so Baritone's single itemSaver threshold never blocks a healthy tool.
	 */
	private static void rearrange(BotContext ctx, List<ToolPolicy.Tool> all, ToolPolicy.Limits limits) {
		var p = ctx.player();
		if (!InventoryUtil.canClick(p) || ctx.mc().gameMode == null || ctx.mc().gameMode.isDestroying() || p.isUsingItem()) {
			return;
		}
		int id = p.inventoryMenu.containerId;
		List<Integer> stash = ToolPolicy.stashFromHotbar(all, limits);
		if (!stash.isEmpty() && InventoryUtil.freeSlots(p) > 0) {
			int slot = stash.get(0);
			ctx.mc().gameMode.handleContainerInput(id, InventoryUtil.menuSlot(slot), 0,
					net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, p);
			Log.info("moved retired " + Ids.of(InventoryUtil.get(p, slot)) + " out of the hotbar");
			return;
		}
		for (int from : ToolPolicy.bringToHotbar(all, limits)) {
			int to = freeHotbarSlot(ctx, limits);
			if (to >= 0) {
				ctx.mc().gameMode.handleContainerInput(id, InventoryUtil.menuSlot(from), to,
						net.minecraft.world.inventory.ContainerInput.SWAP, p);
				return;
			}
		}
	}

	/** Empty hotbar slot, else one without a usable breaking tool or weapon/food; -1 if none. */
	private static int freeHotbarSlot(BotContext ctx, ToolPolicy.Limits limits) {
		int fallback = -1;
		for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
			ItemStack s = InventoryUtil.get(ctx.player(), h);
			if (s.isEmpty()) {
				return h;
			}
			String id = Ids.of(s);
			boolean keep = ItemRanks.isBreakingTool(id) && usable(s, limits) || s.has(DataComponents.FOOD) || ItemRanks.weaponScore(id) > 0;
			if (!keep && fallback < 0 && h != ctx.player().getInventory().getSelectedSlot()) {
				fallback = h;
			}
		}
		return fallback;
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
