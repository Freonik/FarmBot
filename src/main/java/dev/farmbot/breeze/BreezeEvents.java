package dev.farmbot.breeze;

/**
 * Machine readable event lines of the breeze feature, in the same format as
 * {@link dev.farmbot.logic.Events}: "FARMBOT_EVENT BREEZE_&lt;TYPE&gt; &lt;details&gt;". Minecraft-free.
 */
public final class BreezeEvents {
	public enum Type {
		BREEZE_SPOT_SET, BREEZE_STARTED, BREEZE_REFUSED, BREEZE_TRAVEL, BREEZE_ARRIVED, BREEZE_SPAWNER,
		BREEZE_ENGAGE, BREEZE_KILLED, BREEZE_LOOT, BREEZE_EDGE, BREEZE_RETREAT, BREEZE_COOLDOWN,
		BREEZE_DEATH, BREEZE_RESTART, BREEZE_DONE
	}

	private BreezeEvents() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}

	/** Writes the event to the FarmBot log. */
	public static void log(Type type, String details) {
		dev.farmbot.core.Log.info(format(type, details));
	}
}
