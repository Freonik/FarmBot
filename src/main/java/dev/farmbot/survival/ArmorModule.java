package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;

/** Equips the best armor piece per slot (id-ranked), at most one change per second. */
public final class ArmorModule implements SurvivalModule {
	private static final int INTERVAL = 20;

	@Override
	public String name() {
		return "armor";
	}

	@Override
	public int priority() {
		return 0;
	}

	@Override
	public boolean wantsControl(BotContext ctx) {
		return false;
	}

	@Override
	public void tickControl(BotContext ctx) {
	}

	@Override
	public void tickIdle(BotContext ctx) {
		if (!ctx.cfg().autoArmor || ctx.tick() % INTERVAL != 0 || ctx.mc().gameMode == null) {
			return;
		}
		var p = ctx.player();
		if (!InventoryUtil.canClick(p) || p.isUsingItem() || p.isCreative() || p.isSpectator()) {
			return;
		}
		for (ItemRanks.ArmorSlot slot : ItemRanks.ArmorSlot.values()) {
			ItemStack worn = p.getItemBySlot(equipment(slot));
			int wornScore = worn.isEmpty() ? 0 : ItemRanks.armorScore(Ids.of(worn));
			if (!worn.isEmpty() && wornScore == 0) {
				continue; // something we do not rank (elytra, pumpkin, modded): leave it alone
			}
			int best = -1;
			int bestScore = wornScore;
			for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
				ItemStack s = InventoryUtil.get(p, i);
				if (s.isEmpty() || ItemRanks.armorSlot(Ids.of(s)) != slot || InventoryUtil.remainingDurability(s) <= 1 || binding(s)) {
					continue; // loot armour can carry Curse of Binding: it could never come off again (no elytra)
				}
				int score = ItemRanks.armorScore(Ids.of(s));
				if (score > bestScore) {
					best = i;
					bestScore = score;
				}
			}
			if (best < 0) {
				continue;
			}
			int from = InventoryUtil.menuSlot(best);
			int armorSlot = InventoryMenu.ARMOR_SLOT_START + slot.ordinal();
			int id = p.inventoryMenu.containerId;
			var gm = ctx.mc().gameMode;
			if (worn.isEmpty()) {
				gm.handleContainerInput(id, from, 0, ContainerInput.QUICK_MOVE, p);
			} else {
				// pick up new piece, swap with worn piece, put old piece where the new one was
				gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
				gm.handleContainerInput(id, armorSlot, 0, ContainerInput.PICKUP, p);
				gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
			}
			return; // one change per interval
		}
	}

	private static EquipmentSlot equipment(ItemRanks.ArmorSlot s) {
		return switch (s) {
			case HEAD -> EquipmentSlot.HEAD;
			case CHEST -> EquipmentSlot.CHEST;
			case LEGS -> EquipmentSlot.LEGS;
			case FEET -> EquipmentSlot.FEET;
		};
	}

	static boolean binding(ItemStack s) {
		for (var e : s.getEnchantments().keySet()) {
			if (e.is(net.minecraft.world.item.enchantment.Enchantments.BINDING_CURSE)) {
				return true;
			}
		}
		return false;
	}
}
