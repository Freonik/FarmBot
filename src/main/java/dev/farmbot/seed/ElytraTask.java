package dev.farmbot.seed;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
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
	private enum Phase { COMPUTE, GATEWAY_FIND, GATEWAY_APPROACH, GATEWAY_THROW, TRAVEL, FLY, CLIMB, BOARD, LOOT, STASH }

	/** Within this many blocks of 0 0 the bot is on the main island (outer islands start at ~1000). */
	static final double MAIN_ISLAND = 700;
	private static final int SEARCH = 4000;
	private static final int THROWAWAY_WARN = 96;
	/** Longer trips are flown, never walked or bridged. */
	static final double WALK_MAX = 300;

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
	/** Column beside the ship to pillar up in, and the deck spot to step onto. */
	private BlockPos side;
	private BlockPos deck;
	private float[] aim;
	private ShipLooter looter;
	private Flight flight;
	private boolean flown;
	/** Series: ships done, elytras and loot stacks so far. */
	private int shipsDone;
	private int elytras;
	private int lootStacks;
	private dev.farmbot.task.ShulkerSession stash;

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

	private void computeTarget(BotContext ctx, long seed) {
		LocalPlayer p = ctx.player();
		double x = p.getX(), z = p.getZ();
		int minRadius = minRadius();
		Set<String> visited = Set.copyOf(ctx.cfg().endCitiesVisited);
		// with an elytra the next ship must be within the rockets' range (walking over the void is no option)
		boolean canFly = Flight.goodElytra(p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST))
				|| InventoryUtil.find(p, Flight::goodElytra) >= 0;
		double range = canFly ? Flight.range(p) : Double.MAX_VALUE;
		EndCitySeed ec = SeedCommands.forSeed(seed);
		target = CompletableFuture.supplyAsync(() -> {
			try {
				List<EndCitySeed.City> all = ec.nearest(x, z, SEARCH, 40, true);
				EndCitySeed.City inRange = pick(all.stream().filter(c -> Math.sqrt(c.distSq(x, z)) <= Math.max(range, WALK_MAX)).toList(),
						x, z, minRadius, visited);
				return inRange != null ? inRange : pick(all, x, z, minRadius, visited);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
	}

	/** Carries a usable elytra (worn or in the inventory). */
	private static boolean canFlyAtAll(LocalPlayer p) {
		return Flight.goodElytra(p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST))
				|| InventoryUtil.find(p, Flight::goodElytra) >= 0;
	}

	static String key(EndCitySeed.City c) {
		return c.chunkX() + "," + c.chunkZ();
	}

	/**
	 * The city to go to: not visited, at least minRadius from the centre, not further in than the bot
	 * (the cities near the centre are looted first); among those the shortest trip, with each block
	 * further out counting as half a block less trip.
	 */
	static EndCitySeed.City pick(List<EndCitySeed.City> ships, double x, double z, int minRadius, Set<String> visited) {
		double r0 = Math.hypot(x, z);
		EndCitySeed.City best = null;
		double bestScore = Double.MAX_VALUE;
		for (EndCitySeed.City c : ships) {
			double r = Math.hypot(c.x(), c.z());
			if (visited.contains(key(c)) || r < minRadius || r < r0 - 150) {
				continue;
			}
			double score = Math.sqrt(c.distSq(x, z)) - 0.5 * (r - r0);
			if (score < bestScore) {
				bestScore = score;
				best = c;
			}
		}
		return best;
	}

	private void markVisited(BotContext ctx) {
		String k = key(city);
		if (!ctx.cfg().endCitiesVisited.contains(k)) {
			ctx.cfg().endCitiesVisited.add(k);
			ctx.bot().saveConfig();
		}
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
		computeTarget(ctx, seed);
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
			case STASH -> {
				if (stash != null) {
					if (stash.tick(ctx) == dev.farmbot.task.ShulkerSession.Result.RUNNING) {
						return TaskStatus.RUNNING;
					}
					stash = null;
				} else if (ctx.cfg().useShulkers && InventoryUtil.freeSlots(p) <= 6 && dev.farmbot.util.Shulkers.forFill(p) >= 0
						&& dev.farmbot.util.Shulkers.hasStashable(ctx)) {
					stash = new dev.farmbot.task.ShulkerSession(dev.farmbot.task.ShulkerSession.Mode.FILL,
							st -> dev.farmbot.util.Shulkers.stashable(ctx, st) && !st.is(Items.FIREWORK_ROCKET) && !st.is(Items.ELYTRA)
									&& !st.is(Items.ENDER_PEARL), 0);
					return TaskStatus.RUNNING;
				}
				phase(ctx, Phase.COMPUTE);
			}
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
					return TaskStatus.failed("no unvisited End City with a ship within " + SEARCH + " blocks"
							+ (minRadius() > 0 ? " (at least " + minRadius() + " from the centre)" : "") + " - fly further out and try again"
							+ summary(true));
				}
				ctx.chat().notifyOwners("Going to the End City ship at " + city.shipX() + " " + city.shipY() + " " + city.shipZ()
						+ " (" + (int) Math.sqrt(horizDistSq(p, city.shipX(), city.shipZ())) + "m)");
				double far = Math.sqrt(horizDistSq(p, city.x(), city.z()));
				if (Math.hypot(p.getX(), p.getZ()) < MAIN_ISLAND && Flight.cannotFly(p, far) == null) {
					phase(ctx, Phase.TRAVEL); // fly straight over the void, no gateway needed
				} else if (Math.hypot(p.getX(), p.getZ()) < MAIN_ISLAND) {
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
				if (d < 12.0 && p.onGround() && ctx.tick() % 10 == 0) {
					aim = PearlAim.solve(ctx.level(), p, Vec3.atCenterOf(gateway));
					if (aim != null) {
						BaritoneBridge.cancelAll();
						phase(ctx, Phase.GATEWAY_THROW);
						return TaskStatus.RUNNING;
					}
				}
				if (!BaritoneBridge.isGoalActive() && ctx.tick() - lastIssue > 40) {
					// closer each time nothing could be thrown from where Baritone stopped
					BaritoneBridge.goNear(gateway, d < 9 ? 3 : 7);
					lastIssue = ctx.tick();
				} else if (inPhase > 20 * 180) {
					return TaskStatus.failed("could not get to the end gateway at " + gateway.toShortString());
				}
			}
			case GATEWAY_THROW -> {
				if (Math.hypot(p.getX(), p.getZ()) > MAIN_ISLAND) {
					ctx.chat().notifyOwners("Through the gateway, now at " + p.blockPosition().toShortString());
					BaritoneBridge.cancelAll();
					Long seed = SeedCommands.seed(ctx);
					if (seed == null) {
						return TaskStatus.failed("seed was cleared");
					}
					computeTarget(ctx, seed); // the nearest ship from out here
					phase(ctx, Phase.COMPUTE);
					return TaskStatus.RUNNING;
				}
				if (aim != null) {
					p.setYRot(aim[0]);
					p.setXRot(aim[1]);
				}
				if (ctx.tick() - lastThrow < 20 * 4) {
					return TaskStatus.RUNNING;
				}
				if (pearlsThrown >= 4) {
					return TaskStatus.failed("4 ender pearls did not get me through the gateway");
				}
				aim = PearlAim.solve(ctx.level(), p, Vec3.atCenterOf(gateway));
				if (aim == null) {
					phase(ctx, Phase.GATEWAY_APPROACH); // moved (knockback?) - find a new spot
					return TaskStatus.RUNNING;
				}
				int slot = InventoryUtil.find(p, s -> s.is(Items.ENDER_PEARL));
				if (slot < 0) {
					return TaskStatus.failed("out of ender pearls");
				}
				p.setYRot(aim[0]);
				p.setXRot(aim[1]);
				if (InventoryUtil.select(ctx.mc(), p, slot) >= 0 && p.getMainHandItem().is(Items.ENDER_PEARL)
						&& !p.getCooldowns().isOnCooldown(p.getMainHandItem()) && inPhase > 3) {
					ctx.mc().gameMode.useItem(p, InteractionHand.MAIN_HAND);
					pearlsThrown++;
					lastThrow = ctx.tick();
				}
			}
			case TRAVEL -> {
				if (side == null) {
					side = sideColumn(p);
				}
				double d = Math.sqrt(horizDistSq(p, side.getX(), side.getZ()));
				double flyDist = Math.sqrt(horizDistSq(p, city.shipX(), city.shipZ()));
				String noFly = Flight.cannotFly(p, flyDist);
				if (!flown && d > WALK_MAX && noFly != null && canFlyAtAll(p)) {
					return TaskStatus.failed("cannot fly to the ship " + (int) flyDist + " blocks away (" + noFly
							+ ") - too far to walk over the void" + summary(true));
				}
				if (!flown && d > 150 && noFly == null) {
					flown = true; // one flight; the rest is walked
					BaritoneBridge.cancelAll();
					// straight onto the ship's open deck (found once its chunks are loaded), not next to the city
					flight = new Flight(city.shipX(), city.shipZ(), Math.max(170, city.maxY() + 25), () -> {
						BlockPos dk = findDeck(ctx);
						return dk == null ? null : dk.below();
					});
					ctx.chat().notifyOwners("Flying to the ship (" + (int) d + "m)");
					phase(ctx, Phase.FLY);
					return TaskStatus.RUNNING;
				}
				warnBlocks(ctx);
				if (d < 2.5 && !BaritoneBridge.isPathing()) {
					BaritoneBridge.cancelAll();
					resetProgress();
					phase(ctx, Phase.CLIMB);
					return TaskStatus.RUNNING;
				}
				TaskStatus stuck = progress(ctx, d);
				if (stuck != null) {
					return stuck;
				}
				if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 60) {
					BaritoneBridge.goXZ(side.getX(), side.getZ());
					lastIssue = ctx.tick();
				}
			}
			case FLY -> {
				switch (flight.tick(ctx)) {
					case RUNNING -> {
						return TaskStatus.RUNNING;
					}
					case DONE -> {
						ctx.chat().notifyOwners("Flight done, " + flight.message());
						resetProgress();
						lastIssue = 0;
						if (insideShip(p.blockPosition()) && p.onGround()) {
							ctx.chat().notifyOwners("Landed on the ship - getting the elytra");
							looter = new ShipLooter(city);
							phase(ctx, Phase.LOOT);
						} else {
							phase(ctx, Phase.TRAVEL); // missed the deck: walk / climb the rest
						}
					}
					case FAILED -> {
						double left = Math.sqrt(horizDistSq(p, city.shipX(), city.shipZ()));
						if (left > WALK_MAX && !p.isFallFlying() && p.onGround()) {
							return TaskStatus.failed("not flying (" + flight.message() + ") and " + (int) left
									+ " blocks is too far to walk over the void - give me more rockets" + summary(true));
						}
						if (flight.notEnoughRockets() || !p.isFallFlying() && p.onGround() && !Flight.active) {
							// still on the ground: walk / bridge instead of giving up
							ctx.chat().notifyOwners("Not flying (" + flight.message() + ") - walking to the ship instead");
							resetProgress();
							lastIssue = 0;
							phase(ctx, Phase.TRAVEL);
							return TaskStatus.RUNNING;
						}
						return TaskStatus.failed("flight failed: " + flight.message() + summary(true));
					}
				}
			}
			case CLIMB -> {
				// pillar straight up beside the hull to deck height, then step over
				if (deck == null) {
					deck = findDeck(ctx);
				}
				int topY = deck != null ? deck.getY() : city.minY() + 6;
				BlockPos goal = new BlockPos(side.getX(), topY, side.getZ());
				double d = p.position().distanceTo(Vec3.atBottomCenterOf(goal));
				if (d < 1.5) {
					if (deck == null) {
						deck = findDeck(ctx);
						if (deck == null) {
							return TaskStatus.failed("I am beside the ship but cannot see its deck");
						}
						return TaskStatus.RUNNING;
					}
					BaritoneBridge.cancelAll();
					resetProgress();
					phase(ctx, Phase.BOARD);
					return TaskStatus.RUNNING;
				}
				TaskStatus stuck = progress(ctx, d);
				if (stuck != null) {
					return stuck;
				}
				if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 45) {
					BaritoneBridge.goTo(goal);
					lastIssue = ctx.tick();
				}
			}
			case BOARD -> {
				double d = p.position().distanceTo(Vec3.atBottomCenterOf(deck));
				if (d < 1.5 || (insideShip(p.blockPosition()) && p.onGround())) {
					BaritoneBridge.cancelAll();
					ctx.chat().notifyOwners("On the ship at " + city.shipX() + " " + city.shipY() + " " + city.shipZ() + " - getting the elytra");
					looter = new ShipLooter(city);
					phase(ctx, Phase.LOOT);
					return TaskStatus.RUNNING;
				}
				TaskStatus stuck = progress(ctx, d);
				if (stuck != null) {
					return stuck;
				}
				if (!BaritoneBridge.isGoalActive() || ctx.tick() - lastIssue > 20 * 30) {
					BaritoneBridge.goTo(deck);
					lastIssue = ctx.tick();
				}
			}
			case LOOT -> {
				ShipLooter.Result r = looter.tick(ctx);
				if (r == ShipLooter.Result.RUNNING) {
					return TaskStatus.RUNNING;
				}
				markVisited(ctx); // looted, or nothing there: do not come back
				shipsDone++;
				elytras += looter.gotElytra() ? 1 : 0;
				lootStacks += looter.stacks();
				ctx.chat().notifyOwners("Ship " + shipsDone + "/" + ships() + ": " + looter.message());
				return nextShip(ctx);
			}
		}
		return TaskStatus.RUNNING;
	}

	private int ships() {
		return Math.max(1, command.count());
	}

	private int minRadius() {
		try {
			return Integer.parseInt(command.target());
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private String summary(boolean partial) {
		if (shipsDone == 0) {
			return "";
		}
		return (partial ? " | so far: " : "") + shipsDone + " ship" + (shipsDone == 1 ? "" : "s") + ", " + elytras + " elytra"
				+ (elytras == 1 ? "" : "s") + ", " + lootStacks + " loot stacks";
	}

	/** After a ship (or giving one up): the next one, or done. */
	private TaskStatus nextShip(BotContext ctx) {
		if (shipsDone >= ships()) {
			return TaskStatus.done("Done: " + summary(false));
		}
		LocalPlayer p = ctx.player();
		if (InventoryUtil.freeSlots(p) < 3 && dev.farmbot.util.Shulkers.forFill(p) < 0) {
			return TaskStatus.done("Inventory full, stopping: " + summary(false));
		}
		Long seed = SeedCommands.seed(ctx);
		if (seed == null) {
			return TaskStatus.failed("seed was cleared" + summary(true));
		}
		city = null;
		side = null;
		deck = null;
		looter = null;
		flight = null;
		flown = false;
		warnedBlocks = false;
		resetProgress();
		BaritoneBridge.cancelAll();
		computeTarget(ctx, seed);
		phase(ctx, Phase.STASH);
		return TaskStatus.RUNNING;
	}

	private boolean insideShip(BlockPos q) {
		return q.getX() >= city.minX() && q.getX() <= city.maxX() && q.getY() >= city.minY() && q.getY() <= city.maxY()
				&& q.getZ() >= city.minZ() && q.getZ() <= city.maxZ();
	}

	/** The air column 3 blocks off the ship's long side that faces the bot (the ship floats; nothing is below it). */
	BlockPos sideColumn(LocalPlayer p) {
		int cx = (city.minX() + city.maxX()) / 2, cz = (city.minZ() + city.maxZ()) / 2;
		if (city.maxX() - city.minX() >= city.maxZ() - city.minZ()) {
			int z = p.getZ() > cz ? city.maxZ() + 3 : city.minZ() - 3;
			return new BlockPos(cx, city.minY(), z);
		}
		int x = p.getX() > cx ? city.maxX() + 3 : city.minX() - 3;
		return new BlockPos(x, city.minY(), cz);
	}

	/** The lowest spot on the ship one can stand on (solid below, two air above) nearest to the side column. */
	private BlockPos findDeck(BotContext ctx) {
		var level = ctx.level();
		BlockPos best = null;
		double bestScore = Double.MAX_VALUE;
		for (int x = city.minX(); x <= city.maxX(); x++) {
			for (int z = city.minZ(); z <= city.maxZ(); z++) {
				for (int y = city.minY() + 2; y <= city.maxY() - 1; y++) {
					BlockPos q = new BlockPos(x, y, z);
					if (!level.isLoaded(q)) {
						return null;
					}
					if (level.getBlockState(q.below()).isFaceSturdy(level, q.below(), net.minecraft.core.Direction.UP)
							&& level.getBlockState(q).getCollisionShape(level, q).isEmpty()
							&& level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()
							&& openAbove(level, q, city.maxY())) {
						double score = y * 4 + Math.sqrt(q.distSqr(new BlockPos(side.getX(), y, side.getZ())));
						if (score < bestScore) {
							bestScore = score;
							best = q;
						}
						break; // lowest in this column
					}
				}
			}
		}
		return best;
	}

	/** Nothing solid above (the open deck, not a room inside the hull). */
	private static boolean openAbove(net.minecraft.world.level.Level level, BlockPos q, int maxY) {
		for (int y = q.getY() + 2; y <= maxY; y++) {
			BlockPos u = new BlockPos(q.getX(), y, q.getZ());
			if (!level.getBlockState(u).getCollisionShape(level, u).isEmpty()) {
				return false;
			}
		}
		return true;
	}

	private void resetProgress() {
		bestDist = Double.MAX_VALUE;
		bestDistTick = 0;
	}

	/** Fails (or in a series skips the city) when the distance has not shrunk by 6 blocks in 2 minutes. */
	private TaskStatus progress(BotContext ctx, double d) {
		if (d < bestDist - 6) {
			bestDist = d;
			bestDistTick = ctx.tick();
		} else if (bestDistTick == 0) {
			bestDistTick = ctx.tick();
		} else if (ctx.tick() - bestDistTick > 20 * 120) {
			String why = "stuck " + (int) d + " blocks from the ship (" + ctx.player().blockPosition().toShortString() + ")";
			if (ships() > 1 && shipsDone + 1 < ships()) {
				markVisited(ctx);
				shipsDone++;
				ctx.chat().notifyOwners("Ship " + shipsDone + "/" + ships() + ": gave up, " + why);
				return nextShip(ctx);
			}
			return TaskStatus.failed(why + summary(true));
		}
		return null;
	}

	private void warnBlocks(BotContext ctx) {
		if (warnedBlocks) {
			return;
		}
		int n = InventoryUtil.count(ctx.player(), BaritoneBridge.throwawayItems());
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
		if (looter != null) {
			looter.resume(ctx);
		}
		resetProgress();
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
		if (flight != null) {
			flight.stop();
		}
		if (ctx.player() != null && ctx.player().containerMenu != ctx.player().inventoryMenu) {
			ctx.player().closeContainer();
		}
		BaritoneBridge.setVoidSafe(false);
	}

	@Override
	public String progress() {
		return switch (phase) {
			case COMPUTE -> "elytra: finding the next ship (" + (shipsDone + 1) + "/" + ships() + ")";
			case GATEWAY_FIND, GATEWAY_APPROACH, GATEWAY_THROW -> "elytra: going through an end gateway";
			case TRAVEL -> "elytra: travelling to the ship at " + city.shipX() + " " + city.shipZ();
			case FLY -> "elytra: flying to the city";
			case CLIMB, BOARD -> "elytra: climbing onto the ship";
			case LOOT -> "elytra: taking the elytra and the loot";
			case STASH -> "elytra: packing loot into a shulker box";
		};
	}
}
