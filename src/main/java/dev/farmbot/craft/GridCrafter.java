package dev.farmbot.craft;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs one {@link CraftPlanner.Step} by manual clicks in an open crafting grid: the player's 2x2 grid
 * ({@code InventoryMenu}: result 0, grid 1-4) or a crafting table ({@code CraftingMenu}: result 0,
 * grid 1-9). Works without unlocked recipes.
 *
 * <p>Per batch (at most 64 crafts): every pattern cell gets exactly {@code batch} items (stack picked
 * up from the player's inventory, then a left click when the whole cursor stack fits or right clicks
 * of one item each, then the rest goes back to where it came from). After the server had time to
 * answer, the grid and the result slot are verified (exact item and count) before the result is
 * shift-clicked; the grid must then be empty and the output count must have risen. On any mismatch the
 * grid is shift-clicked back into the inventory and the step fails.
 */
final class GridCrafter {
	enum Result { RUNNING, DONE, FAILED }

	private enum Phase { FILL, VERIFY, TAKEN, CLEAR, CLEAR_SETTLE }

	private static final int CLICKS_PER_TICK = 8;
	private static final int SETTLE = 4;
	private static final int VERIFY_TIMEOUT = 30;
	private static final int MAX_BATCH = 64;

	private final Recipe recipe;
	private final int side;
	private int remaining;
	private int batch;
	private Phase phase = Phase.FILL;
	private long phaseStart = -1;
	private int cursorOrigin = -1;
	private int outputBefore;
	private String error = "";
	private int crafted;

	GridCrafter(Recipe recipe, int times, int side) {
		this.recipe = recipe;
		this.side = side;
		this.remaining = times;
		if (recipe.width() > side || recipe.height() > side) {
			throw new IllegalArgumentException(recipe.output() + " does not fit a " + side + "x" + side + " grid");
		}
	}

	String error() {
		return error;
	}

	int crafted() {
		return crafted;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
	}

	private static void click(BotContext ctx, AbstractContainerMenu menu, int slot, int button, ContainerInput type) {
		ctx.mc().gameMode.handleContainerInput(menu.containerId, slot, button, type, ctx.player());
	}

	/** Grid slot (menu index) of pattern cell {@code i}. */
	private int gridSlot(int i) {
		return 1 + recipe.gridIndex(i, side);
	}

	private int gridSlots() {
		return side * side;
	}

	Result tick(BotContext ctx, AbstractContainerMenu menu) {
		if (phaseStart < 0) {
			phaseStart = ctx.tick();
			if (!gridEmpty(menu) || !menu.getCarried().isEmpty()) {
				return fail(ctx, "the crafting grid or the cursor is not empty");
			}
			startBatch(ctx);
		}
		switch (phase) {
			case FILL -> {
				for (int clicks = 0; clicks < CLICKS_PER_TICK; clicks++) {
					String r = fillClick(ctx, menu);
					if (r == null) {
						continue;
					}
					if (r.isEmpty()) {
						phase(ctx, Phase.VERIFY);
						return Result.RUNNING;
					}
					return fail(ctx, r);
				}
			}
			case VERIFY -> {
				if (ctx.tick() - phaseStart < SETTLE) {
					return Result.RUNNING;
				}
				String bad = checkGrid(menu);
				ItemStack res = menu.getSlot(0).getItem();
				boolean resultOk = !res.isEmpty() && Ids.of(res).equals(recipe.output()) && res.getCount() == recipe.outputCount();
				if (bad == null && resultOk && menu.getCarried().isEmpty()) {
					outputBefore = countOutput(ctx);
					int needFree = (batch * recipe.outputCount() + res.getMaxStackSize() - 1) / res.getMaxStackSize();
					if (InventoryUtil.freeSlots(ctx.player()) + mergeRoom(ctx, res) / Math.max(1, res.getMaxStackSize()) < needFree) {
						return fail(ctx, "not enough free inventory space for the crafted items");
					}
					click(ctx, menu, 0, 0, ContainerInput.QUICK_MOVE);
					phase(ctx, Phase.TAKEN);
					return Result.RUNNING;
				}
				if (ctx.tick() - phaseStart > VERIFY_TIMEOUT) {
					return fail(ctx, bad != null ? bad : "the result slot shows "
							+ (res.isEmpty() ? "nothing" : res.getCount() + " " + Ids.of(res)) + " instead of " + recipe.output());
				}
			}
			case TAKEN -> {
				if (ctx.tick() - phaseStart < SETTLE) {
					return Result.RUNNING;
				}
				int gained = countOutput(ctx) - outputBefore;
				if (gained < batch * recipe.outputCount() || !gridEmpty(menu)) {
					if (ctx.tick() - phaseStart < VERIFY_TIMEOUT) {
						return Result.RUNNING;
					}
					return fail(ctx, "crafting " + recipe.output() + " was not accepted (got " + Math.max(0, gained) + ")");
				}
				crafted += batch;
				remaining -= batch;
				if (remaining <= 0) {
					return Result.DONE;
				}
				startBatch(ctx);
			}
			case CLEAR -> {
				clear(ctx, menu);
				phase(ctx, Phase.CLEAR_SETTLE);
			}
			case CLEAR_SETTLE -> {
				if (ctx.tick() - phaseStart < SETTLE) {
					return Result.RUNNING;
				}
				if (!gridEmpty(menu) || !menu.getCarried().isEmpty()) {
					Log.warn("craft: grid not empty after clearing - closing the menu so the server returns the items");
					ctx.player().closeContainer();
				}
				return Result.FAILED;
			}
		}
		return Result.RUNNING;
	}

	private void startBatch(BotContext ctx) {
		batch = Math.min(remaining, MAX_BATCH);
		cursorOrigin = -1;
		phase(ctx, Phase.FILL);
	}

	private Result fail(BotContext ctx, String why) {
		if (phase == Phase.CLEAR || phase == Phase.CLEAR_SETTLE) {
			return Result.RUNNING;
		}
		error = why;
		Log.warn("craft " + recipe.output() + ": " + why + " - returning the grid items");
		phase(ctx, Phase.CLEAR);
		return Result.RUNNING;
	}

	/** Puts everything (cursor, grid) back into the player's inventory. */
	private void clear(BotContext ctx, AbstractContainerMenu menu) {
		if (!menu.getCarried().isEmpty()) {
			int to = cursorOrigin >= 0 && !menu.getSlot(cursorOrigin).hasItem() ? cursorOrigin : emptyPlayerSlot(ctx, menu);
			if (to >= 0) {
				click(ctx, menu, to, 0, ContainerInput.PICKUP);
			}
		}
		if (menu.getCarried().isEmpty()) {
			for (int s = 1; s <= gridSlots(); s++) {
				if (menu.getSlot(s).hasItem()) {
					click(ctx, menu, s, 0, ContainerInput.QUICK_MOVE);
				}
			}
		}
	}

	/**
	 * One click of the fill procedure. Returns null after a click (continue), "" when the grid is
	 * complete and the cursor is empty, or an error message.
	 */
	private String fillClick(BotContext ctx, AbstractContainerMenu menu) {
		ItemStack carried = menu.getCarried();
		List<Ingredient> cells = recipe.cells();
		if (!carried.isEmpty()) {
			String id = Ids.of(carried);
			for (int i = 0; i < cells.size(); i++) {
				Ingredient ing = cells.get(i);
				if (ing == null || !ing.matches(id)) {
					continue;
				}
				ItemStack in = menu.getSlot(gridSlot(i)).getItem();
				if (in.getCount() >= batch || !in.isEmpty() && !Ids.of(in).equals(id)) {
					continue;
				}
				int deficit = batch - in.getCount();
				click(ctx, menu, gridSlot(i), carried.getCount() <= deficit ? 0 : 1, ContainerInput.PICKUP);
				return null;
			}
			// nothing left that needs this item: put the rest back
			int to = cursorOrigin >= 0 && !menu.getSlot(cursorOrigin).hasItem() ? cursorOrigin : emptyPlayerSlot(ctx, menu);
			if (to < 0) {
				return "no free inventory slot to put items back";
			}
			click(ctx, menu, to, 0, ContainerInput.PICKUP);
			cursorOrigin = -1;
			return null;
		}
		for (int i = 0; i < cells.size(); i++) {
			Ingredient ing = cells.get(i);
			ItemStack in = menu.getSlot(gridSlot(i)).getItem();
			if (ing == null || in.getCount() >= batch) {
				continue;
			}
			String want = in.isEmpty() ? null : Ids.of(in);
			int src = sourceSlot(ctx, menu, ing, want);
			if (src < 0) {
				return "ran out of " + (want != null ? want : ing.key()) + " while filling the grid";
			}
			cursorOrigin = src;
			click(ctx, menu, src, 0, ContainerInput.PICKUP);
			return null;
		}
		String bad = checkGrid(menu);
		return bad == null ? "" : bad;
	}

	/** Null if every pattern cell holds exactly {@code batch} matching items and the rest is empty. */
	private String checkGrid(AbstractContainerMenu menu) {
		boolean[] pattern = new boolean[gridSlots() + 1];
		List<Ingredient> cells = recipe.cells();
		for (int i = 0; i < cells.size(); i++) {
			int s = gridSlot(i);
			ItemStack in = menu.getSlot(s).getItem();
			Ingredient ing = cells.get(i);
			if (ing == null) {
				continue;
			}
			pattern[s] = true;
			if (in.isEmpty() || !ing.matches(Ids.of(in)) || in.getCount() != batch) {
				return "grid cell " + s + " holds " + (in.isEmpty() ? "nothing" : in.getCount() + " " + Ids.of(in))
						+ ", expected " + batch + " " + ing.key();
			}
		}
		for (int s = 1; s <= gridSlots(); s++) {
			if (!pattern[s] && menu.getSlot(s).hasItem()) {
				return "grid cell " + s + " should be empty";
			}
		}
		return null;
	}

	private boolean gridEmpty(AbstractContainerMenu menu) {
		for (int s = 1; s <= gridSlots(); s++) {
			if (menu.getSlot(s).hasItem()) {
				return false;
			}
		}
		return true;
	}

	/** Player-inventory menu slots (inventory 0-35 only: no armor, no offhand). */
	private static List<Slot> playerSlots(BotContext ctx, AbstractContainerMenu menu) {
		List<Slot> out = new ArrayList<>();
		for (Slot s : menu.slots) {
			if (s.container == ctx.player().getInventory() && s.getContainerSlot() >= 0 && s.getContainerSlot() < InventoryUtil.MAIN_SIZE) {
				out.add(s);
			}
		}
		return out;
	}

	/** Source stack for a cell: same item as already in the cell, else any match (largest stack first). */
	private static int sourceSlot(BotContext ctx, AbstractContainerMenu menu, Ingredient ing, String want) {
		Slot best = null;
		for (Slot s : playerSlots(ctx, menu)) {
			if (!s.hasItem()) {
				continue;
			}
			ItemStack st = s.getItem();
			String id = Ids.of(st);
			if (want != null ? !id.equals(want) : !ing.matches(id)) {
				continue;
			}
			if (st.isDamageableItem() || st.isEnchanted()) {
				continue; // never an ingredient that is a tool or enchanted
			}
			if (best == null || st.getCount() > best.getItem().getCount()) {
				best = s;
			}
		}
		return best == null ? -1 : best.index;
	}

	private static int emptyPlayerSlot(BotContext ctx, AbstractContainerMenu menu) {
		for (Slot s : playerSlots(ctx, menu)) {
			if (!s.hasItem()) {
				return s.index;
			}
		}
		return -1;
	}

	private int countOutput(BotContext ctx) {
		Inventory inv = ctx.player().getInventory();
		int n = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && Ids.of(s).equals(recipe.output())) {
				n += s.getCount();
			}
		}
		return n;
	}

	/** Free room in existing stacks of the result item. */
	private static int mergeRoom(BotContext ctx, ItemStack res) {
		Inventory inv = ctx.player().getInventory();
		int room = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && ItemStack.isSameItemSameComponents(s, res)) {
				room += Math.max(0, s.getMaxStackSize() - s.getCount());
			}
		}
		return room;
	}
}
