package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.task.DepositProcess;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.InventoryUtil;

/** When a gathering task fills the inventory and a home is set, walks home and deposits. */
public final class AutoDepositModule implements SurvivalModule {
	private static final int FAIL_COOLDOWN = 20 * 60;

	private DepositProcess process;
	private long cooldownUntil;

	@Override
	public String name() {
		return "deposit";
	}

	@Override
	public int priority() {
		return 50;
	}

	@Override
	public boolean wantsControl(BotContext ctx) {
		if (process != null) {
			return true;
		}
		if (!ctx.cfg().autoDeposit || ctx.cfg().home == null || !ctx.inHomeDimension() || ctx.tick() < cooldownUntil) {
			return false;
		}
		WorkTask t = ctx.bot().tasks().current();
		return t != null && t.gathers() && InventoryUtil.freeSlots(ctx.player()) == 0;
	}

	@Override
	public void onGainControl(BotContext ctx) {
		if (process == null) {
			process = new DepositProcess();
			ctx.chat().notifyOwners("Inventory full - going home to deposit.");
		}
	}

	@Override
	public void tickControl(BotContext ctx) {
		if (process == null) {
			return;
		}
		TaskStatus st = process.tick(ctx);
		if (st.state() == TaskStatus.State.RUNNING) {
			return;
		}
		DepositProcess p = process;
		process = null;
		p.abort(ctx);
		if (st.state() == TaskStatus.State.DONE) {
			Log.event(Events.Type.DEPOSITED, "items=" + p.deposited() + " containers=" + p.chestsUsed() + " auto=true");
			ctx.bot().stats().deposits++;
			if (InventoryUtil.freeSlots(ctx.player()) == 0) {
				cooldownUntil = ctx.tick() + FAIL_COOLDOWN;
				ctx.bot().tasks().cancel(ctx, "inventory still full after deposit");
			}
		} else {
			cooldownUntil = ctx.tick() + FAIL_COOLDOWN;
			ctx.bot().tasks().cancel(ctx, "inventory full, deposit failed: " + st.message());
		}
	}

	@Override
	public void onLoseControl(BotContext ctx) {
		if (process != null) {
			process.interrupt(ctx); // restarts from "go home" when control returns
		}
	}

	@Override
	public void reset() {
		process = null;
		cooldownUntil = 0;
	}

	@Override
	public String describe() {
		return process == null ? "deposit" : "deposit: " + process.describe();
	}
}
