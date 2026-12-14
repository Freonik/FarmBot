package dev.farmbot.survival;

import dev.farmbot.breeze.BreezeTask;
import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * Low-health retreat. While health is at or below {@code fleeHealth} (until it is back to
 * {@code resumeHealth}) work is paused; if hostiles are close the bot runs home (if near enough)
 * or away from them.
 */
public final class FleeModule implements SurvivalModule {
	private static final double DANGER_RADIUS = 12;
	private static final int MAX_HOME_DISTANCE = 256;
	private static final int REPATH_TICKS = 40;
	private static final int STUCK_COOLDOWN = 100;

	private boolean low;
	private long lastPath = -1000;
	private long stuckUntil;
	private long fleeStart;
	private boolean reported;
	private String goal = "";

	@Override
	public String name() {
		return "flee";
	}

	@Override
	public int priority() {
		return 100;
	}

	public boolean lowHealth() {
		return low;
	}

	private void updateLatch(BotContext ctx) {
		var p = ctx.player();
		if (p.getAbilities().invulnerable || p.isSpectator()) {
			low = false;
			return;
		}
		float hp = p.getHealth();
		if (!low && hp > 0 && hp <= ctx.cfg().fleeHealth) {
			low = true;
			reported = false;
		} else if (low && hp >= ctx.cfg().resumeHealth) {
			low = false;
			ctx.chat().notifyOwners("Health recovered (" + Math.round(hp) + "), back to work.");
		}
	}

	@Override
	public boolean blocksWork(BotContext ctx) {
		return low;
	}

	@Override
	public boolean wantsControl(BotContext ctx) {
		updateLatch(ctx);
		if (!low || ctx.tick() < stuckUntil) {
			return false;
		}
		if (breezeArea(ctx) != null) {
			return !Threats.near(ctx, DANGER_RADIUS).isEmpty(); // no walk home through the breeze area
		}
		return !Threats.near(ctx, DANGER_RADIUS).isEmpty() || shouldGoHome(ctx);
	}

	/** The running breeze task while the bot is in its area (retreat only to its safe cells), else null. */
	private static BreezeTask breezeArea(BotContext ctx) {
		return ctx.bot().tasks().current() instanceof BreezeTask b && b.constrainsMovement(ctx) ? b : null;
	}

	private boolean shouldGoHome(BotContext ctx) {
		Home h = ctx.cfg().home;
		if (h == null || !ctx.inHomeDimension()) {
			return false;
		}
		double d2 = ctx.player().blockPosition().distSqr(new BlockPos(h.x(), h.y(), h.z()));
		return d2 > 9 && d2 <= (double) MAX_HOME_DISTANCE * MAX_HOME_DISTANCE;
	}

	@Override
	public void onGainControl(BotContext ctx) {
		fleeStart = ctx.tick();
		lastPath = -1000;
		if (!reported) {
			reported = true;
			ctx.chat().notifyOwners("Low health (" + Math.round(ctx.player().getHealth()) + "), retreating.");
		}
	}

	@Override
	public void tickControl(BotContext ctx) {
		if (ctx.tick() - lastPath < REPATH_TICKS) {
			if (ctx.tick() - lastPath > 30 && !BaritoneBridge.isPathing() && !Threats.near(ctx, 4).isEmpty()
					&& breezeArea(ctx) == null) { // in the breeze area standing on safe ground is intended
				// cornered: let the defence module fight instead for a while
				stuckUntil = ctx.tick() + STUCK_COOLDOWN;
			}
			return;
		}
		lastPath = ctx.tick();
		BreezeTask area = breezeArea(ctx);
		if (area != null) {
			// breeze area: knockback near a ledge can kill - retreat only onto the task's safe cells, away from
			// the threats; with none, stay put behind the shield
			List<LivingEntity> threats = Threats.near(ctx, DANGER_RADIUS);
			BlockPos cell = area.retreatCell(ctx, threats.stream().map(LivingEntity::blockPosition).toList());
			if (cell != null) {
				lowerShield(ctx);
				goal = "to safe ground " + cell.toShortString();
				BaritoneBridge.goTo(cell);
			} else {
				goal = "holding safe ground (shield up)";
				if (BaritoneBridge.isPathing()) {
					BaritoneBridge.cancelAll();
				}
				raiseShield(ctx);
			}
			return;
		}
		if (shouldGoHome(ctx)) {
			Home h = ctx.cfg().home;
			goal = "home";
			BaritoneBridge.goNear(new BlockPos(h.x(), h.y(), h.z()), 2);
			return;
		}
		List<LivingEntity> threats = Threats.near(ctx, DANGER_RADIUS);
		if (!threats.isEmpty()) {
			goal = "away from " + threats.size() + " mob(s)";
			BaritoneBridge.runAway(DANGER_RADIUS + 12, threats.stream().map(LivingEntity::blockPosition).toArray(BlockPos[]::new));
		}
	}

	private boolean shieldUp;

	private void raiseShield(BotContext ctx) {
		var p = ctx.player();
		if (shieldUp || p.isUsingItem() || p.getOffhandItem().getItem() != net.minecraft.world.item.Items.SHIELD
				|| !dev.farmbot.util.ToolGuard.usable(p.getOffhandItem(), ctx.cfg().toolLimits())) {
			return;
		}
		ctx.mc().gameMode.useItem(p, net.minecraft.world.InteractionHand.OFF_HAND);
		if (p.isUsingItem()) {
			dev.farmbot.util.UseKey.hold(ctx.mc());
			shieldUp = true;
		}
	}

	private void lowerShield(BotContext ctx) {
		if (shieldUp) {
			shieldUp = false;
			dev.farmbot.util.UseKey.release(ctx.mc());
			if (ctx.player().isUsingItem()) {
				ctx.mc().gameMode.releaseUsingItem(ctx.player());
			}
		}
	}

	@Override
	public void onLoseControl(BotContext ctx) {
		lowerShield(ctx);
		BaritoneBridge.cancelAll();
	}

	@Override
	public void reset() {
		low = false;
		reported = false;
		stuckUntil = 0;
		goal = "";
		shieldUp = false;
	}

	@Override
	public String describe() {
		return "fleeing " + goal;
	}
}
