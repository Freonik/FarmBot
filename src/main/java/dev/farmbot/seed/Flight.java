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

	private enum Phase { RESTOCK, EQUIP, TAKEOFF, CRUISE, LAND, UNEQUIP }

	/** Survival modules stay out while this is set (no eating or fleeing mid-air). */
	public static volatile boolean active;

	static final int MIN_DURABILITY = 40;
	private static final double BLOCKS_PER_ROCKET = 35;
	private static final int TAKEOFF_TIMEOUT = 20 * 8;

	private final int tx;
	private final int tz;
	private final int cruiseY;
	private Phase phase = Phase.RESTOCK;
	private long phaseStart = -1;
	private long lastRocket = -1000;
	private ShulkerSession restock;
	private int jumpTicks;
	private int takeoffTries;
	private BlockPos landing;
	private String message = "";

	public Flight(int targetX, int targetZ, int cruiseY) {
		this.tx = targetX;
		this.tz = targetZ;
		this.cruiseY = cruiseY;
	}

	public String message() {
		return message;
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

	public static int rocketsNeeded(double distance) {
		return (int) Math.ceil(distance / BLOCKS_PER_ROCKET) + 12;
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
		return have < need ? "only " + have + " rockets, " + need + " needed" : null;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		Log.info("flight: " + p);
	}

	private Result fail(String why) {
		active = false;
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
					restock = null;
					if (r == ShulkerSession.Result.FAILED) {
						return fail("taking rockets out of the shulker box failed");
					}
				}
				int need = rocketsNeeded(dist);
				if (inInv < need && InventoryUtil.freeSlots(p) > 0 && Shulkers.holding(p, ROCKET) >= 0) {
					BaritoneBridge.cancelAll();
					restock = new ShulkerSession(ShulkerSession.Mode.TAKE, ROCKET, Math.max(1, (need - inInv + 63) / 64));
					return Result.RUNNING;
				}
				if (inInv < need) {
					return fail("only " + inInv + " rockets, " + need + " needed for " + (int) dist + " blocks");
				}
				phase(ctx, Phase.EQUIP);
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
					gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
					gm.handleContainerInput(id, chest, 0, ContainerInput.PICKUP, p);
					gm.handleContainerInput(id, from, 0, ContainerInput.PICKUP, p);
				}
				if (inPhase > 100) {
					return fail("could not put the elytra on");
				}
			}
			case TAKEOFF -> {
				if (p.isFallFlying()) {
					phase(ctx, Phase.CRUISE);
					rocket(ctx);
					return Result.RUNNING;
				}
				aim(p, -30f);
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
			case CRUISE -> {
				if (!p.isFallFlying()) {
					// knocked out of the glide (bumped into something): on the ground start again, in the air re-open the elytra
					phase(ctx, p.onGround() && dist < 48 ? Phase.UNEQUIP : Phase.TAKEOFF);
					return Result.RUNNING;
				}
				if (!goodElytra(p.getItemBySlot(EquipmentSlot.CHEST)) && InventoryUtil.remainingDurability(p.getItemBySlot(EquipmentSlot.CHEST)) < 12) {
					swapElytraMidAir(ctx);
				}
				if (dist < 90) {
					phase(ctx, Phase.LAND);
					return Result.RUNNING;
				}
				double dy = cruiseY - p.getY();
				float pitch = (float) Math.max(-40, Math.min(20, -dy * 1.2));
				boolean blocked = obstacleAhead(ctx, p);
				if (blocked) {
					pitch = -50f;
				}
				aim(p, pitch);
				double speed = p.getDeltaMovement().length();
				if (ctx.tick() - lastRocket > 25 && (speed < 1.5 || dy > 15 || blocked)) {
					if (!rocket(ctx)) {
						return fail("out of rockets in the air");
					}
				}
			}
			case LAND -> {
				if (p.onGround() || !p.isFallFlying() && p.getDeltaMovement().y > -0.1 && inPhase > 10) {
					phase(ctx, Phase.UNEQUIP);
					return Result.RUNNING;
				}
				if (landing == null || ctx.tick() % 20 == 0) {
					landing = findLanding(ctx);
				}
				if (landing == null) {
					// nothing solid in sight yet: keep the height, circle in toward the target
					aim(p, (float) Math.max(-30, Math.min(10, -(cruiseY - p.getY()) * 1.2)));
					if (ctx.tick() - lastRocket > 30 && p.getDeltaMovement().length() < 1.0 && !rocket(ctx)) {
						return fail("out of rockets in the air");
					}
					if (inPhase > 20 * 60) {
						return fail("found no ground to land on near " + tx + " " + tz);
					}
					return Result.RUNNING;
				}
				double hd = Math.hypot(landing.getX() + 0.5 - p.getX(), landing.getZ() + 0.5 - p.getZ());
				double above = p.getY() - (landing.getY() + 1);
				float pitch = (float) Math.toDegrees(Math.atan2(above, Math.max(4, hd))) + 3f;
				pitch = Math.max(4f, Math.min(45f, pitch));
				if (above < 8 && p.getDeltaMovement().length() > 0.9) {
					pitch = -12f; // flare: bleed speed before touching down
				}
				yawTo(p, landing.getX() + 0.5, landing.getZ() + 0.5);
				p.setXRot(pitch);
				if (above < -2 && ctx.tick() - lastRocket > 25 && !rocket(ctx)) {
					return fail("out of rockets in the air"); // below the landing spot: climb
				}
			}
			case UNEQUIP -> {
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

	/** Uses one rocket from the hotbar/inventory; false when none is left. */
	private boolean rocket(BotContext ctx) {
		LocalPlayer p = ctx.player();
		int slot = InventoryUtil.find(p, ROCKET);
		if (slot < 0) {
			return false;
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

	/** A block within 14 blocks along the flight direction. */
	private static boolean obstacleAhead(BotContext ctx, LocalPlayer p) {
		Vec3 v = p.getDeltaMovement();
		if (v.lengthSqr() < 0.01) {
			return false;
		}
		Vec3 from = p.position().add(0, 0.5, 0);
		Vec3 to = from.add(v.normalize().scale(14));
		return ctx.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).getType() != HitResult.Type.MISS;
	}

	/** Solid ground nearest to the target column (loaded chunks only), or null. */
	private BlockPos findLanding(BotContext ctx) {
		var level = ctx.level();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		for (int dx = -32; dx <= 32; dx += 2) {
			for (int dz = -32; dz <= 32; dz += 2) {
				int x = tx + dx, z = tz + dz;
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
				if (d < bestD) {
					bestD = d;
					best = q;
				}
			}
		}
		return best;
	}
}
