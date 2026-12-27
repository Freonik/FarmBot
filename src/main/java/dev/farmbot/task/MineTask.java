package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.logic.MiningTarget;
import dev.farmbot.logic.OreTable;
import dev.farmbot.logic.Events;
import dev.farmbot.core.Log;
import net.minecraft.tags.BiomeTags;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mines blocks with Baritone until {@code count} drop items were picked up. Also used by "wood"
 * (logs, with sapling replanting). Progress is measured by inventory gains of the drop items, so it
 * survives suspension, deposits and Baritone restarts.
 */
public final class MineTask extends WorkTask {
	private static final int GRACE_TICKS = 60;
	private static final int INACTIVE_LIMIT = 80;
	private static final int STUMP_SCAN_RADIUS = 5;
	private static final int MAX_STUMPS = 64;

	private final MiningTarget target;
	private final boolean wood;
	private final List<Block> blocks = new ArrayList<>();
	private final Set<Item> drops = new LinkedHashSet<>();
	private int collected;
	private int lastCount;
	private long lastProgressTick;
	private long issuedTick;
	private int inactiveTicks;
	private boolean needReissue;
	private long plantCooldownUntil;
	private int planted;
	/** Positions where a tree trunk stood on dirt -> log id (for the matching sapling). */
	private final Map<BlockPos, String> stumps = new LinkedHashMap<>();

	public MineTask(BotCommand command, MiningTarget target, boolean wood) {
		this(command, target, wood, false);
	}

	/** @param webs cobweb mode: counts cobweb or string, prefers shears, explores if none are known */
	public MineTask(BotCommand command, MiningTarget target, boolean wood, boolean webs) {
		super(command);
		this.target = target;
		this.wood = wood;
		this.webs = webs;
	}

	private final boolean webs;
	private CaveMiner caves;
	private boolean caveActive;
	/** auto mode, stage 1 (Baritone's normal nearby search) is running. */
	private boolean autoNormal;
	private WebBreaker webBreaker;
	/** cobwebs found by the direct scan are being broken (no Baritone mine process). */
	private boolean webDirect;
	private long lastWebScan;

	private boolean excludeSilk;

	/** The cave miner never picks a Silk Touch pickaxe (xp ore mining: Silk Touch drops no XP). */
	public void excludeSilkTouch() {
		excludeSilk = true;
	}

	private void startCaves() {
		caves = new CaveMiner(new java.util.HashSet<>(blocks), layer, layerY, target.requiredPickTier());
		caves.excludeSilkTouch = excludeSilk;
		caveActive = true;
	}
	private String mode = "";
	/** Ore layer used for strip mining when no ore is known (null = none). */
	private OreTable.Layer layer;
	private int layerY = Integer.MIN_VALUE;
	private boolean layerReported;
	private long exploreSince = -1;
	private int cobwebs;
	private int strings;
	private Item cobwebItem;
	private Item stringItem;

	/** Strip-mining Y (for status), or null. */
	public Integer layerY() {
		return layer == null ? null : layerY;
	}

	public String mode() {
		return mode;
	}

	public List<Block> targetBlocks() {
		return blocks;
	}

	@Override
	public boolean gathers() {
		return true;
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		for (String id : target.blockIds()) {
			Ids.block(id).ifPresent(b -> {
				if (!blocks.contains(b)) {
					blocks.add(b);
				}
			});
		}
		if (blocks.isEmpty()) {
			return TaskStatus.failed("unknown block '" + target.displayName() + "'");
		}
		if (!target.dropItemIds().isEmpty()) {
			for (String id : target.dropItemIds()) {
				Ids.item(id).ifPresent(drops::add);
			}
		}
		if (drops.isEmpty()) {
			for (Block b : blocks) {
				Item item = b.asItem();
				if (item != null && item != Items.AIR) {
					drops.add(item);
				}
			}
		}
		if (drops.isEmpty()) {
			return TaskStatus.failed("'" + target.displayName() + "' has no item to collect");
		}
		TaskStatus tool = checkTools(ctx);
		if (tool != null) {
			return tool;
		}
		TaskStatus where = setupLayer(ctx);
		if (where != null) {
			return where;
		}
		applyYRange(ctx);
		if (webs) {
			cobwebItem = Ids.item("minecraft:cobweb").orElse(null);
			stringItem = Ids.item("minecraft:string").orElse(null);
			boolean shears = InventoryUtil.find(ctx.player(), st -> Ids.of(st).equals("minecraft:shears")
					&& dev.farmbot.util.ToolGuard.usable(st, ctx.cfg().toolLimits())) >= 0;
			// shears give the cobweb itself; with useSwordToMine off Baritone's ToolSet picks the shears
			BaritoneBridge.setUseSwordToMine(!shears);
			BaritoneBridge.setExploreForBlocks(false);
			if (WebBreaker.toolSlot(ctx) < 0) {
				return TaskStatus.failedNoTool("cobwebs need shears or a sword above their durability limit (by hand they drop nothing)",
						"shears", 0);
			}
			// first a direct scan of the loaded world nearby (spread over ticks); Baritone/explore only if none
			webBreaker = new WebBreaker();
			webBreaker.rescan(ctx);
			webDirect = true;
			lastCount = InventoryUtil.count(ctx.player(), drops);
			lastProgressTick = ctx.tick();
			return TaskStatus.RUNNING;
		}
		lastCount = InventoryUtil.count(ctx.player(), drops);
		lastProgressTick = ctx.tick();
		if (layer != null) {
			mode = command.mode().isEmpty() ? ctx.cfg().mineMode : command.mode();
			var first = dev.farmbot.logic.MineStages.first(mode);
			if (first == dev.farmbot.logic.MineStages.Stage.CAVES) {
				if (!BaritoneBridge.available()) {
					return TaskStatus.failed("Baritone is not available");
				}
				startCaves();
				return TaskStatus.RUNNING;
			}
			if (first == dev.farmbot.logic.MineStages.Stage.NEARBY) {
				// auto, stage 1: Baritone's normal search for ores it already knows or sees nearby
				// (no strip mining yet); then caves, then strip mining at the layer
				autoNormal = true;
				BaritoneBridge.setExploreForBlocks(false);
			}
		}
		return issue(ctx) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
	}

	/** Ore height knowledge: dimension/biome check and the strip-mining Y for Baritone. */
	private TaskStatus setupLayer(BotContext ctx) {
		String key = null;
		for (String id : target.blockIds()) {
			key = OreTable.oreKey(id);
			if (key != null) {
				break;
			}
		}
		layer = OreTable.layer(key);
		if (layer == null) {
			return null;
		}
		if (!layer.dimension().equals(ctx.dimension())) {
			String where = layer.dimension().endsWith("the_nether") ? "the Nether" : "the Overworld";
			return TaskStatus.failed(target.displayName() + " only generates in " + where + " - I am in " + ctx.dimension());
		}
		var pos = ctx.player().blockPosition();
		if (!OreTable.inBiome(layer, biomeId(ctx, pos))) {
			return TaskStatus.failed(target.displayName() + " only generates in " + String.join(", ", layer.biomes())
					+ " - I am in " + biomeId(ctx, pos));
		}
		layerY = OreTable.clampedBestY(layer, ctx.level().getMinY(), ctx.level().getMaxY());
		var biome = ctx.level().getBiome(pos.getX(), pos.getY(), pos.getZ());
		boolean water = biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN) || biome.is(BiomeTags.IS_RIVER);
		layerY = Math.max(ctx.level().getMinY() + 6, OreTable.waterSafeY(layer, layerY, water));
		lastInBiome = pos.immutable();
		BaritoneBridge.setMiningLayer(layerY);
		return null;
	}

	/** A running shulker round trip (stash loot / take a pickaxe or food), or null. */
	private ShulkerSession shulker;
	private long shulkerCooldownUntil;

	private void startShulker(BotContext ctx, ShulkerSession s) {
		BaritoneBridge.cancelAll();
		shulker = s;
	}

	/** Runs the shulker session; true while it runs (the mining tick waits). */
	private boolean shulkerTick(BotContext ctx) {
		if (shulker == null) {
			return false;
		}
		ShulkerSession.Result r = shulker.tick(ctx);
		if (r == ShulkerSession.Result.RUNNING) {
			return true;
		}
		if (r == ShulkerSession.Result.FAILED) {
			shulkerCooldownUntil = ctx.tick() + 20 * 60;
			ctx.chat().notifyOwners("Shulker: " + shulker.message());
		}
		shulker = null;
		lastCount = InventoryUtil.count(ctx.player(), drops);
		lastProgressTick = ctx.tick();
		if (!caveActive && !webDirect) {
			needReissue = true;
		}
		return false;
	}

	/** Out of food (none edible in the inventory) but a shulker holds some: take one stack out. */
	private boolean restockFood(BotContext ctx) {
		var p = ctx.player();
		java.util.function.Predicate<ItemStack> food = st -> st.has(net.minecraft.core.component.DataComponents.FOOD)
				&& dev.farmbot.logic.FoodChooser.edible(Ids.of(st));
		if (InventoryUtil.find(p, food) >= 0 || dev.farmbot.util.Shulkers.holding(p, food) < 0 || InventoryUtil.freeSlots(p) == 0) {
			return false;
		}
		startShulker(ctx, new ShulkerSession(ShulkerSession.Mode.TAKE, food, 1));
		return true;
	}

	/** Y range Baritone may mine targets in (inclusive), or null for no limit. */
	private int[] yRange;

	/** Default band for ancient debris (x-ray style digging between Y 10 and 20); else only "mine ... y10-20". */
	static int[] yRangeFor(BotCommand command, String oreKey) {
		if (command.hasYRange()) {
			return new int[] {command.minY(), command.maxY()};
		}
		return "ancient_debris".equals(oreKey) ? new int[] {10, 20} : null;
	}

	private void applyYRange(BotContext ctx) {
		yRange = yRangeFor(command, layer == null ? null : layer.ore());
		if (yRange == null) {
			return;
		}
		BaritoneBridge.setMiningYRange(yRange[0], yRange[1], ctx.level().getMinY());
		if (layer != null) {
			layerY = Math.max(yRange[0], Math.min(yRange[1], layerY));
			BaritoneBridge.setMiningLayer(layerY);
		}
	}

	private BlockPos lastInBiome;
	private boolean returningToBiome;

	static String biomeId(BotContext ctx, BlockPos p) {
		return ctx.level().getBiome(p.getX(), p.getY(), p.getZ()).unwrapKey().map(k -> k.identifier().toString()).orElse("unknown");
	}

	/**
	 * Biome-limited ores (emerald): while tunnelling, stay in the ore's biomes - walk back to the last
	 * position inside one when the tunnel leaves them.
	 */
	private void keepInBiome(BotContext ctx) {
		if (layer == null || layer.biomes() == null || ctx.tick() % 40 != 0) {
			return;
		}
		BlockPos me = ctx.player().blockPosition();
		boolean inside = OreTable.inBiome(layer, biomeId(ctx, me));
		if (inside) {
			lastInBiome = me.immutable();
			if (returningToBiome) {
				returningToBiome = false;
				issue(ctx);
			}
		} else if (!returningToBiome && lastInBiome != null) {
			returningToBiome = true;
			Log.info("left the " + target.displayName() + " biomes at " + me.toShortString() + ", going back to " + lastInBiome.toShortString());
			BaritoneBridge.cancelAll();
			BaritoneBridge.goTo(lastInBiome);
			needReissue = false;
			issuedTick = ctx.tick();
		}
	}

	private boolean issue(BotContext ctx) {
		issuedTick = ctx.tick();
		inactiveTicks = 0;
		needReissue = false;
		return BaritoneBridge.mine(blocks);
	}

	private TaskStatus checkTools(BotContext ctx) {
		int need = target.requiredPickTier();
		if (need <= 0) {
			return null;
		}
		int have = dev.farmbot.util.ToolGuard.bestUsablePickaxeTier(ctx);
		if (have < need && ctx.cfg().useShulkers && shulker == null && InventoryUtil.freeSlots(ctx.player()) > 0) {
			java.util.function.Predicate<ItemStack> pick = st -> ItemRanks.isPickaxe(Ids.of(st)) && ItemRanks.pickaxeTier(Ids.of(st)) >= need
					&& dev.farmbot.util.ToolGuard.usable(st, ctx.cfg().toolLimits());
			if (dev.farmbot.util.Shulkers.holding(ctx.player(), pick) >= 0) {
				startShulker(ctx, new ShulkerSession(ShulkerSession.Mode.TAKE, pick, 1));
				return TaskStatus.RUNNING;
			}
		}
		if (have < need) {
			return TaskStatus.failedNoTool(have == 0
					? "no usable pickaxe left (need " + tierName(need) + " or better)"
					: "need a " + tierName(need) + " pickaxe or better (best usable: " + tierName(have) + ")", "pickaxe", need);
		}
		return null;
	}

	static String tierName(int tier) {
		return switch (tier) {
			case ItemRanks.TIER_WOOD -> "wooden";
			case ItemRanks.TIER_STONE -> "stone";
			case ItemRanks.TIER_IRON -> "iron";
			case ItemRanks.TIER_DIAMOND -> "diamond";
			default -> "any";
		};
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		int now = InventoryUtil.count(ctx.player(), drops);
		if (now > lastCount) {
			collected += now - lastCount;
			lastProgressTick = ctx.tick();
		}
		lastCount = now;
		if (webs) {
			countWebs(ctx);
		}
		if (shulkerTick(ctx)) {
			return TaskStatus.RUNNING;
		}
		if (ctx.cfg().useShulkers && !webs && !wood && ctx.tick() >= shulkerCooldownUntil && ctx.tick() % 10 == 5) {
			var p = ctx.player();
			if (InventoryUtil.freeSlots(p) <= dev.farmbot.logic.ShulkerPolicy.FREE_SLOTS_TRIGGER
					&& dev.farmbot.util.Shulkers.forFill(p) >= 0 && dev.farmbot.util.Shulkers.hasStashable(ctx)) {
				startShulker(ctx, new ShulkerSession(ShulkerSession.Mode.FILL, st -> dev.farmbot.util.Shulkers.stashable(ctx, st), 0));
				return TaskStatus.RUNNING;
			}
			if (ctx.tick() % 200 == 5 && restockFood(ctx)) {
				return TaskStatus.RUNNING;
			}
		}
		if (ctx.cfg().dropJunk && !webs && ctx.tick() % 10 == 0) {
			java.util.Set<String> keep = new java.util.HashSet<>();
			for (Item it : drops) {
				keep.add(Ids.of(it));
			}
			if (dev.farmbot.util.JunkDropper.dropOne(ctx, keep)) {
				lastCount = InventoryUtil.count(ctx.player(), drops);
			}
		}
		keepInBiome(ctx);
		if (returningToBiome) {
			if (ctx.tick() - issuedTick > 20 * 60) {
				return TaskStatus.failed("left the " + target.displayName() + " biomes and could not get back");
			}
			return TaskStatus.RUNNING;
		}
		if (layer != null && !layerReported && ctx.tick() % 20 == 0 && BaritoneBridge.isBranchMining()) {
			layerReported = true;
			Log.event(Events.Type.ORE_LAYER, OreTable.oreKey(target.blockIds().get(0)) + " y=" + layerY);
			ctx.chat().reply(ctx.bot().tasks().owner(), "No " + target.displayName() + " known nearby - strip mining at Y " + layerY);
		}
		if (collected >= command.count()) {
			return TaskStatus.done("collected=" + collected);
		}
		if (ctx.tick() % 20 == 0) {
			TaskStatus tool = checkTools(ctx);
			if (tool != null) {
				return tool;
			}
		}
		if (InventoryUtil.freeSlots(ctx.player()) == 0) {
			if (!ctx.cfg().autoDeposit || ctx.cfg().home == null || !ctx.inHomeDimension()) {
				return TaskStatus.failed("inventory full" + (ctx.cfg().home == null ? " and no home set" : ""));
			}
			// AutoDepositModule takes over on this tick; keep waiting.
		}
		if (caveActive) {
			return caveTick(ctx);
		}
		if (webDirect) {
			return webTick(ctx);
		}
		if (wood) {
			replant(ctx);
		}
		if (needReissue && ctx.tick() >= plantCooldownUntil) {
			if (!issue(ctx)) {
				return TaskStatus.failed("Baritone is not available");
			}
		}
		if (!needReissue && ctx.tick() - issuedTick > GRACE_TICKS) {
			if (BaritoneBridge.isMining()) {
				inactiveTicks = 0;
				exploreSince = -1;
			} else if (webs && ctx.cfg().webExploreSeconds > 0) {
				TaskStatus st = exploreForWebs(ctx);
				if (st != null) {
					return st;
				}
			} else if (autoNormal && ++inactiveTicks > INACTIVE_LIMIT / 4) {
				// nothing known nearby: next auto stage (caves)
				autoNormal = false;
				BaritoneBridge.cancelAll();
				if (dev.farmbot.logic.MineStages.next(mode, dev.farmbot.logic.MineStages.Stage.NEARBY)
						== dev.farmbot.logic.MineStages.Stage.CAVES) {
					Log.info("auto: no known " + target.displayName() + " nearby, trying caves");
					lastProgressTick = ctx.tick();
					startCaves();
				}
				return TaskStatus.RUNNING;
			} else if (!autoNormal && ++inactiveTicks > INACTIVE_LIMIT) {
				return TaskStatus.failed("Baritone stopped mining (no more " + target.displayName()
						+ " found nearby?) collected=" + collected);
			}
		}
		if (exploreSince < 0 && ctx.tick() - lastProgressTick > ctx.cfg().taskStallSeconds * 20L) {
			return TaskStatus.failed("no progress for " + ctx.cfg().taskStallSeconds + "s, collected=" + collected);
		}
		return TaskStatus.RUNNING;
	}

	// ------------------------------------------------------------------ caves

	private TaskStatus caveTick(BotContext ctx) {
		CaveMiner.Result r = caves.tick(ctx);
		boolean noCaves = caves.scanned() && !caves.anyRegion();
		if (r == CaveMiner.Result.RUNNING && !(mode.equals("auto") && noCaves)) {
			if (ctx.tick() - lastProgressTick > ctx.cfg().taskStallSeconds * 20L) {
				return TaskStatus.failed("no progress for " + ctx.cfg().taskStallSeconds + "s in caves, collected=" + collected);
			}
			return TaskStatus.RUNNING;
		}
		caves.stop(ctx);
		if (dev.farmbot.logic.MineStages.next(mode, dev.farmbot.logic.MineStages.Stage.CAVES) == dev.farmbot.logic.MineStages.Stage.DONE) {
			return TaskStatus.failed((r == CaveMiner.Result.TIMEOUT ? "cave time limit reached" : "no more caves") + ", collected="
					+ collected);
		}
		caveActive = false;
		BaritoneBridge.setMiningLayer(layerY); // strip mining: Baritone explores along the layer when nothing is known
		ctx.chat().reply(ctx.bot().tasks().owner(), (noCaves ? "No caves in the ore band" : r == CaveMiner.Result.TIMEOUT
				? "Cave time limit reached" : "No more caves") + " - strip mining at Y " + layerY);
		lastProgressTick = ctx.tick();
		return issue(ctx) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
	}

	// ------------------------------------------------------------------ cobwebs

	private int lastCobwebs = -1;
	private int lastStrings = -1;

	private void countWebs(BotContext ctx) {
		int c = cobwebItem == null ? 0 : InventoryUtil.count(ctx.player(), java.util.Set.of(cobwebItem));
		int s = stringItem == null ? 0 : InventoryUtil.count(ctx.player(), java.util.Set.of(stringItem));
		if (lastCobwebs >= 0 && c > lastCobwebs) {
			cobwebs += c - lastCobwebs;
		}
		if (lastStrings >= 0 && s > lastStrings) {
			strings += s - lastStrings;
		}
		lastCobwebs = c;
		lastStrings = s;
	}

	private TaskStatus webTick(BotContext ctx) {
		WebBreaker.Result r = webBreaker.tick(ctx);
		if (r == WebBreaker.Result.NO_TOOL) {
			return TaskStatus.failedNoTool("no shears or sword above its durability limit left, collected=" + collected, "shears", 0);
		}
		if (r == WebBreaker.Result.NONE_LEFT) {
			if (webBreaker.found()) {
				webBreaker.rescan(ctx); // we broke/skipped some: look again (skipped ones stay excluded)
				return TaskStatus.RUNNING;
			}
			webDirect = false; // none left nearby: Baritone / exploring
			BaritoneBridge.cancelAll();
			webBreaker.rescan(ctx); // background scans while exploring
			return issue(ctx) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
		}
		if (ctx.tick() - lastProgressTick > ctx.cfg().taskStallSeconds * 20L) {
			return TaskStatus.failed("no progress for " + ctx.cfg().taskStallSeconds + "s, collected=" + collected);
		}
		return TaskStatus.RUNNING;
	}

	/** No cobweb known: explore (time limited) and look for cobwebs in the loaded world now and then. */
	private TaskStatus exploreForWebs(BotContext ctx) {
		if (webBreaker != null && webBreaker.scanTick(ctx)) {
			if (webBreaker.found()) {
				BaritoneBridge.cancelAll();
				webDirect = true; // direct scan found some: break them ourselves
				exploreSince = -1;
				return null;
			}
			if (ctx.tick() - lastWebScan >= 100) {
				lastWebScan = ctx.tick();
				webBreaker.rescan(ctx);
			}
		}
		if (exploreSince < 0) {
			exploreSince = ctx.tick();
			var p = ctx.player().blockPosition();
			BaritoneBridge.explore(p.getX(), p.getZ());
			ctx.chat().reply(ctx.bot().tasks().owner(), "No cobwebs known nearby - exploring for up to "
					+ ctx.cfg().webExploreSeconds + " s");
			return null;
		}
		if (ctx.tick() - exploreSince > ctx.cfg().webExploreSeconds * 20L) {
			return TaskStatus.failed("no cobwebs found within " + ctx.cfg().webExploreSeconds + " s of exploring, collected="
					+ collected);
		}
		return null;
	}

	// ------------------------------------------------------------------ replanting

	private BlockPos pendingSoil;
	private long pendingSince;

	private void replant(BotContext ctx) {
		if (pendingSoil != null) {
			if (ctx.tick() > pendingSince) {
				finishPlant(ctx);
			} else {
				Look.at(ctx.player(), plantHit(pendingSoil));
			}
			return;
		}
		if (InventoryUtil.find(ctx.player(), s -> s.is(ItemTags.SAPLINGS)) < 0) {
			stumps.clear();
			return;
		}
		if (ctx.tick() % 10 == 0) {
			scanStumps(ctx);
		}
		if (ctx.tick() < plantCooldownUntil || ctx.player().containerMenu != ctx.player().inventoryMenu) {
			return;
		}
		var it = stumps.entrySet().iterator();
		while (it.hasNext()) {
			var e = it.next();
			BlockPos pos = e.getKey();
			BlockState state = ctx.level().getBlockState(pos);
			if (state.is(BlockTags.LOGS)) {
				continue; // still standing
			}
			BlockPos soil = pos.below();
			if (!state.isAir() || !ctx.level().getBlockState(soil).is(BlockTags.DIRT)) {
				it.remove();
				continue;
			}
			if (!ctx.player().isWithinBlockInteractionRange(soil, -0.5)) {
				continue;
			}
			it.remove();
			plant(ctx, soil, e.getValue());
			return;
		}
	}

	private void scanStumps(BotContext ctx) {
		BlockPos me = ctx.player().blockPosition();
		int r = STUMP_SCAN_RADIUS;
		for (BlockPos p : BlockPos.betweenClosed(me.offset(-r, -2, -r), me.offset(r, 2, r))) {
			if (stumps.size() >= MAX_STUMPS) {
				return;
			}
			BlockState s = ctx.level().getBlockState(p);
			if (s.is(BlockTags.LOGS)
					&& ctx.level().getBlockState(p.below()).is(BlockTags.DIRT)
					&& !stumps.containsKey(p)) {
				stumps.put(p.immutable(), Ids.of(s.getBlock()));
			}
		}
	}

	/** Prepares planting: stop Baritone, put the sapling in hand and turn; the click follows next tick. */
	private void plant(BotContext ctx, BlockPos soil, String logId) {
		String wanted = logId.endsWith("mangrove_log") ? "minecraft:mangrove_propagule" : logId.replace("_log", "_sapling");
		int slot = InventoryUtil.find(ctx.player(), s -> Ids.of(s).equals(wanted));
		if (slot < 0) {
			slot = InventoryUtil.find(ctx.player(), s -> s.is(ItemTags.SAPLINGS));
		}
		if (slot < 0) {
			return;
		}
		BaritoneBridge.cancelAll();
		needReissue = true;
		plantCooldownUntil = ctx.tick() + 10;
		if (InventoryUtil.select(ctx.mc(), ctx.player(), slot) < 0) {
			return;
		}
		Look.at(ctx.player(), plantHit(soil));
		pendingSoil = soil;
		pendingSince = ctx.tick();
	}

	private static Vec3 plantHit(BlockPos soil) {
		return new Vec3(soil.getX() + 0.5, soil.getY() + 1.0, soil.getZ() + 0.5);
	}

	/** Second half of planting, one tick after turning (the rotation has reached the server). */
	private void finishPlant(BotContext ctx) {
		BlockPos soil = pendingSoil;
		pendingSoil = null;
		ItemStack held = ctx.player().getMainHandItem();
		if (!held.is(ItemTags.SAPLINGS) || !ctx.level().getBlockState(soil.above()).isAir()
				|| !ctx.player().isWithinBlockInteractionRange(soil, 0.0)) {
			return;
		}
		Vec3 hit = plantHit(soil);
		Look.at(ctx.player(), hit);
		var result = ctx.mc().gameMode.useItemOn(ctx.player(), InteractionHand.MAIN_HAND,
				new BlockHitResult(hit, Direction.UP, soil, false));
		if (result.consumesAction()) {
			planted++;
		}
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		pendingSoil = null;
		if (caves != null) {
			caves.stop(ctx);
		}
		if (webBreaker != null) {
			webBreaker.stop(ctx);
		}
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		lastProgressTick = ctx.tick();
		if (caveActive) {
			caves.resume(ctx);
			return;
		}
		if (webDirect) {
			webBreaker.resume(ctx); // re-path to the current web with fresh timers
			return;
		}
		issue(ctx);
	}

	@Override
	public void stop(BotContext ctx) {
		if (caves != null) {
			caves.stop(ctx);
		}
		BaritoneBridge.cancelAll();
		if (shulker != null && shulker.leftBehind(ctx) != null) {
			ctx.chat().notifyOwners("Stopped while using a shulker box - it is still at " + shulker.leftBehind(ctx).toShortString());
		}
		if (yRange != null) {
			BaritoneBridge.clearMiningYRange();
		}
		if (layer != null) {
			BaritoneBridge.clearMiningLayer();
		}
		if (webs) {
			BaritoneBridge.restoreUseSwordToMine();
			BaritoneBridge.clearMiningLayer(); // also restores exploreForBlocks
		}
	}

	@Override
	public String progress() {
		if (webs) {
			return collected + "/" + command.count() + " (cobweb " + cobwebs + ", string " + strings + ")"
					+ (exploreSince >= 0 ? " exploring" : "");
		}
		String what = drops.isEmpty() ? target.displayName() : Ids.shortId(Ids.of(drops.iterator().next()));
		return collected + "/" + command.count() + " " + what + (planted > 0 ? ", replanted " + planted : "")
				+ (layer != null ? (caveActive ? ", mode " + mode + ", " + caves.describe()
						: autoNormal ? ", mode auto, nearby search" : ", mode " + (mode.isEmpty() ? "strip" : mode)
						+ ", searching at Y " + layerY) : "");
	}
}
