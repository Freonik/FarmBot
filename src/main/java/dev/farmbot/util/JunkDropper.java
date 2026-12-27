package dev.farmbot.util;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.JunkPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;

/** Throws out one junk stack per call (see {@link JunkPolicy}). Client thread only. */
public final class JunkDropper {
	private JunkDropper() {
	}

	/** @return true if a stack was thrown */
	public static boolean dropOne(BotContext ctx, Set<String> keepIds) {
		LocalPlayer p = ctx.player();
		if (p == null || ctx.mc().gameMode == null || !InventoryUtil.canClick(p) || p.isUsingItem()) {
			return false;
		}
		List<JunkPolicy.Stack> stacks = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (!s.isEmpty()) {
				stacks.add(new JunkPolicy.Stack(i, Ids.of(s), s.getCount()));
			}
		}
		int idx = JunkPolicy.pick(stacks, keepIds, InventoryUtil.freeSlots(p));
		if (idx < 0) {
			return false;
		}
		// button 1 = whole stack
		ctx.mc().gameMode.handleContainerInput(p.inventoryMenu.containerId, InventoryUtil.menuSlot(idx), 1, ContainerInput.THROW, p);
		return true;
	}
}
