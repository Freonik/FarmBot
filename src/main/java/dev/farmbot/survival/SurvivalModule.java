package dev.farmbot.survival;

import dev.farmbot.core.BotContext;

/**
 * An always-on survival behaviour. Each tick the {@link SurvivalManager} gives control to the
 * highest-priority module that wants it; while any module has control, the work task is suspended.
 */
public interface SurvivalModule {
	String name();

	/** Higher runs first. */
	int priority();

	boolean wantsControl(BotContext ctx);

	/** True if the work task must stay paused even when this module is not acting (e.g. low health). */
	default boolean blocksWork(BotContext ctx) {
		return false;
	}

	default void onGainControl(BotContext ctx) {
	}

	void tickControl(BotContext ctx);

	default void onLoseControl(BotContext ctx) {
	}

	/** Runs every tick in which no module has control (cheap housekeeping such as armor). */
	default void tickIdle(BotContext ctx) {
	}

	/** Forget all state (disconnect, death, stop command). Must not touch the game. */
	default void reset() {
	}

	/** One-line state for status/HUD. */
	default String describe() {
		return name();
	}
}
