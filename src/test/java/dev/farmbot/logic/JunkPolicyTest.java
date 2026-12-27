package dev.farmbot.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JunkPolicyTest {
	private static JunkPolicy.Stack s(int i, String id, int n) {
		return new JunkPolicy.Stack(i, "minecraft:" + id, n);
	}

	@Test
	void keepsFullestJunkStackAndTargets() {
		var inv = List.of(s(0, "diamond_pickaxe", 1), s(3, "netherrack", 20), s(5, "netherrack", 64), s(7, "ancient_debris", 3));
		assertEquals(3, JunkPolicy.pick(inv, Set.of("minecraft:ancient_debris"), 2));
		var one = List.of(s(5, "netherrack", 64), s(7, "ancient_debris", 3));
		assertEquals(-1, JunkPolicy.pick(one, Set.of(), 2));
		assertEquals(-1, JunkPolicy.pick(inv, Set.of(), 20)); // plenty of room: keep everything
		var cobble = List.of(s(1, "cobblestone", 64), s(2, "cobblestone", 64));
		assertEquals(-1, JunkPolicy.pick(cobble, Set.of("minecraft:cobblestone"), 0)); // mining cobblestone
	}
}
