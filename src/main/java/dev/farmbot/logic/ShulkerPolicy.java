package dev.farmbot.logic;

import java.util.Collection;

/** Which items go into a shulker box while mining (pure, Minecraft-free). */
public final class ShulkerPolicy {
	/** Start stashing when this few free main-inventory slots are left. */
	public static final int FREE_SLOTS_TRIGGER = 2;

	private ShulkerPolicy() {
	}

	public static boolean isShulkerId(String id) {
		return id != null && id.endsWith("shulker_box");
	}

	/**
	 * Loot worth keeping that the bot does not need: not a shulker, not junk (that is thrown out), not an
	 * ominous bottle, and not something the bot keeps anyway (tools, armor, food, totems, ...).
	 */
	public static boolean stash(String id, boolean isFood, Collection<String> extraKeeps) {
		if (id == null || isShulkerId(id) || JunkPolicy.JUNK.contains(id) || id.equals("minecraft:ominous_bottle")) {
			return false;
		}
		return !DepositPolicy.keep(id, isFood, extraKeeps);
	}
}
