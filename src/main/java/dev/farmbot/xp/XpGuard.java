package dev.farmbot.xp;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.survival.SurvivalManager;
import dev.farmbot.survival.SurvivalModule;
import dev.farmbot.survival.Threats;
import dev.farmbot.task.SpotHolder;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Survival-layer guard for the mob farm: while an {@code xp ... mobfarm} task holds its spot, hostile mobs
 * the bot cannot hit from there (behind the farm's glass, in the drop chute, named ...) would make the
 * DefendModule walk - and dig - toward them. This module (just above Defend, below trade and flee) takes
 * control instead and fights from the spot without moving ({@link XpCombat}). It leaves the fight to
 * Defend when every hostile around can be hit from the spot (Defend then fights in place) or a creeper is
 * about to explode (Defend evades), and never acts outside the spot, after the target level is reached or
 * with {@code fightBack} off. Flee (low health) always wins.
 */
public final class XpGuard implements SurvivalModule {
	/** Above DefendModule (90), below TradeSession (95) and FleeModule (100). */
	static final int PRIORITY = 91;
	private static final double HURT_RADIUS = 8; // DefendModule's radius right after taking damage

	private static final Set<SurvivalManager> REGISTERED = Collections.newSetFromMap(new WeakHashMap<>());

	/** Adds the guard to the survival scheduler once (it is idle unless an XP mob-farm task holds its spot). */
	public static void ensureRegistered(SurvivalManager survival) {
		if (REGISTERED.add(survival)) {
			survival.add(new XpGuard());
			Log.info("XP mob-farm guard registered (survival priority " + PRIORITY + ")");
		}
	}

	private final XpCombat combat = new XpCombat();
	private String mode = "";

	@Override
	public String name() {
		return "xp-guard";
	}

	@Override
	public int priority() {
		return PRIORITY;
	}

	@Override
	public boolean wantsControl(BotContext ctx) {
		if (!ctx.cfg().fightBack || ctx.player().isSpectator()) {
			return false;
		}
		WorkTask t = ctx.bot().tasks().current();
		if (!(t instanceof XpTask x) || !x.holdsSpot(ctx)) {
			return false;
		}
		double r = ctx.player().hurtTime > 0 ? Math.max(HURT_RADIUS, ctx.cfg().defendRadius) : ctx.cfg().defendRadius;
		List<LivingEntity> hostiles = Threats.near(ctx, r); // exactly what DefendModule would look at
		boolean defendWouldWalk = false;
		for (LivingEntity h : hostiles) {
			if (h instanceof Creeper c && (c.getSwelling(1.0f) > 0.0f || c.getSwellDir() > 0)) {
				return false; // about to explode: Defend hits or evades it (survival first)
			}
			if (h instanceof Creeper || !XpCombat.attackable(h, ctx.player()) || !XpCombat.hittable(ctx.player(), h)) {
				defendWouldWalk = true; // Defend would approach it (or evade a creeper without a good weapon)
			}
		}
		if (defendWouldWalk && mustYield(ctx)) {
			// let EatModule (70) eat: Defend ignores the mobs this guard is about (defendShouldIgnore), so
			// it will not walk off the spot meanwhile
			return false;
		}
		return defendWouldWalk;
	}

	/**
	 * Protected farm spot of the current task ({@link SpotHolder#protectsSpot}, e.g. {@link XpTask#protectsSpot}):
	 * no Baritone block breaking or placing there, even in survival actions.
	 */
	public static boolean protectsSpot(BotContext ctx) {
		return ctx.bot().tasks().current() instanceof SpotHolder x && x.protectsSpot(ctx);
	}

	/** Eating (incl. regeneration eating) and the low-health flee always come first. */
	private static boolean mustYield(BotContext ctx) {
		var p = ctx.player();
		if (dev.farmbot.logic.FoodChooser.shouldEat(p.getFoodData().getFoodLevel(), ctx.cfg().eatAtFood, p.getHealth(), p.getMaxHealth())) {
			return true;
		}
		dev.farmbot.survival.FleeModule flee = ctx.bot().survival().find(dev.farmbot.survival.FleeModule.class);
		return flee != null && flee.lowHealth();
	}

	/**
	 * For DefendModule: while an xp mob-farm task holds its spot, mobs that cannot be hit from there
	 * (behind glass, in the chute, ...) are left alone instead of being walked to; a creeper that is
	 * about to explode is never ignored (Defend hits or evades it).
	 */
	public static boolean defendShouldIgnore(BotContext ctx, LivingEntity e) {
		if (!(ctx.bot().tasks().current() instanceof SpotHolder x)) {
			return false;
		}
		if (e instanceof Creeper c && (c.getSwelling(1.0f) > 0.0f || c.getSwellDir() > 0)) {
			return false;
		}
		return x.defendShouldIgnore(ctx, e);
	}

	@Override
	public void onGainControl(BotContext ctx) {
		BaritoneBridge.cancelAll();
		mode = "";
	}

	@Override
	public void tickControl(BotContext ctx) {
		if (BaritoneBridge.isPathing()) {
			BaritoneBridge.cancelAll();
		}
		mode = combat.tick(ctx) ? "fighting from the xp spot" : "holding the xp spot";
	}

	@Override
	public void onLoseControl(BotContext ctx) {
		combat.reset();
	}

	@Override
	public void reset() {
		combat.reset();
		mode = "";
	}

	@Override
	public String describe() {
		return "xp guard: " + mode;
	}
}
