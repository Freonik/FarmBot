package dev.farmbot.task;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.util.BaritoneBridge;

/** Follows a player with Baritone until stopped (fails if the player stays offline for a minute). */
public final class FollowTask extends WorkTask {
	private static final int OFFLINE_LIMIT = 20 * 60;

	private final String player;
	private int offlineTicks;
	private boolean visible;

	public FollowTask(BotCommand command) {
		super(command);
		this.player = command.target();
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (player.equalsIgnoreCase(ctx.player().getGameProfile().name())) {
			return TaskStatus.failed("I cannot follow myself");
		}
		return BaritoneBridge.follow(player) ? TaskStatus.RUNNING : TaskStatus.failed("Baritone is not available");
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		visible = ctx.level().players().stream().anyMatch(p -> p.getGameProfile().name().equalsIgnoreCase(player));
		boolean online = ctx.player().connection.getPlayerInfoIgnoreCase(player) != null;
		offlineTicks = online ? 0 : offlineTicks + 1;
		if (offlineTicks > OFFLINE_LIMIT) {
			return TaskStatus.failed(player + " is offline");
		}
		return TaskStatus.RUNNING;
	}

	@Override
	protected void onSuspend(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	protected void onResume(BotContext ctx) {
		BaritoneBridge.follow(player);
	}

	@Override
	public void stop(BotContext ctx) {
		BaritoneBridge.cancelAll();
	}

	@Override
	public String progress() {
		return visible ? "following " + player : "waiting for " + player + " (not in view)";
	}
}
