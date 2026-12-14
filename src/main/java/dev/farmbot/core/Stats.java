package dev.farmbot.core;

/** Session counters shown on the HUD and in status. */
public final class Stats {
	public int attacks;
	public int meals;
	public int deaths;
	public int deposits;
	public int tasksDone;

	public void reset() {
		attacks = meals = deaths = deposits = tasksDone = 0;
	}
}
