package dev.farmbot.smelt;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.DepositPolicy;
import dev.farmbot.logic.CropRules;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.BlastFurnaceMenu;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.SmokerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CookingFuel;
import net.minecraft.world.item.crafting.RecipePropertySet;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BlastFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.SmokerBlock;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Minecraft-side helpers for smelting: furnace kinds, fuel values, inventory accounting. */
final class SmeltWorld {
	private SmeltWorld() {
	}

	static SmeltRules.Kind kindOf(Block b) {
		if (b instanceof BlastFurnaceBlock) {
			return SmeltRules.Kind.BLAST_FURNACE;
		}
		if (b instanceof SmokerBlock) {
			return SmeltRules.Kind.SMOKER;
		}
		if (b instanceof FurnaceBlock) {
			return SmeltRules.Kind.FURNACE;
		}
		return null;
	}

	static SmeltRules.Kind kindAt(BotContext ctx, BlockPos p) {
		return kindOf(ctx.level().getBlockState(p).getBlock());
	}

	/** The open menu is the furnace menu of exactly this kind. */
	static boolean menuIs(AbstractContainerMenu m, SmeltRules.Kind kind) {
		if (kind == null || m == null) {
			return false;
		}
		return switch (kind) {
			case FURNACE -> m instanceof FurnaceMenu;
			case BLAST_FURNACE -> m instanceof BlastFurnaceMenu;
			case SMOKER -> m instanceof SmokerMenu;
		};
	}

	/** Chests (all ChestBlock subclasses) and barrels: the containers the deposit uses. */
	static boolean isStorage(BotContext ctx, BlockPos p) {
		Block b = ctx.level().getBlockState(p).getBlock();
		return b instanceof ChestBlock || b instanceof BarrelBlock;
	}

	/**
	 * Static vanilla table, and the server's synced recipe input set for this furnace kind when the
	 * server sent one (an empty set means "not synced": the static table decides).
	 */
	static boolean canSmelt(BotContext ctx, SmeltRules.Kind kind, ItemStack s) {
		if (s.isEmpty() || !SmeltRules.canSmelt(kind, Ids.of(s))) {
			return false;
		}
		ResourceKey<RecipePropertySet> key = switch (kind) {
			case FURNACE -> RecipePropertySet.FURNACE_INPUT;
			case BLAST_FURNACE -> RecipePropertySet.BLAST_FURNACE_INPUT;
			case SMOKER -> RecipePropertySet.SMOKER_INPUT;
		};
		RecipePropertySet set = ctx.level().recipeAccess().propertySet(key);
		return set == null || set == RecipePropertySet.EMPTY || set.test(s);
	}

	/**
	 * Burn ticks of a fuel item in a normal furnace; 0 = not fuel. The item must carry the 26.4
	 * {@code cooking_fuel} component; the value comes from the provider it names (26.4 data table),
	 * else from the standard table.
	 */
	static int burnTicks(ItemStack s) {
		if (s.isEmpty() || !s.has(DataComponents.COOKING_FUEL)) {
			return 0;
		}
		CookingFuel f = s.get(DataComponents.COOKING_FUEL);
		int t = 0;
		if (f != null) {
			t = fromResolvable(f.burnTime());
		}
		return t > 0 ? t : FuelRules.standardTicks(Ids.of(s));
	}

	private static int fromResolvable(ResolvableInt r) {
		if (r instanceof ResolvableInt.Constant c) {
			return Math.max(0, c.value());
		}
		if (r instanceof ResolvableInt.Reference ref) {
			return FuelRules.ticksForProvider(ref.key().identifier().getPath());
		}
		return 0;
	}

	/** Item ids whose largest inventory stack is never used up (keepItems, replanting seeds, throwaway blocks). */
	static Set<String> reservedIds(BotContext ctx) {
		Set<String> ids = new HashSet<>();
		for (String k : ctx.cfg().keepItems) {
			ids.add(k.contains(":") ? k : "minecraft:" + k);
		}
		ids.addAll(CropRules.seeds());
		for (Item i : BaritoneBridge.throwawayItems()) {
			ids.add(Ids.of(i));
		}
		return ids;
	}

	static boolean inKeepItems(BotContext ctx, String id) {
		String p = SmeltRules.path(id);
		for (String k : ctx.cfg().keepItems) {
			if (k.equalsIgnoreCase(id) || !p.isEmpty() && k.equalsIgnoreCase(p)) {
				return true;
			}
		}
		return false;
	}

	/** Inventory indices (0-35) that hold the one kept stack of each reserved id. */
	static Set<Integer> reservedSlots(BotContext ctx, Set<String> reservedIds) {
		List<DepositPolicy.Stack> stacks = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty()) {
				stacks.add(new DepositPolicy.Stack(i, Ids.of(s), s.getCount()));
			}
		}
		List<List<String>> groups = new ArrayList<>();
		for (String id : reservedIds) {
			groups.add(List.of(id));
		}
		return DepositPolicy.keepOneStackPerGroup(stacks, groups);
	}

	/** Usable count per id (outside reserved slots, plain stacks only) for the given ids. */
	static Map<String, Integer> usableInputs(BotContext ctx, List<String> ids, Set<Integer> reserved) {
		Map<String, Integer> out = new LinkedHashMap<>();
		for (String id : ids) {
			out.put(id, 0);
		}
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (s.isEmpty() || reserved.contains(i) || !plain(s)) {
				continue;
			}
			String id = Ids.of(s);
			if (out.containsKey(id)) {
				out.merge(id, s.getCount(), Integer::sum);
			}
		}
		return out;
	}

	/** No custom name/enchantments etc.: such stacks never merge with others in a furnace slot. */
	static boolean plain(ItemStack s) {
		return s.getComponentsPatch().isEmpty();
	}

	/** A usable fuel in the inventory. */
	record Fuel(String id, int burnTicks, int usable, int preference) {
	}

	/** Fuels in the inventory the config allows, best first (config order, then longer burning). */
	static List<Fuel> fuels(BotContext ctx, Set<Integer> reserved) {
		List<String> prefs = ctx.cfg().smelt.fuel;
		Map<String, int[]> acc = new LinkedHashMap<>(); // id -> {total, burn, preference}
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (s.isEmpty() || reserved.contains(i) || !plain(s)) {
				continue;
			}
			String id = Ids.of(s);
			int pref = FuelRules.preference(prefs, id);
			if (pref < 0 || FuelRules.forbidden(id, s.isDamageableItem())) {
				continue;
			}
			int burn = burnTicks(s);
			if (burn <= 0) {
				continue;
			}
			int[] a = acc.computeIfAbsent(id, k -> new int[] {0, burn, pref});
			a[0] += s.getCount();
		}
		List<Fuel> out = new ArrayList<>();
		for (Map.Entry<String, int[]> e : acc.entrySet()) {
			int[] a = e.getValue();
			if (a[0] > 0) {
				out.add(new Fuel(e.getKey(), a[1], a[0], a[2]));
			}
		}
		out.sort((x, y) -> x.preference() != y.preference() ? Integer.compare(x.preference(), y.preference())
				: Integer.compare(y.burnTicks(), x.burnTicks()));
		return out;
	}

	/** Item ids the config allows as fuel (for fetching from chests): stack test. */
	static boolean acceptableFuel(BotContext ctx, ItemStack s) {
		if (s.isEmpty() || !plain(s)) {
			return false;
		}
		String id = Ids.of(s);
		return FuelRules.preference(ctx.cfg().smelt.fuel, id) >= 0 && !FuelRules.forbidden(id, s.isDamageableItem())
				&& burnTicks(s) > 0;
	}

	/** Sum of burn ticks of all usable fuel. */
	static long fuelTicks(List<Fuel> fuels) {
		long t = 0;
		for (Fuel f : fuels) {
			t += (long) f.usable() * f.burnTicks();
		}
		return t;
	}

	/** Total count of an item id in the main inventory (0-35). */
	static int count(BotContext ctx, String id) {
		int n = 0;
		Inventory inv = ctx.player().getInventory();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && Ids.of(s).equals(id)) {
				n += s.getCount();
			}
		}
		return n;
	}
}
