package dev.farmbot.util;

import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ShulkerBoxBlock;

/** Shulker box items in the bot's inventory. Client thread only. */
public final class Shulkers {
	public static final int SLOTS = 27;

	private Shulkers() {
	}

	public static boolean isShulker(ItemStack s) {
		return !s.isEmpty() && s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock;
	}

	/** Non-empty slots stored in a shulker item (0 for no contents). */
	public static int used(ItemStack s) {
		ItemContainerContents c = s.get(DataComponents.CONTAINER);
		return c == null ? 0 : (int) c.nonEmptyItemCopyStream().count();
	}

	public static boolean isEmptyShulker(ItemStack s) {
		return isShulker(s) && used(s) == 0;
	}

	public static boolean contains(ItemStack s, Predicate<ItemStack> test) {
		ItemContainerContents c = s.get(DataComponents.CONTAINER);
		return c != null && c.nonEmptyItemCopyStream().anyMatch(test);
	}

	/** An inventory stack worth stashing (see {@link dev.farmbot.logic.ShulkerPolicy#stash}). */
	public static boolean stashable(dev.farmbot.core.BotContext ctx, ItemStack s) {
		return !s.isEmpty() && dev.farmbot.logic.ShulkerPolicy.stash(Ids.of(s), s.has(DataComponents.FOOD), ctx.cfg().keepItems);
	}

	/** Stashable on an End trip: also keeps rockets, elytras, ender pearls, shields and totems out. */
	public static boolean tripStashable(dev.farmbot.core.BotContext ctx, ItemStack s) {
		return stashable(ctx, s) && !s.is(net.minecraft.world.item.Items.FIREWORK_ROCKET) && !s.is(net.minecraft.world.item.Items.ELYTRA)
				&& !s.is(net.minecraft.world.item.Items.ENDER_PEARL) && !s.is(net.minecraft.world.item.Items.SHIELD)
				&& !s.is(net.minecraft.world.item.Items.TOTEM_OF_UNDYING);
	}

	public static boolean hasTripStashable(dev.farmbot.core.BotContext ctx) {
		LocalPlayer p = ctx.player();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			if (tripStashable(ctx, InventoryUtil.get(p, i))) {
				return true;
			}
		}
		return false;
	}

	public static boolean hasStashable(dev.farmbot.core.BotContext ctx) {
		LocalPlayer p = ctx.player();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			if (stashable(ctx, InventoryUtil.get(p, i))) {
				return true;
			}
		}
		return false;
	}

	public static int count(LocalPlayer p) {
		int n = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			if (isShulker(InventoryUtil.get(p, i))) {
				n++;
			}
		}
		return n;
	}

	/** A shulker with room: the fullest one that still has a free slot (fills partial boxes first), or -1. */
	public static int forFill(LocalPlayer p) {
		int best = -1;
		int bestUsed = -1;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (isShulker(s) && s.getCount() == 1) {
				int u = used(s);
				if (u < SLOTS && u > bestUsed) {
					best = i;
					bestUsed = u;
				}
			}
		}
		return best;
	}

	/** Boxes that look empty: really empty, or the server hides their contents. */
	public static int unseenCount(LocalPlayer p) {
		int n = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (isShulker(s) && s.getCount() == 1 && used(s) == 0) {
				n++;
			}
		}
		return n;
	}

	/** The n-th box that looks empty (the last one when there are fewer), or -1. */
	public static int unseen(LocalPlayer p, int n) {
		int last = -1, k = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (isShulker(s) && s.getCount() == 1 && used(s) == 0) {
				if (k++ == n) {
					return i;
				}
				last = i;
			}
		}
		return last;
	}

	/** A shulker holding an item that passes {@code test}, or -1. */
	public static int holding(LocalPlayer p, Predicate<ItemStack> test) {
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (isShulker(s) && s.getCount() == 1 && contains(s, test)) {
				return i;
			}
		}
		return -1;
	}
}
