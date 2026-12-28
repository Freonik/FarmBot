package dev.farmbot.seed;

import dev.farmbot.core.BotContext;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.task.TaskStatus;
import dev.farmbot.task.WorkTask;
import dev.farmbot.util.BaritoneBridge;

/** {@code fly <x> <z>}: elytra flight to a column (End or overworld), landing on solid ground near it. */
public final class FlyTask extends WorkTask {
	private Flight flight;
	private final int x;
	private final int z;

	public FlyTask(BotCommand command) {
		super(command);
		String[] w = command.target().split(" ");
		this.x = Integer.parseInt(w[0]);
		this.z = Integer.parseInt(w[1]);
	}

	/** Cruise height: above End Cities, or well above overworld terrain. */
	static int cruiseY(BotContext ctx) {
		return ctx.dimension().equals("minecraft:the_end") ? 170 : (int) Math.min(300, Math.max(200, ctx.player().getY() + 60));
	}

	@Override
	public TaskStatus start(BotContext ctx) {
		if (ctx.dimension().equals("minecraft:the_nether")) {
			return TaskStatus.failed("no flying in the Nether (the roof)");
		}
		double d = Math.hypot(x + 0.5 - ctx.player().getX(), z + 0.5 - ctx.player().getZ());
		String why = Flight.cannotFly(ctx.player(), d);
		if (why != null) {
			return TaskStatus.failed("cannot fly: " + why);
		}
		BaritoneBridge.cancelAll();
		flight = new Flight(x, z, cruiseY(ctx));
		return TaskStatus.RUNNING;
	}

	@Override
	public TaskStatus tick(BotContext ctx) {
		return switch (flight.tick(ctx)) {
			case RUNNING -> TaskStatus.RUNNING;
			case DONE -> TaskStatus.done("Flew to " + x + " " + z + ", " + flight.message());
			case FAILED -> TaskStatus.failed(flight.message());
		};
	}

	@Override
	protected void onSuspend(BotContext ctx) {
	}

	@Override
	protected void onResume(BotContext ctx) {
	}

	@Override
	public void stop(BotContext ctx) {
		if (flight != null) {
			flight.stop();
		}
	}

	@Override
	public String progress() {
		return "flying to " + x + " " + z;
	}
}
