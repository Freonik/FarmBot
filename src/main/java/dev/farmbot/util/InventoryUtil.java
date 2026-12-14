package dev.farmbot.util;

import dev.farmbot.logic.ItemRanks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.Collection;
import java.util.function.Predicate;

/**
 * Player inventory helpers. Inventory indices: 0-8 hotbar, 9-35 main, 40 offhand.
 * All clicks go through {@code MultiPlayerGameMode.handleContainerInput} on the player's own
 * inventory menu and are only performed while no other container is open.
 */
public final class InventoryUtil {
	public static final int MAIN_SIZE = 36;
	public static final int HOTBAR_SIZE = 9;
	public static final int OFFHAND_INDEX = 40;

	private InventoryUtil() {
	}

	public static ItemStack get(LocalPlayer p, int index) {
		ItemStack s = p.getInventory().getItem(index);
		return s == null ? ItemStack.EMPTY : s;
	}

	public static int freeSlots(LocalPlayer p) {
		int n = 0;
		Inventory inv = p.getInventory();
		for (int i = 0; i < MAIN_SIZE; i++) {
			if (inv.getItem(i).isEmpty()) {
				n++;
			}
		}
		return n;
	}

	public static int count(LocalPlayer p, Collection<Item> items) {
		int n = 0;
		Inventory inv = p.getInventory();
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && items.contains(s.getItem())) {
				n += s.getCount();
			}
		}
		ItemStack off = inv.getItem(OFFHAND_INDEX);
		if (!off.isEmpty() && items.contains(off.getItem())) {
			n += off.getCount();
		}
		return n;
	}

	/** First inventory index (0-35) matching, hotbar first; -1 if none. */
	public static int find(LocalPlayer p, Predicate<ItemStack> test) {
		Inventory inv = p.getInventory();
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && test.test(s)) {
				return i;
			}
		}
		return -1;
	}

	/** Remaining uses before the item breaks; {@link Integer#MAX_VALUE} for non-damageable items. */
	public static int remainingDurability(ItemStack s) {
		if (s.isEmpty() || !s.isDamageableItem()) {
			return Integer.MAX_VALUE;
		}
		return s.getMaxDamage() - s.getDamageValue();
	}

	/** Best harvest tier among pickaxes with more than {@code minDurability} uses left. */
	public static int bestUsablePickaxeTier(LocalPlayer p, int minDurability) {
		int best = 0;
		Inventory inv = p.getInventory();
		for (int i = 0; i < MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (s.isEmpty()) {
				continue;
			}
			int tier = ItemRanks.pickaxeTier(Ids.of(s));
			if (tier > best && remainingDurability(s) > minDurability) {
				best = tier;
			}
		}
		return best;
	}

	/** Menu slot in {@link InventoryMenu} for an inventory index. */
	public static int menuSlot(int invIndex) {
		if (invIndex >= 0 && invIndex < HOTBAR_SIZE) {
			return InventoryMenu.USE_ROW_SLOT_START + invIndex;
		}
		if (invIndex >= HOTBAR_SIZE && invIndex < MAIN_SIZE) {
			return InventoryMenu.INV_SLOT_START + (invIndex - HOTBAR_SIZE);
		}
		if (invIndex == OFFHAND_INDEX) {
			return InventoryMenu.SHIELD_SLOT;
		}
		throw new IllegalArgumentException("bad inventory index " + invIndex);
	}

	/** True when only the player's own inventory menu is open and nothing is held on the cursor. */
	public static boolean canClick(LocalPlayer p) {
		return p.containerMenu == p.inventoryMenu && p.inventoryMenu.getCarried().isEmpty();
	}

	/**
	 * Makes the item at {@code invIndex} the selected hotbar item. Returns the selected hotbar slot or
	 * -1 if that was not possible right now.
	 */
	public static int select(Minecraft mc, LocalPlayer p, int invIndex) {
		Inventory inv = p.getInventory();
		if (invIndex >= 0 && invIndex < HOTBAR_SIZE) {
			if (inv.getSelectedSlot() != invIndex) {
				inv.setSelectedSlot(invIndex);
			}
			return invIndex;
		}
		if (invIndex < HOTBAR_SIZE || invIndex >= MAIN_SIZE || mc.gameMode == null || !canClick(p)) {
			return -1;
		}
		int hotbar = inv.getSuitableHotbarSlot();
		if (hotbar < 0 || hotbar >= HOTBAR_SIZE) {
			hotbar = inv.getSelectedSlot();
		}
		mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, menuSlot(invIndex), hotbar, ContainerInput.SWAP, p);
		inv.setSelectedSlot(hotbar);
		return hotbar;
	}
}
