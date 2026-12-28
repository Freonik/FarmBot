package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.util.InventoryUtil;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Keeps a Totem of Undying in the offhand, every tick, whatever else is running (also mid-fight and
 * mid-air): right after a totem pops the next one goes in. A shield in the offhand stays there while the
 * bot is healthy on the ground; the totem replaces it at 6 hearts or less, while flying with an elytra,
 * in the End and when the offhand is empty.
 */
public final class TotemKeeper {
	private static long lastSwap;

	private TotemKeeper() {
	}

	public static void tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (p == null || !ctx.cfg().autoTotem || ctx.mc().gameMode == null || p.isDeadOrDying()) {
			return;
		}
		ItemStack off = p.getOffhandItem();
		if (off.is(Items.TOTEM_OF_UNDYING) || ctx.tick() - lastSwap < 5 || !InventoryUtil.canClick(p)) {
			return;
		}
		boolean danger = off.isEmpty() || p.getHealth() <= 12 || p.isFallFlying() || dev.farmbot.seed.Flight.active
				|| ctx.dimension().equals("minecraft:the_end");
		if (!danger && off.is(Items.SHIELD)) {
			return;
		}
		if (!danger && !off.isEmpty()) {
			return; // something the owner or a task put there (rods, food): only replaced when it matters
		}
		int slot = InventoryUtil.find(p, s -> s.is(Items.TOTEM_OF_UNDYING));
		if (slot < 0 || slot == InventoryUtil.OFFHAND_INDEX) {
			return;
		}
		ctx.mc().gameMode.handleContainerInput(p.inventoryMenu.containerId, InventoryUtil.menuSlot(slot),
				InventoryUtil.OFFHAND_INDEX, ContainerInput.SWAP, p);
		lastSwap = ctx.tick();
		Log.info("totem: moved a totem into the offhand");
	}
}
