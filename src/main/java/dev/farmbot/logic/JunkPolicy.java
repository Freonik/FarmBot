package dev.farmbot.logic;

import java.util.List;
import java.util.Set;

/**
 * Which inventory stack to throw out while mining. Junk = cheap blocks dug on the way (netherrack,
 * cobblestone, dirt, ...). One junk stack (the fullest) is always kept so Baritone can still pillar and
 * bridge; items the current task collects are never junk. Minecraft-free.
 */
public final class JunkPolicy {
	public static final Set<String> JUNK = Set.of(
			"minecraft:netherrack", "minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:dirt",
			"minecraft:gravel", "minecraft:granite", "minecraft:diorite", "minecraft:andesite", "minecraft:tuff",
			"minecraft:basalt", "minecraft:smooth_basalt", "minecraft:blackstone", "minecraft:soul_soil",
			"minecraft:soul_sand", "minecraft:calcite", "minecraft:flint",
			"minecraft:magma_block", "minecraft:end_stone", "minecraft:sandstone", "minecraft:sand");

	/** Start throwing when this few free main-inventory slots are left. */
	public static final int FREE_SLOTS_TRIGGER = 6;

	private JunkPolicy() {
	}

	public record Stack(int index, String id, int count) {
	}

	/**
	 * @param stacks    main inventory stacks (index 0-35), empty ones left out
	 * @param keep      item ids the task is collecting (never thrown)
	 * @param freeSlots free main-inventory slots
	 * @return inventory index to throw now, or -1
	 */
	public static int pick(List<Stack> stacks, Set<String> keep, int freeSlots) {
		if (freeSlots > FREE_SLOTS_TRIGGER) {
			return -1;
		}
		Stack kept = null;
		for (Stack s : stacks) {
			if (isJunk(s.id(), keep) && (kept == null || s.count() > kept.count())) {
				kept = s;
			}
		}
		for (Stack s : stacks) {
			if (s != kept && isJunk(s.id(), keep)) {
				return s.index();
			}
		}
		return -1;
	}

	static boolean isJunk(String id, Set<String> keep) {
		return JUNK.contains(id) && !keep.contains(id);
	}
}
