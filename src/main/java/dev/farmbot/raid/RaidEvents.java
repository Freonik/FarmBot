package dev.farmbot.raid;

/** "FARMBOT_EVENT RAID_&lt;TYPE&gt; &lt;details&gt;" lines of the raid feature. Minecraft-free. */
public final class RaidEvents {
	public enum Type {
		RAID_SPOT_SET, RAID_CHEST_SET, RAID_STARTED, RAID_WAVE, RAID_WON, RAID_LOST, RAID_DRINK, RAID_TRIGGER_TIMEOUT,
		RAID_LOOT, RAID_DEPOSIT, RAID_DONE, RAID_FIGHT_DECISION
	}

	private RaidEvents() {
	}

	public static String format(Type type, String details) {
		String d = details == null ? "" : details.replace('\n', ' ').replace('\r', ' ').trim();
		return d.isEmpty() ? "FARMBOT_EVENT " + type.name() : "FARMBOT_EVENT " + type.name() + " " + d;
	}

	public static void log(Type type, String details) {
		dev.farmbot.core.Log.info(format(type, details));
	}
}
