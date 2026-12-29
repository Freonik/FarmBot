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

	/** The registered module of that type, or null. */
	public <T extends SurvivalModule> T find(Class<T> type) {
		for (SurvivalModule m : modules) {
			if (type.isInstance(m)) {
				return type.cast(m);
			}
		}
		return null;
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

	private SurvivalModule pending;
	private boolean pendingBlock;

	/**
	 * Phase 1 of a tick: decides which module gets control, without touching the game.
	 * The caller must suspend the work task (stopping its Baritone activity) when this returns true,
	 * and only then call {@link #act}, so a module's first Baritone goal is not cancelled by the
	 * task suspension in the same tick.
	 *
	 * @return true if the work task must be (or stay) suspended
	 */
	public boolean decide(BotContext ctx) {
		try {
			ShieldGuard.tick(ctx); // shulker bullets: shield up
			TotemKeeper.tick(ctx); // always, before anything else (also mid-air and during fights)
		} catch (RuntimeException | LinkageError e) {
			dev.farmbot.core.Log.error("totem keeper failed", e);
		}
		pending = null;
		pendingBlock = false;
		try {
			if (VoidRescue.tick(ctx)) {
				return true; // falling into the void: the elytra rescue flies, the task waits
			}
		} catch (RuntimeException | LinkageError e) {
			dev.farmbot.core.Log.error("void rescue failed", e);
		}
		if (!enabled || dev.farmbot.seed.Flight.active) {
			return false; // nothing takes over mid-air
		}
		for (SurvivalModule m : modules) {
			if (isDisabled(m, ctx)) {
				continue;
			}
			try {
				if (pending == null && m.wantsControl(ctx)) {
					pending = m;
				}
				if (m.blocksWork(ctx)) {
					pendingBlock = true;
				}
			} catch (RuntimeException | LinkageError e) {
				crash(m, ctx, e);
				if (pending == m) {
					pending = null;
				}
			}
		}
		return pending != null || pendingBlock || active != null;
	}

	/** Phase 2: hands over control (lose/gain callbacks) and runs the controlling or idle modules. */
	public void act(BotContext ctx) {
		if (!enabled) {
			return;
		}
		SurvivalModule chosen = pending;
		if (chosen != active) {
			if (active != null) {
				SurvivalModule old = active;
				active = null;
				try {
					old.onLoseControl(ctx);
				} catch (RuntimeException | LinkageError e) {
					crash(old, ctx, e);
				}
			}
			if (chosen != null && !isDisabled(chosen, ctx)) {
				try {
					chosen.onGainControl(ctx);
					active = chosen;
				} catch (RuntimeException | LinkageError e) {
					crash(chosen, ctx, e);
				}
			}
		}
		if (active != null) {
			SurvivalModule m = active;
			try {
				m.tickControl(ctx);
			} catch (RuntimeException | LinkageError e) {
				crash(m, ctx, e);
			}
		} else {
			for (SurvivalModule m : modules) {
				if (isDisabled(m, ctx)) {
					continue;
				}
				try {
					m.tickIdle(ctx);
				} catch (RuntimeException | LinkageError e) {
					crash(m, ctx, e);
				}
			}
		}
	}

	/** True while a module has control or work is blocked (after {@link #act}). */
	public boolean busy() {
		return active != null || pendingBlock;
	}

	private boolean isDisabled(SurvivalModule m, BotContext ctx) {
		Long until = disabledUntil.get(m);
		return until != null && ctx.tick() < until;
	}

	private void crash(SurvivalModule m, BotContext ctx, Throwable e) {
		if (e instanceof LinkageError) {
			// API mismatch (e.g. a Baritone or Minecraft build FarmBot was not compiled for): retrying is useless
			Log.error("survival module '" + m.name() + "' is incompatible with the installed Minecraft/Baritone"
					+ " version and was disabled for this session", e);
			ctx.chat().local("Module '" + m.name() + "' disabled: incompatible Baritone/Minecraft version (see log).");
			disabledUntil.put(m, Long.MAX_VALUE);
		} else {
			Log.error("survival module '" + m.name() + "' failed; disabled for " + DISABLE_TICKS / 20 + "s", e);
			disabledUntil.put(m, ctx.tick() + DISABLE_TICKS);
		}
		if (active == m) {
			active = null;
			try {
				m.onLoseControl(ctx);
			} catch (RuntimeException | LinkageError e2) {
				Log.error("survival module '" + m.name() + "' failed while releasing control", e2);
			}
		}
		try {
			m.reset();
		} catch (RuntimeException | LinkageError ignored) {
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
		pending = null;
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
		if (VoidRescue.rescuing()) {
			return "void rescue (elytra)";
		}
		return active == null ? "idle" : active.describe();
	}
}
