package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Priority scheduler for survival modules with per-module crash isolation. */
public final class SurvivalManager {
	private static final int DISABLE_TICKS = 200;

	private final List<SurvivalModule> modules = new ArrayList<>();
	private final Map<SurvivalModule, Long> disabledUntil = new HashMap<>();
	private SurvivalModule active;
	private boolean enabled = true;

	public void add(SurvivalModule m) {
		modules.add(m);
		modules.sort(Comparator.comparingInt(SurvivalModule::priority).reversed());
	}

	public SurvivalModule active() {
		return active;
	}

	public boolean enabled() {
		return enabled;
	}

	/** Disabling (pause) turns off all automatic survival behaviour until enabled again. */
	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	/**
	 * Runs one tick. Returns true if the work task must be suspended.
	 */
	public boolean tick(BotContext ctx) {
		if (!enabled) {
			return false;
		}
		SurvivalModule chosen = null;
		boolean block = false;
		for (SurvivalModule m : modules) {
			if (isDisabled(m, ctx)) {
				continue;
			}
			try {
				if (chosen == null && m.wantsControl(ctx)) {
					chosen = m;
				}
				if (m.blocksWork(ctx)) {
					block = true;
				}
			} catch (RuntimeException e) {
				crash(m, ctx, e);
			}
		}
		if (chosen != active) {
			if (active != null) {
				SurvivalModule old = active;
				active = null;
				try {
					old.onLoseControl(ctx);
				} catch (RuntimeException e) {
					crash(old, ctx, e);
				}
			}
			if (chosen != null && !isDisabled(chosen, ctx)) {
				try {
					chosen.onGainControl(ctx);
					active = chosen;
				} catch (RuntimeException e) {
					crash(chosen, ctx, e);
				}
			}
		}
		if (active != null) {
			SurvivalModule m = active;
			try {
				m.tickControl(ctx);
			} catch (RuntimeException e) {
				crash(m, ctx, e);
			}
		} else {
			for (SurvivalModule m : modules) {
				if (isDisabled(m, ctx)) {
					continue;
				}
				try {
					m.tickIdle(ctx);
				} catch (RuntimeException e) {
					crash(m, ctx, e);
				}
			}
		}
		return active != null || block;
	}

	private boolean isDisabled(SurvivalModule m, BotContext ctx) {
		Long until = disabledUntil.get(m);
		return until != null && ctx.tick() < until;
	}

	private void crash(SurvivalModule m, BotContext ctx, RuntimeException e) {
		Log.error("survival module '" + m.name() + "' failed; disabled for " + DISABLE_TICKS / 20 + "s", e);
		disabledUntil.put(m, ctx.tick() + DISABLE_TICKS);
		if (active == m) {
			active = null;
			try {
				m.onLoseControl(ctx);
			} catch (RuntimeException e2) {
				Log.error("survival module '" + m.name() + "' failed while releasing control", e2);
			}
		}
		try {
			m.reset();
		} catch (RuntimeException ignored) {
			// reset must not throw; ignore if it does
		}
	}

	/** Releases control (game interaction allowed) and resets every module. */
	public void stopAll(BotContext ctx) {
		if (active != null && ctx != null) {
			try {
				active.onLoseControl(ctx);
			} catch (RuntimeException e) {
				Log.error("survival module '" + active.name() + "' failed while stopping", e);
			}
		}
		active = null;
		resetAll();
	}

	/** Forgets everything without touching the game (disconnect). */
	public void resetAll() {
		active = null;
		for (SurvivalModule m : modules) {
			try {
				m.reset();
			} catch (RuntimeException e) {
				Log.error("survival module '" + m.name() + "' reset failed", e);
			}
		}
		disabledUntil.clear();
	}

	public String describe() {
		if (!enabled) {
			return "PAUSED (automation off)";
		}
		return active == null ? "idle" : active.describe();
	}
}
