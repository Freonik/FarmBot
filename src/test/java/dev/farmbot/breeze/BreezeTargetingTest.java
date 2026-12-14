package dev.farmbot.breeze;

import dev.farmbot.breeze.BreezeTargeting.Candidate;
import dev.farmbot.logic.ToolPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BreezeTargetingTest {
	private static final ToolPolicy.Limits LIMITS = new ToolPolicy.Limits(10, 5, 30);

	@Test
	void onlyLivingBreezesInRange() {
		assertEquals(-1, BreezeTargeting.select(List.of(), 16));
		assertEquals(-1, BreezeTargeting.select(null, 16));
		assertEquals(-1, BreezeTargeting.select(List.of(new Candidate(1, false, true, true, 4)), 16), "zombie: never");
		assertEquals(-1, BreezeTargeting.select(List.of(new Candidate(2, true, false, true, 4)), 16), "dead");
		assertEquals(-1, BreezeTargeting.select(List.of(new Candidate(3, true, true, true, 17 * 17)), 16), "too far");
		assertEquals(3, BreezeTargeting.select(List.of(new Candidate(3, true, true, true, 16 * 16)), 16));
	}

	@Test
	void nearestLandedFirst() {
		List<Candidate> c = List.of(
				new Candidate(10, true, true, false, 4),   // airborne, close
				new Candidate(11, true, true, true, 100),  // landed, far
				new Candidate(12, true, true, true, 36),   // landed, nearer
				new Candidate(13, false, true, true, 1));  // not a breeze
		assertEquals(12, BreezeTargeting.select(c, 16));
		assertEquals(10, BreezeTargeting.select(List.of(new Candidate(10, true, true, false, 4),
				new Candidate(9, true, true, false, 9)), 16), "all airborne: nearest");
		assertEquals(5, BreezeTargeting.select(List.of(new Candidate(7, true, true, true, 9),
				new Candidate(5, true, true, true, 9)), 16), "tie: lower id");
	}

	@Test
	void weaponChoiceNeverRetiredNeverBows() {
		var bow = new ToolPolicy.Tool(0, "minecraft:bow", 384, 384, false);
		var crossbow = new ToolPolicy.Tool(1, "minecraft:crossbow", 465, 465, false);
		var sword = new ToolPolicy.Tool(2, "minecraft:diamond_sword", 1500, 1561, false);
		var worn = new ToolPolicy.Tool(3, "minecraft:netherite_sword", 5, 2031, false);
		var axe = new ToolPolicy.Tool(4, "minecraft:iron_axe", 200, 250, false);
		var mace = new ToolPolicy.Tool(5, "minecraft:mace", 500, 500, false);
		assertEquals(-1, BreezeTargeting.chooseWeapon(List.of(bow, crossbow), LIMITS, true));
		assertEquals(2, BreezeTargeting.chooseWeapon(List.of(bow, sword, worn, axe, mace), LIMITS, true));
		assertEquals(4, BreezeTargeting.chooseWeapon(List.of(sword, axe, mace), LIMITS, false), "no swords near bystanders");
		assertEquals(5, BreezeTargeting.chooseWeapon(List.of(worn, mace, bow), LIMITS, true), "mace when no sword/axe");
		var retiredMace = new ToolPolicy.Tool(6, "minecraft:mace", 3, 500, false);
		assertEquals(-1, BreezeTargeting.chooseWeapon(List.of(retiredMace, worn), LIMITS, true));
		var wooden = new ToolPolicy.Tool(7, "minecraft:wooden_axe", 59, 59, false);
		assertEquals(5, BreezeTargeting.chooseWeapon(List.of(wooden, mace), LIMITS, true), "mace beats a wooden axe");
	}

	@Test
	void eta() {
		assertEquals(25, BreezeTargeting.etaSeconds(100));
		assertEquals(1, BreezeTargeting.etaSeconds(0));
	}
}
