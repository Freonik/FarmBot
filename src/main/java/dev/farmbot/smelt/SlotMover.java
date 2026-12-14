package dev.farmbot.smelt;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.util.Ids;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.Set;

/**
 * Moves an exact number of items of one id from the player's inventory into one slot of an open
 * container menu with plain clicks: pick up a whole inventory stack, put all of it (left click) or one
 * item at a time (right click) into the target, then put the rest back where it came from. At most
 * {@link #CLICKS_PER_TICK} clicks per tick; the cursor may hold items between ticks only in the middle
 * of a move. Every click is checked against the client's predicted menu state; the caller verifies the
 * server's result after a settle delay.
 */
final class SlotMover {
	static final int CLICKS_PER_TICK = 8;

	enum Result { RUNNING, DONE, FAILED }

	private final AbstractContainerMenu menu;
	private final int target;
	private final String itemId;
	private final Set<Integer> reserved;
	private int remaining;
	/** Menu slot the cursor stack came from (-1: cursor empty), and how many still go into the target. */
	private int source = -1;
	private int placeFromCursor;
	private String error = "";

	SlotMover(AbstractContainerMenu menu, int targetSlot, String itemId, int amount, Set<Integer> reservedInvSlots) {
		this.menu = menu;
		this.target = targetSlot;
		this.itemId = itemId;
		this.remaining = Math.max(0, amount);
		this.reserved = reservedInvSlots;
	}

	String error() {
		return error;
	}

	/** Items still to move (not counting those on the cursor that are about to be placed). */
	int remaining() {
		return remaining;
	}

	private Result fail(String why) {
		error = why;
		Log.warn("smelt: click sequence aborted: " + why);
		return Result.FAILED;
	}

	Result tick(BotContext ctx) {
		var gm = ctx.mc().gameMode;
		if (gm == null || ctx.player().containerMenu != menu) {
			return fail("container no longer open");
		}
		int clicks = 0;
		while (clicks < CLICKS_PER_TICK) {
			Slot t = menu.getSlot(target);
			ItemStack carried = menu.getCarried();
			if (source < 0) {
				if (!carried.isEmpty()) {
					return fail("cursor not empty before a move: " + Ids.of(carried) + " x" + carried.getCount());
				}
				if (remaining <= 0) {
					return Result.DONE;
				}
				int room = room(t);
				if (room <= 0) {
					return fail("target slot " + target + " is full");
				}
				int src = pickSource();
				if (src < 0) {
					return fail("no " + Ids.shortId(itemId) + " left in the inventory");
				}
				ItemStack s = menu.getSlot(src).getItem();
				int n = s.getCount();
				gm.handleContainerInput(menu.containerId, src, 0, ContainerInput.PICKUP, ctx.player());
				clicks++;
				ItemStack now = menu.getCarried();
				if (now.isEmpty() || !Ids.of(now).equals(itemId) || now.getCount() != n || menu.getSlot(src).hasItem()) {
					return fail("picking up " + Ids.shortId(itemId) + " x" + n + " from slot " + src + " gave " + Ids.of(now) + " x" + now.getCount());
				}
				source = src;
				placeFromCursor = Math.min(Math.min(remaining, room), n);
				if (placeFromCursor == n) {
					// the whole stack fits: one left click puts all of it
					int before = t.getItem().getCount();
					gm.handleContainerInput(menu.containerId, target, 0, ContainerInput.PICKUP, ctx.player());
					clicks++;
					if (!menu.getCarried().isEmpty() || !sameId(t.getItem()) || t.getItem().getCount() != before + n) {
						return fail("placing " + n + " into slot " + target + " did not add up");
					}
					remaining -= n;
					source = -1;
					placeFromCursor = 0;
				}
				continue;
			}
			// cursor holds the stack from 'source': right click one item at a time into the target
			if (placeFromCursor > 0) {
				int before = t.getItem().getCount();
				int carriedBefore = carried.getCount();
				if (carried.isEmpty() || !Ids.of(carried).equals(itemId) || !(t.getItem().isEmpty() || sameStack(t.getItem(), carried))) {
					return fail("cursor/target changed during a move");
				}
				gm.handleContainerInput(menu.containerId, target, 1, ContainerInput.PICKUP, ctx.player());
				clicks++;
				if (t.getItem().getCount() != before + 1 || menu.getCarried().getCount() != carriedBefore - 1 || !sameId(t.getItem())) {
					return fail("right click into slot " + target + " did not place exactly one item");
				}
				placeFromCursor--;
				remaining--;
				continue;
			}
			// put the rest back into the (now empty) source slot
			if (!carried.isEmpty()) {
				Slot src = menu.getSlot(source);
				if (src.hasItem() && !sameStack(src.getItem(), carried)) {
					return fail("source slot " + source + " was refilled with " + Ids.of(src.getItem()));
				}
				gm.handleContainerInput(menu.containerId, source, 0, ContainerInput.PICKUP, ctx.player());
				clicks++;
				if (!menu.getCarried().isEmpty()) {
					return fail("could not put the rest back into slot " + source);
				}
			}
			source = -1;
		}
		return Result.RUNNING;
	}

	/** True while items may be on the cursor (an interruption then returns them via closing the menu). */
	boolean holding() {
		return source >= 0;
	}

	private boolean sameId(ItemStack s) {
		return !s.isEmpty() && Ids.of(s).equals(itemId);
	}

	private static boolean sameStack(ItemStack a, ItemStack b) {
		return ItemStack.isSameItemSameComponents(a, b);
	}

	private int room(Slot t) {
		ItemStack cur = t.getItem();
		int cap;
		if (cur.isEmpty()) {
			ItemStack sample = sampleStack();
			if (sample == null) {
				return 0;
			}
			if (!t.mayPlace(sample)) {
				return 0;
			}
			cap = t.getMaxStackSize(sample);
			return Math.max(0, cap);
		}
		if (!sameId(cur) || !SmeltWorld.plain(cur)) {
			return 0;
		}
		cap = t.getMaxStackSize(cur);
		return Math.max(0, cap - cur.getCount());
	}

	private ItemStack sampleStack() {
		int src = pickSource();
		return src < 0 ? null : menu.getSlot(src).getItem();
	}

	/** Player inventory slot (menu index) with the item, smallest stack first; reserved slots excluded. */
	private int pickSource() {
		int best = -1;
		int bestCount = Integer.MAX_VALUE;
		for (Slot s : menu.slots) {
			if (!(s.container instanceof Inventory) || s.getContainerSlot() < 0 || s.getContainerSlot() >= 36
					|| reserved.contains(s.getContainerSlot()) || !s.hasItem()) {
				continue;
			}
			ItemStack st = s.getItem();
			if (!sameId(st) || !SmeltWorld.plain(st)) {
				continue;
			}
			if (st.getCount() < bestCount) {
				best = s.index;
				bestCount = st.getCount();
			}
		}
		return best;
	}
}
