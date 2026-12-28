package dev.farmbot.seed;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Look;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * {@code elytra}: travel in the End to the nearest End City with a ship (computed from the world seed).
 * From the main island it first goes through an end gateway by throwing an ender pearl into it, then
 * walks / bridges (Baritone, no parkour) to the ship. Phase 2 stops at the ship.
 */
public final class ElytraTask extends WorkTask {
	private enum Phase { COMPUTE, GATEWAY_FIND, GATEWAY_APPROACH, GATEWAY_THROW, TRAVEL, NEAR_SHIP }

	/** Within this many blocks of 0 0 the bot is on the main island (outer islands start at ~1000). */
	static final double MAIN_ISLAND = 700;
	private static final int SEARCH = 4000;
	private static final int THROWAWAY_WARN = 96;

	private Phase phase = Phase.COMPUTE;
	private long phaseStart;
	private CompletableFuture<EndCitySeed.City> target;
	private EndCitySeed.City city;
	private List<BlockPos> gateways;
	private int gatewayIndex;
	private BlockPos gateway;
	private int pearlsThrown;
	private long lastThrow;
	private long lastIssue;
	private double bestDist = Double.MAX_VALUE;
	private long bestDistTick;
	private boolean warnedBlocks;

	public ElytraTask(BotCommand command) {
		super(command);
	}

	/** The 20 vanilla exit gateway spots around the main island (EndDragonFight.spawnNewGateway), y 75. */
	static List<BlockPos> gatewaySpots() {
		List<BlockPos> out = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			double a = 2.0 * (-Math.PI + 0.15707963267948966 * i);
			out.add(new BlockPos((int) Math.floor(96.0 * Math.cos(a)), 75, (int) Math.floor(96.0 * Math.sin(a))));
		}
		return out;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		Log.info("elytra: phase " + p);
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (!ctx.dimension().equals("minecraft:the_end")) {
			return TaskStatus.failed("I must be in the End first");
		}
		Long seed = SeedCommands.seed(ctx);
		if (seed == null) {
			return TaskStatus.failed("No seed set (seed <number>)");
		}
		LocalPlayer p = ctx.player();
		double x = p.getX(), z = p.getZ();
		EndCitySeed ec = SeedCommands.forSeed(seed);
		target = CompletableFuture.supplyAsync(() -> {
			try {
				List<EndCitySeed.City> c = ec.nearest(x, z, SEARCH, 1, true);
				return c.isEmpty() ? null : c.get(0);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
		BaritoneBridge.setVoidSafe(true);
		phase(ctx, Phase.COMPUTE);
		return TaskStatus.RUNNING;
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		LocalPlayer p = ctx.player();
		if (!ctx.dimension().equals("minecraft:the_end")) {
			return TaskStatus.failed("left the End");
		}
		long inPhase = ctx.tick() - phaseStart;
		switch (phase) {
			case COMPUTE -> {
				if (!target.isDone()) {
					return TaskStatus.RUNNING;
				}
				try {
					city = target.join();
				} catch (Exception e) {
					Log.error("elytra: city search failed", e);
					return TaskStatus.failed("End City search failed: " + e.getCause());
				}
				if (city == null) {
					return TaskStatus.failed("no End City with a ship within " + SEARCH + " blocks");
				}
				ctx.chat().notifyOwners("Going to the End City ship at " + city.shipX() + " " + city.shipY() + " " + city.shipZ()
						+ " (" + (int) Math.sqrt(horizDistSq(p, city.shipX(), city.shipZ())) + "m)");
				if (Math.hypot(p.getX(), p.getZ()) < MAIN_ISLAND) {
					if (InventoryUtil.count(p, Set.of(Items.ENDER_PEARL)) == 0) {
						return TaskStatus.failed("I need ender pearls to go through an end gateway");
					}
					gateways = gatewaySpots();
					gateways.sort(java.util.Comparator.comparingDouble(g -> g.distToCenterSqr(p.position())));
					phase(ctx, Phase.GATEWAY_FIND);
				} else {
					phase(ctx, Phase.TRAVEL);
				}
			}
			case GATEWAY_FIND -> {
				for (BlockPos g : gateways) {
					if (ctx.level().getBlockState(g).is(Blocks.END_GATEWAY)) {
						gateway = g;
						BaritoneBridge.goNear(g, 2);
						lastIssue = ctx.tick();
						phase(ctx, Phase.GATEWAY_APPROACH);
						return TaskStatus.RUNNING;
					}
				}
				// none seen yet: walk to the spots one by one until one is loaded and real
				if (gatewayIndex >= gateways.size()) {
					return TaskStatus.failed("no end gateway found around the main island (was the dragon killed?)");
				}
				BlockPos next = gateways.get(gatewayIndex);
				if (ctx.level().isLoaded(next) && p.position().distanceTo(Vec3.atCenterOf(next)) < 48) {
					gatewayIndex++; // loaded and not a gateway: next spot
				} else if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 30) {
					BaritoneBridge.goNear(next.below(10), 12);
					lastIssue = ctx.tick();
				}
			}
			case GATEWAY_APPROACH -> {
				double d = p.getEyePosition().distanceTo(Vec3.atCenterOf(gateway));
				if (d < 5.0 && !BaritoneBridge.isPathing()) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.GATEWAY_THROW);
				} else if (!BaritoneBridge.isGoalActive() && ctx.tick() - lastIssue > 40) {
					BaritoneBridge.goNear(gateway, 2);
					lastIssue = ctx.tick();
				} else if (inPhase > 20 * 120) {
					return TaskStatus.failed("could not get to the end gateway at " + gateway.toShortString());
				}
			}
			case GATEWAY_THROW -> {
				if (Math.hypot(p.getX(), p.getZ()) > MAIN_ISLAND) {
					ctx.chat().notifyOwners("Through the gateway, now at " + p.blockPosition().toShortString());
					phase(ctx, Phase.TRAVEL);
					return TaskStatus.RUNNING;
				}
				if (ctx.tick() - lastThrow < 20 * 4) {
					Look.at(p, Vec3.atCenterOf(gateway));
					return TaskStatus.RUNNING;
				}
				if (pearlsThrown >= 4) {
					return TaskStatus.failed("4 ender pearls did not get me through the gateway");
				}
				int slot = InventoryUtil.find(p, s -> s.is(Items.ENDER_PEARL));
				if (slot < 0) {
					return TaskStatus.failed("out of ender pearls");
				}
				Look.at(p, Vec3.atCenterOf(gateway));
				if (InventoryUtil.select(ctx.mc(), p, slot) >= 0 && p.getMainHandItem().is(Items.ENDER_PEARL)
						&& !p.getCooldowns().isOnCooldown(p.getMainHandItem()) && inPhase > 2) {
					ctx.mc().gameMode.useItem(p, InteractionHand.MAIN_HAND);
					pearlsThrown++;
					lastThrow = ctx.tick();
				}
			}
			case TRAVEL -> {
				double d = Math.sqrt(horizDistSq(p, city.shipX(), city.shipZ()));
				warnBlocks(ctx);
				if (d < 40) {
					BaritoneBridge.goNear(new BlockPos(city.shipX(), city.shipY() + 3, city.shipZ()), 4);
					lastIssue = ctx.tick();
					phase(ctx, Phase.NEAR_SHIP);
					return TaskStatus.RUNNING;
				}
				TaskStatus stuck = progress(ctx, d);
				if (stuck != null) {
					return stuck;
				}
				if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 60) {
					BaritoneBridge.goXZ(city.shipX(), city.shipZ());
					lastIssue = ctx.tick();
				}
			}
			case NEAR_SHIP -> {
				double d = p.position().distanceTo(new Vec3(city.shipX() + 0.5, city.shipY() + 3, city.shipZ() + 0.5));
				if (d < 7.5) {
					BaritoneBridge.cancelAll();
					return TaskStatus.done("At the End City ship " + city.shipX() + " " + city.shipY() + " " + city.shipZ());
				}
				TaskStatus stuck = progress(ctx, d);
				if (stuck != null) {
					return stuck;
				}
				if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 45) {
					BaritoneBridge.goNear(new BlockPos(city.shipX(), city.shipY() + 3, city.shipZ()), 4);
					lastIssue = ctx.tick();
				}
			}
		}
		return TaskStatus.RUNNING;
	}

	/** Fails when the distance has not shrunk by 6 blocks in 2 minutes. */
	private TaskStatus progress(BotContext ctx, double d) {
		if (d < bestDist - 6) {
			bestDist = d;
			bestDistTick = ctx.tick();
		} else if (bestDistTick == 0) {
			bestDistTick = ctx.tick();
		} else if (ctx.tick() - bestDistTick > 20 * 120) {
			return TaskStatus.failed("stuck " + (int) d + " blocks from the ship (" + ctx.player().blockPosition().toShortString() + ")");
		}
		return null;
	}

	private void warnBlocks(BotContext ctx) {
		if (warnedBlocks) {
			return;
		}
		Set<String> ok = BaritoneBridge.throwawayItems();
		LocalPlayer p = ctx.player();
		int n = 0;
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			var s = InventoryUtil.get(p, i);
			if (!s.isEmpty() && ok.contains(Ids.of(s))) {
				n += s.getCount();
			}
		}
		if (n < THROWAWAY_WARN) {
			warnedBlocks = true;
			ctx.chat().notifyOwners("Only " + n + " blocks to bridge with - over the void I may get stuck (give me end stone / cobble)");
		}
	}

	private static double horizDistSq(LocalPlayer p, int x, int z) {
		double dx = p.getX() - (x + 0.5), dz = p.getZ() - (z + 0.5);
		return dx * dx + dz * dz;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		lastIssue = 0;
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
		BaritoneBridge.setVoidSafe(false);
	}

	@Override
	public String progress() {
		return switch (phase) {
			case COMPUTE -> "elytra: finding the nearest ship";
			case GATEWAY_FIND, GATEWAY_APPROACH, GATEWAY_THROW -> "elytra: going through an end gateway";
			case TRAVEL, NEAR_SHIP -> "elytra: travelling to the ship at " + city.shipX() + " " + city.shipZ();
		};
	}
}
