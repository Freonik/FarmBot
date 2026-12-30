package dev.farmbot.seed;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.ItemRanks;
import dev.farmbot.task.ShulkerSession;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Shulkers;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Elytra flight to an x/z column with firework rockets: only elytras with Mending and Unbreaking are
 * worn, rockets are taken from a shulker box when the inventory has too few, the bot cruises high and
 * glides down to solid ground at the end, then takes the elytra off again (the armor module puts the
 * chestplate back on). While {@link #active} the survival modules do not take control. Client thread only.
 */
public final class Flight {
	public enum Result { RUNNING, DONE, FAILED }

	private enum Phase { OPEN_SKY, RESTOCK, EQUIP, TAKEOFF, CLIMB, CRUISE, LAND, UNEQUIP }

	/** Survival modules stay out while this is set (no eating or fleeing mid-air). */
	public static volatile boolean active;

	static final int MIN_DURABILITY = 40;
	/** Radius of the descending spiral above the landing spot. */
	static final double ORBIT = 22;
	private static final double BLOCKS_PER_ROCKET = 45;
	private static final int TAKEOFF_TIMEOUT = 20 * 8;

	private final int tx;
	private final int tz;
	private final int cruiseY;
	private Phase phase = Phase.OPEN_SKY;
	private long phaseStart = -1;
	private long lastRocket = -1000;
	private ShulkerSession restock;
	private int jumpTicks;
	private int takeoffTries;
	private BlockPos landing;
	private int climbTo;
	private BlockPos skySpot;
	private BlockPos avoid;
	/** Spiral radius for the current landing spot (narrower when something stands near it). */
	private double orbit = ORBIT;
	private int restockMoves;
	private boolean madeRoom;
	private boolean notEnoughRockets;

	/** The flight never started: too few rockets (the trip can still be walked). */
	public boolean notEnoughRockets() {
		return notEnoughRockets;
	}
	private long wallTurnUntil;
	private float wallYaw;
	/** Rockets ran out: land wherever possible (nearest safe ground in sight, no go-arounds). */
	private boolean outOfRockets;
	private String message = "";

	public Flight(int targetX, int targetZ, int cruiseY) {
		this(targetX, targetZ, cruiseY, null);
	}

	/**
	 * @param fixedLanding when it returns a spot, land exactly there (e.g. a ship's deck) instead of
	 *                     searching open ground; null (or a null spot) falls back to the open-ground search
	 */
	public Flight(int targetX, int targetZ, int cruiseY, java.util.function.Supplier<BlockPos> fixedLanding) {
		this.tx = targetX;
		this.tz = targetZ;
		this.cruiseY = cruiseY;
		this.fixedLanding = fixedLanding;
	}

	private final java.util.function.Supplier<BlockPos> fixedLanding;

	public String message() {
		return message;
	}

	private static volatile String lastMessage = "";

	public static String lastMessage() {
		return lastMessage;
	}

	/** Mid-air rescue: skip taking off from the ground, open the elytra right away and land on {@code ground}. */
	public static Flight rescue(int x, int z, int cruiseY, BlockPos ground) {
		Flight f = new Flight(x, z, cruiseY, () -> ground);
		f.phase = Phase.EQUIP;
		return f;
	}

	/** An elytra worth wearing: Mending and Unbreaking, and not nearly broken. */
	public static boolean goodElytra(ItemStack s) {
		if (!s.is(Items.ELYTRA) || InventoryUtil.remainingDurability(s) < MIN_DURABILITY) {
			return false;
		}
		boolean mending = false, unbreaking = false;
		for (Holder<Enchantment> e : s.getEnchantments().keySet()) {
			mending |= e.is(Enchantments.MENDING);
			unbreaking |= e.is(Enchantments.UNBREAKING);
		}
		return mending && unbreaking;
	}

	/** How far the rockets carried (inventory + shulker boxes) can fly. */
	public static double range(LocalPlayer p) {
		int boxes = Shulkers.unseenCount(p); // may hold rockets the server does not show
		return Math.max(0, (rocketsAvailable(p) - 12) * BLOCKS_PER_ROCKET) + (boxes > 0 ? 3000 : 0);
	}

	public static int rocketsNeeded(double distance) {
		return (int) Math.ceil(distance / BLOCKS_PER_ROCKET) + 12; // + climbs, detours and the landing
	}

	private static final Predicate<ItemStack> ROCKET = s -> s.is(Items.FIREWORK_ROCKET);

	/** Rockets in the inventory plus in shulker boxes. */
	public static int rocketsAvailable(LocalPlayer p) {
		int n = InventoryUtil.count(p, Set.of(Items.FIREWORK_ROCKET));
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(p, i);
			if (Shulkers.isShulker(s)) {
				var c = s.get(net.minecraft.core.component.DataComponents.CONTAINER);
				if (c != null) {
					n += c.nonEmptyItemCopyStream().filter(ROCKET).mapToInt(ItemStack::getCount).sum();
				}
			}
		}
		return n;
	}

	/** Can fly the distance from here: a good elytra (worn or carried) and enough rockets. */
	public static String cannotFly(LocalPlayer p, double distance) {
		boolean elytra = goodElytra(p.getItemBySlot(EquipmentSlot.CHEST)) || InventoryUtil.find(p, Flight::goodElytra) >= 0;
		if (!elytra) {
			return "no elytra with Mending + Unbreaking";
		}
		int need = rocketsNeeded(distance);
		int have = rocketsAvailable(p);
		if (have < need && Shulkers.unseenCount(p) > 0) {
			return null; // contents hidden by the server: the restock opens the boxes and looks
		}
		return have < need ? "only " + have + " rockets, " + need + " needed" : null;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		Log.info("flight: " + p);
	}

	private Result fail(String why) {
		active = false;
		lastMessage = why;
		message = why;
		Log.warn("flight: " + why);
		return Result.FAILED;
	}

	public void stop() {
		active = false;
	}

	public Result tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (phaseStart < 0) {
			phaseStart = ctx.tick();
		}
		long inPhase = ctx.tick() - phaseStart;
		double dist = Math.hypot(tx + 0.5 - p.getX(), tz + 0.5 - p.getZ());
		switch (phase) {
			case RESTOCK -> {
				int inInv = InventoryUtil.count(p, Set.of(Items.FIREWORK_ROCKET));
				if (restock != null) {
					var r = restock.tick(ctx);
					if (r == ShulkerSession.Result.RUNNING) {
						return Result.RUNNING;
					}
					String why = restock.message();
					restock = null;
					if (r == ShulkerSession.Result.FAILED) {
						if (why.startsWith("no free spot") && restockMoves < 3) {
							restockMoves++;
							avoid = p.blockPosition(); // no room for the box here: find another open spot first
							skySpot = null;
							Log.info("flight: no room for the rocket shulker here - moving");
							phase(ctx, Phase.OPEN_SKY);
							return Result.RUNNING;
						}
						if (probes == 0) {
							return fail("taking rockets out of the shulker box failed: " + why);
						}
						Log.info("flight: shulker box " + probes + ": " + why);
					}
				}
				int need = rocketsNeeded(dist);
				if (inInv < need && InventoryUtil.freeSlots(p) == 0 && Shulkers.holding(p, ROCKET) >= 0 && !madeRoom
						&& Shulkers.forFill(p) >= 0 && Shulkers.hasTripStashable(ctx)) {
					// full inventory: pack loot into a shulker box first so the rockets have somewhere to go
					madeRoom = true;
					BaritoneBridge.cancelAll();
					restock = new ShulkerSession(ShulkerSession.Mode.FILL, st -> Shulkers.tripStashable(ctx, st), 0);
					return Result.RUNNING;
				}
				if (inInv < need && InventoryUtil.freeSlots(p) > 0 && Shulkers.holding(p, ROCKET) >= 0) {
					BaritoneBridge.cancelAll();
					restock = new ShulkerSession(ShulkerSession.Mode.TAKE, ROCKET, Math.max(1, (need - inInv + 63) / 64));
					return Result.RUNNING;
				}
				if (inInv < need && InventoryUtil.freeSlots(p) > 0 && probes < Shulkers.unseenCount(p) && probes < 6) {
					// boxes that look empty: the server may hide shulker contents - open them and look
					BaritoneBridge.cancelAll();
					Log.info("flight: only " + inInv + " rockets known - looking inside shulker box " + (probes + 1));
					restock = new ShulkerSession(ShulkerSession.Mode.TAKE, ROCKET, Math.max(1, (need - inInv + 63) / 64)).probe(probes);
					probes++;
					return Result.RUNNING;
				}
				if (inInv < need) {
					notEnoughRockets = true;
					return fail("only " + inInv + " rockets, " + need + " needed for " + (int) dist + " blocks");
				}
				phase(ctx, Phase.EQUIP);
			}
			case OPEN_SKY -> {
				// never take off under a roof (inside a ship, a house, a cave): walk out to open sky first
				boolean here = openSky(ctx, p.blockPosition()) && p.onGround()
						&& (avoid == null || p.blockPosition().distSqr(avoid) > 16);
				if (here && (fullFloor(ctx, p.blockPosition()) || skySpot != null && skySpot.equals(p.blockPosition()))) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.RESTOCK);
					return Result.RUNNING;
				}
				if (skySpot == null || ctx.tick() % 100 == 0) {
					skySpot = findOpenSky(ctx, p.blockPosition(), avoid);
					if (skySpot == null) {
						return inPhase > 20 * 10 ? fail("no open sky nearby to take off from") : Result.RUNNING;
					}
					BaritoneBridge.goTo(skySpot);
				} else if (!BaritoneBridge.isGoalActive()) {
					BaritoneBridge.goTo(skySpot);
				}
				if (inPhase > 20 * 90) {
					return fail("could not get out to open sky (at " + p.blockPosition().toShortString() + ")");
				}
			}
			case EQUIP -> {
				if (goodElytra(p.getItemBySlot(EquipmentSlot.CHEST))) {
					active = true;
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.TAKEOFF);
					return Result.RUNNING;
				}
				if (!InventoryUtil.canClick(p)) {
					return inPhase > 100 ? fail("inventory busy") : Result.RUNNING;
				}
				int slot = InventoryUtil.find(p, Flight::goodElytra);
				if (slot < 0) {
					return fail("no elytra with Mending + Unbreaking");
				}
				if (inPhase % 10 == 0) {
					int from = InventoryUtil.menuSlot(slot);
					int chest = InventoryMenu.ARMOR_SLOT_START + ItemRanks.ArmorSlot.CHEST.ordinal();
					int id = p.inventoryMenu.containerId;
					var gm = ctx.mc().gameMode;
					Log.info("flight: equip try: chest=" + p.getItemBySlot(EquipmentSlot.CHEST).getItem() + " slot " + slot + "=" + InventoryUtil.get(p, slot).getItem()
							+ " carried=" + p.inventoryMenu.getCarried().getItem() + " menu=" + p.containerMenu.getClass().getSimpleName());
					gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
					gm.handleContainerInput(id, chest, 0, ContainerInput.PICKUP, p);
					gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
				}
				if (inPhase > 100) {
					ItemStack worn = p.getItemBySlot(EquipmentSlot.CHEST);
					for (var e : worn.getEnchantments().keySet()) {
						if (e.is(Enchantments.BINDING_CURSE)) {
							return fail("my chestplate has Curse of Binding - it cannot come off for the elytra");
						}
					}
					return fail("could not put the elytra on");
				}
			}
			case TAKEOFF -> {
				if (p.isFallFlying()) {
					climbTo = Math.max(cruiseY - 15, (int) p.getY() + 30);
					phase(ctx, Phase.CLIMB);
					rocket(ctx);
					return Result.RUNNING;
				}
				p.setXRot(-80f);
				if (p.onGround()) {
					jumpTicks = 0;
					p.jumpFromGround();
				} else {
					jumpTicks++;
					if (jumpTicks >= 3 && p.getDeltaMovement().y < 0.1 && p.tryToStartFallFlying()) {
						p.connection.send(new ServerboundPlayerCommandPacket(p, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
					}
				}
				if (inPhase > TAKEOFF_TIMEOUT) {
					if (++takeoffTries >= 3) {
						return fail("could not take off (no room to jump?)");
					}
					phase(ctx, Phase.TAKEOFF);
				}
			}
			case CLIMB -> {
				// straight up first: no buildings or cliffs in the way while still slow and low
				if (!p.isFallFlying()) {
					phase(ctx, Phase.TAKEOFF);
					return Result.RUNNING;
				}
				if (p.getY() >= climbTo || inPhase > 20 * 25) {
					phase(ctx, Phase.CRUISE);
					return Result.RUNNING;
				}
				boolean roof = blockedAlong(ctx, p, new Vec3(0, 1, 0), 8);
				p.setXRot(roof ? -30f : -80f); // something overhead: angle out from under it
				if (roof) {
					yawTo(p, tx + 0.5, tz + 0.5);
				}
				if (ctx.tick() - lastRocket > 22 && !rocket(ctx)) {
					return fail("out of rockets in the air");
				}
			}
			case CRUISE -> {
				if (!p.isFallFlying()) {
					// knocked out of the glide (bumped into something): on the ground start again, in the air re-open the elytra
					phase(ctx, p.onGround() && dist < 48 ? Phase.UNEQUIP : dist < 80 ? Phase.LAND : Phase.TAKEOFF);
					return Result.RUNNING;
				}
				if (!goodElytra(p.getItemBySlot(EquipmentSlot.CHEST)) && InventoryUtil.remainingDurability(p.getItemBySlot(EquipmentSlot.CHEST)) < 12) {
					swapElytraMidAir(ctx);
				}
				BlockPos deck = fixedLanding != null && dist < 400 ? fixedDeck(ctx) : null;
				if (dist < (deck != null ? 45 : 90)) {
					landRockets = 0;
					phase(ctx, Phase.LAND);
					return Result.RUNNING;
				}
				int safeY = Math.max(cruiseY, terrainAhead(ctx, p, 64) + 25);
				if (deck != null) {
					// descend on the way in: arrive ~15 degrees above the deck, no circling over the city
					safeY = Math.max(terrainAhead(ctx, p, 64) + 12, deck.getY() + 1 + (int) (dist * 0.27) + 4);
				}
				double dy = safeY - p.getY();
				float pitch = (float) Math.max(-40, Math.min(20, -dy * 1.2));
				boolean blocked = obstacleAhead(ctx, p);
				if (blocked) {
					pitch = -60f;
				}
				aim(p, pitch);
				double speed = p.getDeltaMovement().length();
				if (ctx.tick() - lastRocket > (blocked ? 8 : 25) && (speed < 1.5 || dy > 15 || blocked)) {
					if (!rocket(ctx)) {
						return fail("out of rockets in the air");
					}
				}
			}
			case LAND -> {
				if (p.onGround()) {
					Log.info("flight: touched down after " + inPhase / 20 + " s of landing, " + landRockets + " rockets used landing");
					phase(ctx, Phase.UNEQUIP);
					return Result.RUNNING;
				}
				if (!p.isFallFlying()) {
					// knocked out of the glide in the air (a bump, a wall): open the elytra again at once, never "land" mid-air
					if (p.getDeltaMovement().y < 0.05 && p.tryToStartFallFlying()) {
						p.connection.send(new ServerboundPlayerCommandPacket(p, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
						Log.info("flight: re-opened the elytra while landing at " + p.blockPosition().toShortString());
					}
					return Result.RUNNING;
				}
				if (landing == null || ctx.tick() % 20 == 0) {
					BlockPos l = fixedLanding != null && !outOfRockets ? fixedLanding.get() : null;
					if (l == null) {
						l = findLanding(ctx);
					}
					if (l != null) {
						landing = l;
						orbit = orbitFor(ctx.level(), l);
					}
				}
				if (landing == null) {
					// nothing safe in sight yet: keep the height, fly on toward the target
					aim(p, (float) Math.max(-30, Math.min(10, -(cruiseY - p.getY()) * 1.2)));
					if (ctx.tick() - lastRocket > 30 && p.getDeltaMovement().length() < 1.0 && !rocket(ctx)) {
						return fail("out of rockets in the air");
					}
					if (inPhase > 20 * 60) {
						return fail("found no safe ground to land on near " + tx + " " + tz);
					}
					return Result.RUNNING;
				}
				double lx = landing.getX() + 0.5, lz = landing.getZ() + 0.5;
				double hd = Math.hypot(lx - p.getX(), lz - p.getZ());
				double above = p.getY() - (landing.getY() + 1);
				Vec3 v = p.getDeltaMovement();
				// something between me and the spot (a wall, a tower): get above it first
				int pathTop = topAlong(ctx, p, lx, lz);
				if (hd > 6 && pathTop > landing.getY() + 3 && p.getY() < pathTop + 5) {
					yawTo(p, lx, lz);
					p.setXRot(-35f);
					if (ctx.tick() - lastRocket > 18 && v.length() < 1.2) {
						rocket(ctx);
					}
					if (ctx.tick() % 40 == 0) {
						Log.info("flight: climbing over " + pathTop + " on the way to the landing spot");
					}
					return Result.RUNNING;
				}
				if (ctx.tick() < wallTurnUntil) {
					p.setYRot(wallYaw); // turning away from a wall: hold the new heading for a second
					p.setXRot(5f);
					return Result.RUNNING;
				}
				Vec3 hv = p.getDeltaMovement();
				if (Math.hypot(hv.x, hv.z) > 0.5 && p.getY() - (landing == null ? p.getY() : landing.getY() + 1) > 3 && wallAhead(ctx, p)) {
					wallYaw = p.getYRot() + 70f; // a wall (not the ground below): turn away once, keep height
					wallTurnUntil = ctx.tick() + 20;
					Log.info("flight: wall ahead while landing at " + p.blockPosition().toShortString() + ", turning");
					if (p.getDeltaMovement().length() < 0.8) {
						rocket(ctx);
					}
					return Result.RUNNING;
				}
				if (ctx.tick() % 40 == 0) {
					Log.info(String.format(java.util.Locale.ROOT, "flight: land orbit=" + (int) orbit + " spot=%s hd=%.1f above=%.1f v=%.2f vy=%.2f flying=%s pitch=%.0f",
							landing.toShortString(), hd, above, v.length(), v.y, p.isFallFlying(), p.getXRot()));
				}
				if (above < -1) {
					yawTo(p, lx, lz);
					p.setXRot(-35f); // below the spot: climb
					if (ctx.tick() - lastRocket > 20) {
						rocket(ctx);
					}
				} else if (slowFalling(p)) {
					// slow falling: the glide barely sinks and a landing cannot hurt - head straight down onto the spot
					yawTo(p, lx, lz);
					float pitch = (float) Math.toDegrees(Math.atan2(above, Math.max(2, hd))) + 5f;
					p.setXRot(Math.max(10f, Math.min(60f, pitch)));
				} else if (fixedLanding != null && !outOfRockets && above <= hd * 0.6 + 4) {
					// fixed spot (a ship's deck): straight in, no circling - a glide of up to ~30 degrees
					yawTo(p, lx, lz);
					float pitch = (float) Math.toDegrees(Math.atan2(above, Math.max(3, hd)));
					p.setXRot(Math.max(3f, Math.min(30f, pitch)));
				} else if (above > hd * 0.2 + 3 && !outOfRockets || above > hd * 0.5 + 3) {
					// too high for a ~20 degree final: spiral down around the spot (radius ORBIT)
					double ang = Math.atan2(p.getZ() - lz, p.getX() - lx);
					if (hd > orbit + 10) {
						yawTo(p, lx, lz);
						p.setXRot(8f);
					} else {
						double tangent = ang + Math.PI / 2;
						double yaw = Math.toDegrees(Math.atan2(Math.sin(tangent), Math.cos(tangent))) - 90.0;
						yaw += Math.max(-30, Math.min(30, (hd - orbit) * 2.5)); // pull in when wide, out when tight
						p.setYRot((float) yaw);
						p.setXRot(22f);
					}
				} else {
					// final approach: a shallow glide (sinking ~0.2 blocks/tick) onto the spot
					yawTo(p, lx, lz);
					float pitch = (float) Math.toDegrees(Math.atan2(above, Math.max(3, hd)));
					p.setXRot(Math.max(3f, Math.min(12f, pitch)));
				}
				if (above < 3 && !slowFalling(p) && (v.y < -0.25 || v.length() > 0.9)) {
					p.setXRot(-6f); // flare: touch down slowly (no fall damage while sinking slower than 0.5)
				}
				if (inPhase > 20 * 240) {
					return fail("could not land near " + tx + " " + tz);
				}
			}
			case UNEQUIP -> {
				if (!p.onGround() && !solidBelow(ctx, p)) {
					if (inPhase < 10) {
						return Result.RUNNING; // a bounce on touchdown: wait for it to settle
					}
					// not on solid ground after all: keep the elytra; near the spot glide back in (no rocket into the ship)
					phase(ctx, dist < 80 ? Phase.LAND : Phase.TAKEOFF);
					return Result.RUNNING;
				}
				active = false;
				ItemStack chest = p.getItemBySlot(EquipmentSlot.CHEST);
				if (!chest.is(Items.ELYTRA) || InventoryUtil.freeSlots(p) == 0) {
					message = "landed at " + p.blockPosition().toShortString();
					return Result.DONE;
				}
				if (InventoryUtil.canClick(p) && inPhase % 10 == 0) {
					int chestSlot = InventoryMenu.ARMOR_SLOT_START + ItemRanks.ArmorSlot.CHEST.ordinal();
					ctx.mc().gameMode.handleContainerInput(p.inventoryMenu.containerId, chestSlot, 0, ContainerInput.QUICK_MOVE, p);
				}
				if (inPhase > 100) {
					message = "landed at " + p.blockPosition().toShortString() + " (elytra still on)";
					return Result.DONE;
				}
			}
		}
		return Result.RUNNING;
	}

	private void aim(LocalPlayer p, float pitch) {
		yawTo(p, tx + 0.5, tz + 0.5);
		p.setXRot(pitch);
	}

	private static void yawTo(LocalPlayer p, double x, double z) {
		p.setYRot((float) (Math.toDegrees(Math.atan2(z - p.getZ(), x - p.getX())) - 90.0));
	}

	private int landRockets;
	private int probes;
	private long deckAt = -1000;
	private BlockPos deckCache;

	private BlockPos fixedDeck(BotContext ctx) {
		if (ctx.tick() - deckAt >= 40) {
			deckAt = ctx.tick();
			deckCache = fixedLanding.get();
		}
		return deckCache;
	}

	/** Uses one rocket from the hotbar/inventory; when none is left the flight turns into a glide down (true). */
	private boolean rocket(BotContext ctx) {
		if (phase == Phase.LAND) {
			landRockets++;
		}
		LocalPlayer p = ctx.player();
		int slot = InventoryUtil.find(p, ROCKET);
		if (slot < 0) {
			if (!outOfRockets) {
				outOfRockets = true;
				Log.warn("flight: out of rockets - gliding down");
				ctx.chat().notifyOwners("Out of rockets in the air - gliding down at " + p.blockPosition().toShortString());
				phase = Phase.LAND;
				phaseStart = ctx.tick();
				landing = null;
			}
			return true;
		}
		if (InventoryUtil.select(ctx.mc(), p, slot) < 0 || !p.getMainHandItem().is(Items.FIREWORK_ROCKET)) {
			return true; // try again next tick
		}
		ctx.mc().gameMode.useItem(p, InteractionHand.MAIN_HAND);
		lastRocket = ctx.tick();
		return true;
	}

	private void swapElytraMidAir(BotContext ctx) {
		LocalPlayer p = ctx.player();
		int slot = InventoryUtil.find(p, Flight::goodElytra);
		if (slot < 0 || !InventoryUtil.canClick(p)) {
			return;
		}
		int from = InventoryUtil.menuSlot(slot);
		int chest = InventoryMenu.ARMOR_SLOT_START + ItemRanks.ArmorSlot.CHEST.ordinal();
		int id = p.inventoryMenu.containerId;
		var gm = ctx.mc().gameMode;
		gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
		gm.handleContainerInput(id, chest, 0, ContainerInput.PICKUP, p);
		gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
	}

	/** A block within 40 blocks along the flight direction (body centre, head and feet). */
	private static boolean obstacleAhead(BotContext ctx, LocalPlayer p) {
		Vec3 v = p.getDeltaMovement();
		if (v.lengthSqr() < 0.01) {
			return false;
		}
		double len = Math.max(20, Math.min(40, v.length() * 25));
		return blockedAlong(ctx, p, v.normalize(), len);
	}

	/** Highest block top on the line from here to (x, z), loaded chunks only. */
	private static int topAlong(BotContext ctx, LocalPlayer p, double x, double z) {
		var level = ctx.level();
		double dx = x - p.getX(), dz = z - p.getZ();
		double len = Math.hypot(dx, dz);
		int best = level.getMinY();
		for (double i = 0.5; i < len - 4; i += 0.7) { // fine steps: a 1-block wall must not slip between samples
			int bx = (int) Math.floor(p.getX() + dx / len * i), bz = (int) Math.floor(p.getZ() + dz / len * i);
			if (level.hasChunk(bx >> 4, bz >> 4)) {
				best = Math.max(best, level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz));
			}
		}
		return best;
	}

	/** Something solid within 0.6 blocks under the feet. */
	private static boolean solidBelow(BotContext ctx, LocalPlayer p) {
		return !ctx.level().noCollision(p, p.getBoundingBox().move(0, -0.6, 0));
	}

	private static boolean slowFalling(LocalPlayer p) {
		return p.hasEffect(net.minecraft.world.effect.MobEffects.SLOW_FALLING);
	}

	/** A solid 5x5 floor under the feet: room to put a shulker box down and to take off (not a narrow bow or ledge). */
	static boolean fullFloor(BotContext ctx, BlockPos feet) {
		var level = ctx.level();
		for (int ox = -2; ox <= 2; ox++) {
			for (int oz = -2; oz <= 2; oz++) {
				BlockPos f = feet.below().offset(ox, 0, oz);
				if (!level.getBlockState(f).isFaceSturdy(level, f, net.minecraft.core.Direction.UP)) {
					return false;
				}
			}
		}
		return true;
	}

	/** Nothing above the 3x3 columns around feet (the heightmap is at or below the feet), loaded chunks only. */
	static boolean openSky(BotContext ctx, BlockPos feet) {
		var level = ctx.level();
		for (int ox = -1; ox <= 1; ox++) {
			for (int oz = -1; oz <= 1; oz++) {
				int x = feet.getX() + ox, z = feet.getZ() + oz;
				if (!level.hasChunk(x >> 4, z >> 4) || level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) > feet.getY()) {
					return false;
				}
			}
		}
		return true;
	}

	/** The nearest standable spot under open sky within 24 blocks (tops of the heightmap), or null. */
	private static BlockPos findOpenSky(BotContext ctx, BlockPos from, BlockPos avoid) {
		var level = ctx.level();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		for (int dx = -24; dx <= 24; dx++) {
			for (int dz = -24; dz <= 24; dz++) {
				int x = from.getX() + dx, z = from.getZ() + dz;
				if (!level.hasChunk(x >> 4, z >> 4)) {
					continue;
				}
				int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
				if (top <= level.getMinY() + 1) {
					continue;
				}
				BlockPos feet = new BlockPos(x, top, z);
				if (avoid != null && feet.distSqr(avoid) <= 16) {
					continue;
				}
				BlockPos below = feet.below();
				if (!level.getBlockState(below).isFaceSturdy(level, below, net.minecraft.core.Direction.UP)
						|| !level.getBlockState(below).getFluidState().isEmpty() || !openSky(ctx, feet)) {
					continue;
				}
				// a 5x5 floor (room for a shulker box, no ledge) counts as 24 blocks closer
				double d = Math.sqrt(feet.distSqr(from)) - (fullFloor(ctx, feet) ? 24 : 0);
				if (d < bestD) {
					bestD = d;
					best = feet;
				}
			}
		}
		return best;
	}

	/** A wall within 14 blocks straight ahead (horizontal only, so the ground below does not count). */
	private static boolean wallAhead(BotContext ctx, LocalPlayer p) {
		Vec3 v = p.getDeltaMovement();
		Vec3 h = new Vec3(v.x, 0, v.z);
		if (h.lengthSqr() < 0.01) {
			return false;
		}
		return blockedAlong(ctx, p, h.normalize(), 14);
	}

	private static boolean blockedAlong(BotContext ctx, LocalPlayer p, Vec3 dir, double len) {
		for (double off : new double[] {-0.4, 0.5, 1.4}) {
			Vec3 from = p.position().add(0, off + 0.4, 0);
			Vec3 to = from.add(dir.scale(len));
			if (ctx.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).getType() != HitResult.Type.MISS) {
				return true;
			}
		}
		return false;
	}

	/** Highest block top under the next {@code ahead} blocks of the flight line (loaded chunks). */
	private int terrainAhead(BotContext ctx, LocalPlayer p, int ahead) {
		var level = ctx.level();
		double dx = tx + 0.5 - p.getX(), dz = tz + 0.5 - p.getZ();
		double len = Math.hypot(dx, dz);
		if (len < 1) {
			return level.getMinY();
		}
		int best = level.getMinY();
		for (int i = 0; i <= ahead; i += 4) {
			for (int side = -4; side <= 4; side += 4) {
				int x = (int) Math.floor(p.getX() + dx / len * i - dz / len * side);
				int z = (int) Math.floor(p.getZ() + dz / len * i + dx / len * side);
				if (level.hasChunk(x >> 4, z >> 4)) {
					best = Math.max(best, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z));
				}
			}
		}
		return best;
	}

	/**
	 * Flat open ground nearest to the target column (loaded chunks only), or null: a solid top block whose
	 * neighbours within 3 blocks are within 1 up / 2 down, and within 6 blocks nothing 6 higher or 4 lower
	 * (no walls or towers to glide into, no pillar tops or island edges to get stuck on).
	 */
	private BlockPos findLanding(BotContext ctx) {
		var level = ctx.level();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		boolean bestClear = false;
		int cx = outOfRockets ? ctx.player().getBlockX() : tx, cz = outOfRockets ? ctx.player().getBlockZ() : tz;
		for (int dx = -48; dx <= 48; dx += 2) {
			for (int dz = -48; dz <= 48; dz += 2) {
				int x = cx + dx, z = cz + dz;
				if (!level.hasChunk(x >> 4, z >> 4)) {
					continue;
				}
				int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
				if (top <= level.getMinY()) {
					continue; // void
				}
				BlockPos q = new BlockPos(x, top, z);
				var st = level.getBlockState(q);
				if (!st.isFaceSturdy(level, q, net.minecraft.core.Direction.UP) || !st.getFluidState().isEmpty()) {
					continue;
				}
				double d = dx * dx + dz * dz;
				if (d >= bestD && bestClear) {
					continue;
				}
				if (!open(level, x, z, top)) {
					continue;
				}
				boolean clear = clearCircle(level, x, z, top);
				if ((clear && !bestClear) || (clear == bestClear && d < bestD)) {
					bestD = d;
					best = q;
					bestClear = clear;
				}
			}
		}
		return best;
	}

	/** Nothing more than 5 above the spot within the spiral (samples every 4 blocks out to ORBIT + 4). */
	private static boolean clearCircle(net.minecraft.world.level.Level level, int x, int z, int top) {
		return clearCircle(level, x, z, top, (int) ORBIT + 4);
	}

	/** The widest spiral radius (22, 16, 12 or 8) with nothing more than 5 above the spot inside it. */
	private static double orbitFor(net.minecraft.world.level.Level level, BlockPos spot) {
		for (int r : new int[] {22, 16, 12, 8}) {
			if (clearCircle(level, spot.getX(), spot.getZ(), spot.getY(), r + 4)) {
				return r;
			}
		}
		return 6;
	}

	private static boolean clearCircle(net.minecraft.world.level.Level level, int x, int z, int top, int r) {
		for (int ox = -r; ox <= r; ox += 2) {
			for (int oz = -r; oz <= r; oz += 2) {
				int cx = x + ox, cz = z + oz;
				if (ox * ox + oz * oz > r * r) {
					continue;
				}
				if (level.hasChunk(cx >> 4, cz >> 4) && level.getHeight(Heightmap.Types.MOTION_BLOCKING, cx, cz) - 1 > top + 5) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean open(net.minecraft.world.level.Level level, int x, int z, int top) {
		for (int ox = -6; ox <= 6; ox++) {
			for (int oz = -6; oz <= 6; oz++) {
				int cx = x + ox, cz = z + oz;
				if (!level.hasChunk(cx >> 4, cz >> 4)) {
					return false;
				}
				int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING, cx, cz) - 1;
				boolean near = Math.abs(ox) <= 3 && Math.abs(oz) <= 3;
				if (h > (near ? top + 1 : top + 6)) {
					return false; // a wall or tower right beside it
				}
				if (h < top - (near ? 2 : 4)) {
					return false; // the top of a pillar / tower or an island edge, not open ground
				}
			}
		}
		return true;
	}
}
