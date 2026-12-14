package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.AnimalPlanner;
import dev.farmbot.logic.Box;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.ToolPolicy;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.Ids;
import dev.farmbot.util.Look;
import dev.farmbot.util.SweepGuard;
import dev.farmbot.util.ToolGuard;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One pass of animal husbandry inside the pen (or 16 blocks around home): feed pairs of adults that
 * can breed, kill surplus adults above {@code keepAnimals} (never babies, named or tamed animals),
 * then pick up the drops. Never moves to targets outside the area.
 */
public final class AnimalTask extends WorkTask {
	private enum Kind { BREED, KILL }

	private record Action(int entityId, Kind kind, String type) {
	}

	private enum Phase { PLAN, ENTER, MOVE, AIM, ACT, COLLECT }

	private static final int ACTION_TIMEOUT = 20 * 20;
	private static final int HOME_AREA_RADIUS = 16;
	/** UUID -> tick when FarmBot fed it (client-side breeding cooldown tracking, per session). */
	private static final Map<UUID, Long> BRED_AT = new ConcurrentHashMap<>();

	private final Deque<Action> actions = new ArrayDeque<>();
	private Box area;
	private Phase phase = Phase.PLAN;
	private long phaseStart;
	private Action current;
	private boolean goalIssued;
	private int bred;
	private int killed;
	private long aimedSince;

	public AnimalTask(BotCommand command) {
		super(command);
	}

	@Override
	public boolean gentle() {
		return true;
	}

	@Override
	public boolean gathers() {
		return true;
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		Box pen = ctx.cfg().pen;
		if (pen != null && pen.dimension().equals(ctx.dimension())) {
			area = pen;
		} else if (ctx.cfg().home != null && ctx.inHomeDimension()) {
			var h = ctx.cfg().home;
			area = Box.around(h.x(), h.y(), h.z(), HOME_AREA_RADIUS, 4, h.dimension());
		} else {
			return TaskStatus.failed("no pen (setpen) or home in this dimension");
		}
		phase(ctx, Phase.ENTER);
		return TaskStatus.RUNNING;
	}

	private void phase(BotContext ctx, Phase p) {
		phase = p;
		phaseStart = ctx.tick();
		goalIssued = false;
	}

	private boolean inArea(Entity e) {
		var p = e.blockPosition();
		return area.containsXZ(p.getX(), p.getZ()) && p.getY() >= area.minY() - 2 && p.getY() <= area.maxY() + 2;
	}

	static String typeOf(Entity e) {
		if (e instanceof Cow) {
			return "cow";
		}
		if (e instanceof Sheep) {
			return "sheep";
		}
		if (e instanceof Pig) {
			return "pig";
		}
		if (e instanceof Chicken) {
			return "chicken";
		}
		return null;
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		var p = ctx.player();
		switch (phase) {
			case ENTER -> {
				var me = p.blockPosition();
				if (area.containsXZ(me.getX(), me.getZ())) {
					BaritoneBridge.cancelAll();
					phase(ctx, Phase.PLAN);
				} else if (!goalIssued) {
					goalIssued = BaritoneBridge.goNear(new net.minecraft.core.BlockPos(area.centerX(), area.centerY(), area.centerZ()), 2);
				} else if (ctx.tick() - phaseStart > 60 && !BaritoneBridge.isGoalActive()) {
					return TaskStatus.failed("cannot get into the animal area " + area.describe());
				}
				return TaskStatus.RUNNING;
			}
			case PLAN -> {
				plan(ctx);
				if (actions.isEmpty()) {
					return TaskStatus.done("nothing to do (bred=" + bred + " killed=" + killed + ")");
				}
				return nextAction(ctx);
			}
			case MOVE -> {
				Entity e = target(ctx);
				if (e == null) {
					return nextAction(ctx);
				}
				if (p.isWithinEntityInteractionRange(e, -0.5) && p.hasLineOfSight(e)) {
					BaritoneBridge.cancelAll();
					aimedSince = ctx.tick();
					phase(ctx, Phase.AIM);
					return TaskStatus.RUNNING;
				}
				if (!goalIssued || ctx.tick() - phaseStart > 40 && ctx.tick() % 20 == 0) {
					goalIssued = BaritoneBridge.goNear(e.blockPosition(), 1);
				}
				if (ctx.tick() - phaseStart > ACTION_TIMEOUT) {
					return nextAction(ctx);
				}
				return TaskStatus.RUNNING;
			}
			case AIM, ACT -> {
				Entity e = target(ctx);
				if (e == null) {
					Entity raw = current == null ? null : ctx.level().getEntity(current.entityId());
					boolean died = raw == null || !raw.isAlive();
					if (current != null && current.kind() == Kind.KILL && phase == Phase.ACT && died) {
						killed++;
						Log.event(Events.Type.KILLED, "type=" + current.type() + " id=" + current.entityId());
					}
					return nextAction(ctx);
				}
				Look.at(p, new Vec3(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ()));
				if (!p.isWithinEntityInteractionRange(e, 0.0)) {
					phase(ctx, Phase.MOVE);
					return TaskStatus.RUNNING;
				}
				if (ctx.tick() <= aimedSince) {
					return TaskStatus.RUNNING; // rotation reaches the server next tick
				}
				phase = Phase.ACT;
				if (ctx.tick() - phaseStart > ACTION_TIMEOUT) {
					return nextAction(ctx);
				}
				return current.kind() == Kind.BREED ? feed(ctx, (Animal) e) : hit(ctx, e);
			}
			case COLLECT -> {
				Entity item = nearestDrop(ctx);
				if (item == null || ctx.tick() - phaseStart > ACTION_TIMEOUT * 3) {
					return TaskStatus.done("bred=" + bred + " killed=" + killed);
				}
				if (ctx.tick() % 20 == 0 || !goalIssued) {
					goalIssued = BaritoneBridge.goNear(item.blockPosition(), 0);
				}
				return TaskStatus.RUNNING;
			}
		}
		return TaskStatus.RUNNING;
	}

	private TaskStatus feed(BotContext ctx, Animal a) {
		var p = ctx.player();
		int slot = InventoryUtil.find(p, a::isFood);
		if (slot < 0) {
			return nextAction(ctx);
		}
		if (InventoryUtil.select(ctx.mc(), p, slot) < 0 || !a.isFood(p.getMainHandItem())) {
			return TaskStatus.RUNNING;
		}
		ctx.mc().gameMode.interact(p, a, new EntityHitResult(a), InteractionHand.MAIN_HAND);
		BRED_AT.put(a.getUUID(), ctx.tick());
		bred++;
		Log.event(Events.Type.BRED, "type=" + current.type() + " id=" + a.getId());
		return nextAction(ctx);
	}

	private TaskStatus hit(BotContext ctx, Entity e) {
		var p = ctx.player();
		// re-check at hit time, not only when planning
		if (!(e instanceof Animal a) || a.isBaby() || a.hasCustomName() || a instanceof TamableAnimal t && t.isTame()
				|| a instanceof net.minecraft.world.entity.Leashable l && l.isLeashed() || !inArea(e)) {
			Log.info("animals: not hitting id=" + e.getId() + " (baby/named/tamed/leashed/outside the pen)");
			return nextAction(ctx);
		}
		// culling never uses a sword (its sweep would hit neighbours): best axe, else bare hands
		int weapon = bestWeapon(ctx);
		if (weapon >= 0) {
			if (p.getInventory().getSelectedSlot() != weapon) {
				InventoryUtil.select(ctx.mc(), p, weapon);
				return TaskStatus.RUNNING;
			}
		} else if (!selectBareHands(ctx)) {
			return nextAction(ctx);
		}
		ItemStack held = p.getMainHandItem();
		if (held.isDamageableItem() && !ToolGuard.usable(held, ctx.cfg().toolLimits())) {
			return nextAction(ctx); // never use a retired tool
		}
		if (dev.farmbot.logic.ItemRanks.isSword(Ids.of(held)) && SweepGuard.wouldSweepBystanders(ctx, e)) {
			return TaskStatus.RUNNING; // wait until nothing else stands next to the target
		}
		if (p.getAttackStrengthScale(0.5f) >= 0.9f) {
			ctx.mc().gameMode.attack(p, e);
			p.swing(InteractionHand.MAIN_HAND, held.getAttackAnimation(), false);
			p.connection.send(ServerboundPunchPacket.INSTANCE);
		}
		return TaskStatus.RUNNING;
	}

	private static int bestWeapon(BotContext ctx) {
		List<ToolPolicy.Tool> tools = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			ItemStack s = InventoryUtil.get(ctx.player(), i);
			if (!s.isEmpty() && s.isDamageableItem()) {
				tools.add(ToolGuard.describe(i, s));
			}
		}
		return ToolPolicy.chooseWeapon(tools, ctx.cfg().toolLimits(), false);
	}

	/** Selects an empty or non-damageable hotbar slot; false if there is none. */
	private static boolean selectBareHands(BotContext ctx) {
		ItemStack held = ctx.player().getMainHandItem();
		if (held.isEmpty() || !held.isDamageableItem()) {
			return true;
		}
		for (int h = 0; h < InventoryUtil.HOTBAR_SIZE; h++) {
			ItemStack s = InventoryUtil.get(ctx.player(), h);
			if (s.isEmpty() || !s.isDamageableItem()) {
				ctx.player().getInventory().setSelectedSlot(h);
				return true;
			}
		}
		return false;
	}

	private Entity target(BotContext ctx) {
		if (current == null) {
			return null;
		}
		Entity e = ctx.level().getEntity(current.entityId());
		if (e == null || !e.isAlive() || e.isRemoved() || !inArea(e)) {
			return null;
		}
		return e;
	}

	private TaskStatus nextAction(BotContext ctx) {
		current = actions.pollFirst();
		if (current == null) {
			phase(ctx, Phase.COLLECT);
			return TaskStatus.RUNNING;
		}
		phase(ctx, Phase.MOVE);
		return TaskStatus.RUNNING;
	}

	private void plan(BotContext ctx) {
		actions.clear();
		AABB box = new AABB(area.minX(), area.minY() - 2, area.minZ(), area.maxX() + 1, area.maxY() + 3, area.maxZ() + 1);
		List<Entity> all = ctx.level().getEntities(ctx.player(), box, e -> e instanceof Animal && e.isAlive() && typeOf(e) != null);
		String wanted = command.target();
		for (String type : List.of("cow", "sheep", "pig", "chicken")) {
			if (!wanted.equals("all") && !wanted.equals(type)) {
				continue;
			}
			List<AnimalPlanner.Animal> list = new ArrayList<>();
			Animal sample = null;
			for (Entity e : all) {
				if (!type.equals(typeOf(e)) || !inArea(e)) {
					continue;
				}
				Animal a = (Animal) e;
				sample = a;
				boolean tamed = a instanceof TamableAnimal t && t.isTame();
				list.add(new AnimalPlanner.Animal(a.getId(), a.isBaby(), a.hasCustomName(), tamed,
						BRED_AT.getOrDefault(a.getUUID(), -1L)));
			}
			if (list.isEmpty()) {
				continue;
			}
			AnimalPlanner.Plan plan = AnimalPlanner.plan(list, ctx.cfg().keepAnimals, ctx.tick());
			final Animal s = sample;
			boolean haveFood = InventoryUtil.find(ctx.player(), st -> s.isFood(st)) >= 0;
			Log.info("animals " + type + ": " + list.size() + " found, cull " + plan.cull() + ", breed " + (haveFood ? plan.breed() : "none (no food)"));
			for (int id : plan.cull()) {
				actions.add(new Action(id, Kind.KILL, type));
			}
			if (haveFood) {
				for (int id : plan.breed()) {
					actions.add(new Action(id, Kind.BREED, type));
				}
			}
		}
	}

	private Entity nearestDrop(BotContext ctx) {
		if (InventoryUtil.freeSlots(ctx.player()) == 0) {
			return null;
		}
		AABB box = new AABB(area.minX(), area.minY() - 2, area.minZ(), area.maxX() + 1, area.maxY() + 3, area.maxZ() + 1);
		Entity best = null;
		double bestD = Double.MAX_VALUE;
		for (Entity e : ctx.level().getEntities(ctx.player(), box, e -> e instanceof ItemEntity && e.isAlive())) {
			double d = e.distanceToSqr(ctx.player());
			if (d < bestD) {
				bestD = d;
				best = e;
			}
		}
		return best;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		if (current != null) {
			actions.addFirst(current);
			current = null;
		}
		phase(ctx, Phase.ENTER);
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	public String progress() {
		return "bred " + bred + ", killed " + killed + ", " + actions.size() + " actions left"
				+ (area == null ? "" : " in " + area.describe());
	}

	/** For tests of the session map / disconnect. */
	public static void forgetBreeding() {
		BRED_AT.clear();
	}
}
