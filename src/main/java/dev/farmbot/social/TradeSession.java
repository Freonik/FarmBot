package dev.farmbot.social;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.DepositPolicy;
import dev.farmbot.logic.OwnerPolicy;
import dev.farmbot.logic.PartnerCheck;
import dev.farmbot.survival.SurvivalModule;
import dev.farmbot.util.Ids;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.util.List;
import java.util.Locale;

/**
 * Trade with the owner. {@code give <item|all> [count]} arms a 60 s window; when the owner's trade
 * request is accepted (see {@link OfferHandler}) and a container opens, the requested items are
 * shift-clicked from the bot's own inventory into the trade. Without a prior {@code give} nothing is
 * offered. Nothing is ever taken out of the trade: the only click on a non-bot slot is one press of an
 * unambiguous confirm button. The trade window is closed after 60 s.
 */
public final class TradeSession implements SurvivalModule {
	private static final int WINDOW_TICKS = 20 * 60;
	private static final int OPEN_TIMEOUT = 20 * 10;
	private static final int CLICK_SETTLE = 3;
	private static final List<String> CONFIRM_WORDS = List.of("potvrdit", "confirm", "accept", "připraven", "pripraven", "ready");

	private long armedUntil = -1;
	private String giveItem;
	private int giveCount;
	private long acceptedAt = -1;
	private boolean opened;
	private boolean layoutLogged;
	private boolean itemsDone;
	private int moved;
	private long lastClick;
	private boolean confirmDone;
	private AbstractContainerMenu menu;
	private long openedAt;
	private String title = "";
	private static final int SYNC_TICKS = 5;

	@Override
	public String name() {
		return "trade";
	}

	@Override
	public int priority() {
		return 95;
	}

	/** {@code give} command. */
	public void arm(BotContext ctx, String item, int count) {
		armedUntil = ctx.tick() + WINDOW_TICKS;
		giveItem = item;
		giveCount = count;
	}

	public boolean armed(long now) {
		return armedUntil >= now;
	}

	void onTradeAccepted(long now) {
		acceptedAt = now;
		opened = false;
		layoutLogged = false;
		itemsDone = !(armedUntil >= now);
		moved = 0;
		confirmDone = false;
		menu = null;
	}

	@Override
	public boolean wantsControl(BotContext ctx) {
		if (acceptedAt < 0) {
			return false;
		}
		if (ctx.tick() - acceptedAt > WINDOW_TICKS) {
			finish(ctx, "trade timed out after 60 s - closed it");
			return false;
		}
		return true;
	}

	@Override
	public void tickControl(BotContext ctx) {
		var p = ctx.player();
		if (p.containerMenu == p.inventoryMenu) {
			if (opened) {
				finish(ctx, "trade window closed (" + moved + " items offered)");
			} else if (ctx.tick() - acceptedAt > OPEN_TIMEOUT) {
				finish(ctx, "trade accepted, but no trade window opened");
			}
			return;
		}
		if (!opened) {
			opened = true;
			openedAt = ctx.tick();
			menu = p.containerMenu;
			title = ctx.mc().gui.screen() == null ? "" : ctx.mc().gui.screen().getTitle().getString();
			Log.info("Trade window opened: " + menu.getClass().getName() + " id=" + menu.containerId + " title='" + title + "'");
		}
		if (p.containerMenu != menu) {
			return; // some other screen replaced it; wait for timeout/close
		}
		if (ctx.tick() - openedAt < SYNC_TICKS) {
			return; // let the server send the slot contents
		}
		if (!layoutLogged) {
			layoutLogged = true;
			logLayout(menu);
			if (!partnerIsOwner(menu)) {
				Log.warn("Trade window does not name " + OwnerPolicy.OWNER + " (title '" + title + "') - closing, nothing offered");
				finish(ctx, "trade window partner could not be verified as " + OwnerPolicy.OWNER + " - closed it, offered nothing");
				return;
			}
		}
		if (ctx.tick() - lastClick < CLICK_SETTLE) {
			return;
		}
		if (!itemsDone) {
			offerBatch(ctx);
			return;
		}
		if (!confirmDone) {
			confirmDone = true;
			Slot confirm = findConfirm(menu);
			if (confirm != null) {
				Log.info("Trade: pressing confirm button in slot " + confirm.index + " (" + confirm.getItem().getHoverName().getString() + ")");
				ctx.mc().gameMode.handleContainerInput(menu.containerId, confirm.index, 0, ContainerInput.PICKUP, p);
				ctx.chat().notifyOwners("Trade: offered " + moved + " items and pressed confirm.");
			} else {
				ctx.chat().notifyOwners("Trade window open (" + moved + " items offered), confirm it.");
			}
		}
	}

	private void offerBatch(BotContext ctx) {
		var p = ctx.player();
		if (!menu.getCarried().isEmpty()) {
			return;
		}
		int remaining = giveCount <= 0 ? Integer.MAX_VALUE : giveCount - moved;
		for (Slot slot : menu.slots) {
			if (remaining <= 0) {
				break;
			}
			if (!(slot.container instanceof Inventory) || !slot.hasItem()) {
				continue;
			}
			ItemStack s = slot.getItem();
			if (!matches(ctx, s) || s.getCount() > remaining) {
				continue;
			}
			int before = s.getCount();
			ctx.mc().gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.QUICK_MOVE, p);
			lastClick = ctx.tick();
			ItemStack after = slot.getItem();
			int m = before - (after.isEmpty() ? 0 : after.getCount());
			if (m <= 0) {
				break; // the trade does not take it (full or not allowed)
			}
			moved += m;
			return; // one stack per batch, let the server answer
		}
		itemsDone = true;
		if (giveCount > 0 && moved < giveCount) {
			ctx.chat().notifyOwners("Trade: offered " + moved + " of " + giveCount + " " + giveItem
					+ " (stacks cannot be split by shift-click, or I do not have more)");
		}
	}

	private boolean matches(BotContext ctx, ItemStack s) {
		String id = Ids.of(s);
		if ("all".equals(giveItem)) {
			return !dev.farmbot.util.Shulkers.isEmptyShulker(s) && !DepositPolicy.keep(id, s.has(DataComponents.FOOD), ctx.cfg().keepItems);
		}
		if (giveItem.equals("shulker") || giveItem.equals("shulkers") || giveItem.equals("full_shulkers")) {
			return dev.farmbot.util.Shulkers.isShulker(s) && !dev.farmbot.util.Shulkers.isEmptyShulker(s);
		}
		String want = giveItem.contains(":") ? giveItem : "minecraft:" + giveItem;
		return id.equals(want);
	}

	/** The window title or a (non-bot) slot item's name must contain exactly the owner's name. */
	private boolean partnerIsOwner(AbstractContainerMenu menu) {
		List<String> texts = new java.util.ArrayList<>();
		texts.add(title);
		for (Slot slot : menu.slots) {
			if (!(slot.container instanceof Inventory) && slot.hasItem()) {
				texts.add(slot.getItem().getHoverName().getString());
			}
		}
		return PartnerCheck.anyNamesOwner(texts);
	}

	private static Slot findConfirm(AbstractContainerMenu menu) {
		Slot found = null;
		for (Slot slot : menu.slots) {
			if (slot.container instanceof Inventory || !slot.hasItem()) {
				continue;
			}
			String name = slot.getItem().getHoverName().getString().toLowerCase(Locale.ROOT);
			for (String w : CONFIRM_WORDS) {
				if (name.contains(w)) {
					if (found != null) {
						return null; // ambiguous: leave it to the owner
					}
					found = slot;
					break;
				}
			}
		}
		return found;
	}

	private static void logLayout(AbstractContainerMenu menu) {
		StringBuilder b = new StringBuilder("Trade window layout (" + menu.slots.size() + " slots):");
		for (Slot slot : menu.slots) {
			ItemStack s = slot.getItem();
			b.append("\n  slot ").append(slot.index).append(slot.container instanceof Inventory ? " [bot inventory]" : " [trade]");
			if (s.isEmpty()) {
				b.append(" empty");
				continue;
			}
			b.append(' ').append(Ids.of(s)).append(" x").append(s.getCount()).append(" name='").append(s.getHoverName().getString()).append('\'');
			ItemLore lore = s.get(DataComponents.LORE);
			if (lore != null && !lore.lines().isEmpty()) {
				b.append(" lore=");
				for (Component line : lore.lines()) {
					b.append('|').append(line.getString());
				}
			}
		}
		Log.info(b.toString());
	}

	private void finish(BotContext ctx, String msg) {
		if (ctx.player().containerMenu != ctx.player().inventoryMenu && ctx.player().containerMenu == menu) {
			ctx.player().closeContainer();
		}
		Log.info("Trade: " + msg);
		ctx.chat().notifyOwners(msg);
		acceptedAt = -1;
		armedUntil = -1;
		menu = null;
	}

	@Override
	public void reset() {
		acceptedAt = -1;
		armedUntil = -1;
		menu = null;
	}

	@Override
	public String describe() {
		return "trading (" + moved + " offered)";
	}
}
