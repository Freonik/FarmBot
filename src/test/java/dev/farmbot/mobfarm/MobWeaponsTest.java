package dev.farmbot.mobfarm;

import dev.farmbot.logic.ToolPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MobWeaponsTest {
	private static final ToolPolicy.Limits L = new ToolPolicy.Limits(10, 5, 30);

	private static MobWeapons.Weapon w(int slot, String id, int remaining, int max, boolean looting) {
		return new MobWeapons.Weapon(slot, id, remaining, max, looting, looting);
	}

	@Test
	void withoutLootingSameAsToolPolicy() {
		List<MobWeapons.Weapon> ws = List.of(w(0, "minecraft:iron_sword", 200, 250, false), w(1, "minecraft:diamond_axe", 1500, 1561, false),
				w(2, "minecraft:diamond_sword", 1500, 1561, false));
		List<ToolPolicy.Tool> tools = ws.stream().map(x -> new ToolPolicy.Tool(x.slot(), x.itemId(), x.remaining(), x.maxDurability(),
				x.enchanted())).toList();
		assertEquals(ToolPolicy.chooseWeapon(tools, L, true), MobWeapons.choose(ws, L, true));
		assertEquals(2, MobWeapons.choose(ws, L, true));
		assertEquals(ToolPolicy.chooseWeapon(tools, L, false), MobWeapons.choose(ws, L, false));
		assertEquals(1, MobWeapons.choose(ws, L, false));
	}

	@Test
	void lootingPreferredWhenSimilar() {
		// diamond sword (112) with Looting vs netherite sword (128): 112*8 = 896 >= 128*7 = 896 -> Looting
		assertEquals(1, MobWeapons.choose(List.of(w(0, "minecraft:netherite_sword", 2000, 2031, false),
				w(1, "minecraft:diamond_sword", 1500, 1561, true)), L, true));
		// iron sword (96) with Looting vs diamond sword (112): 768 < 784 -> the stronger one
		assertEquals(0, MobWeapons.choose(List.of(w(0, "minecraft:diamond_sword", 1500, 1561, false),
				w(1, "minecraft:iron_sword", 200, 250, true)), L, true));
		// two Looting weapons: the stronger one
		assertEquals(2, MobWeapons.choose(List.of(w(0, "minecraft:diamond_sword", 1500, 1561, false),
				w(1, "minecraft:iron_sword", 200, 250, true), w(2, "minecraft:diamond_sword", 1500, 1561, true)), L, true));
	}

	@Test
	void lootingNeverOverridesDurabilityOrSweep() {
		// retired Looting sword (5/1561 left) is never used
		assertEquals(0, MobWeapons.choose(List.of(w(0, "minecraft:diamond_sword", 1500, 1561, false),
				w(1, "minecraft:diamond_sword", 5, 1561, true)), L, true));
		// swords not allowed (sweep would hit bystanders): the Looting sword is skipped, the axe is used
		assertEquals(0, MobWeapons.choose(List.of(w(0, "minecraft:iron_axe", 200, 250, false),
				w(1, "minecraft:diamond_sword", 1500, 1561, true)), L, false));
		assertEquals(-1, MobWeapons.choose(List.of(w(1, "minecraft:diamond_sword", 1500, 1561, true)), L, false));
		assertEquals(-1, MobWeapons.choose(List.of(), L, true));
		assertEquals(-1, MobWeapons.choose(null, L, true));
		// non-weapons with Looting are ignored
		assertEquals(-1, MobWeapons.choose(List.of(w(3, "minecraft:diamond_pickaxe", 1500, 1561, true)), L, true));
	}

	@Test
	void similarity() {
		assertTrue(MobWeapons.similar(112, 128));
		assertTrue(MobWeapons.similar(128, 128));
		assertFalse(MobWeapons.similar(96, 112));
		assertTrue(MobWeapons.similar(130, 128));
	}
}
