package dev.farmbot.mobfarm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EnderSafetyTest {
	private static final EnderSafety.V EYE = new EnderSafety.V(0.5, 65.62, 0.5);

	@Test
	void viewVectorConvention() {
		EnderSafety.V south = EnderSafety.view(0f, 0f);
		assertEquals(0.0, south.x(), 1e-9);
		assertEquals(1.0, south.z(), 1e-9);
		EnderSafety.V east = EnderSafety.view(-90f, 0f);
		assertEquals(1.0, east.x(), 1e-9);
		EnderSafety.V down = EnderSafety.view(0f, 90f);
		assertEquals(-1.0, down.y(), 1e-9);
	}

	@Test
	void staringAtTheEyes() {
		EnderSafety.V head = new EnderSafety.V(0.5, 66.55, 10.5); // 10 blocks south, eyes ~1 block higher
		EnderSafety.V toHead = new EnderSafety.V(0, head.y() - EYE.y(), 10);
		double len = Math.sqrt(toHead.y() * toHead.y() + 100);
		EnderSafety.V exact = new EnderSafety.V(0, toHead.y() / len, 10 / len);
		assertTrue(EnderSafety.stares(EYE, exact, head));
		assertTrue(EnderSafety.stares(EYE, EnderSafety.view(0f, 0f), head), "level gaze at 10 blocks is inside the safety cone");
		assertFalse(EnderSafety.stares(EYE, EnderSafety.view(0f, 90f), head), "looking at the ground");
		assertFalse(EnderSafety.stares(EYE, EnderSafety.view(180f, 0f), head), "looking away");
		assertFalse(EnderSafety.stares(EYE, exact, new EnderSafety.V(0.5, 66.55, 80.5)), "beyond 64 blocks");
	}

	@Test
	void safeAimAvoidsOtherEndermen() {
		EnderSafety.V head = new EnderSafety.V(0.5, 66.55, 6.5);
		// a zombie right in front of the enderman, same line of sight to the enderman's eyes
		EnderSafety.V zombieHead = new EnderSafety.V(0.5, 66.2, 3.5);
		assertFalse(EnderSafety.safeAim(EYE, zombieHead, List.of(head)));
		assertTrue(EnderSafety.safeAim(EYE, new EnderSafety.V(0.5, 64.2, 3.5), List.of(head)), "aiming at its feet is fine");
		assertTrue(EnderSafety.safeAim(EYE, zombieHead, List.of()), "no endermen around");
		// a target to the east while the enderman stands south
		assertTrue(EnderSafety.safeAim(EYE, new EnderSafety.V(3.5, 65.5, 0.5), List.of(head)));
	}

	@Test
	void idleLookIsTheGroundUnlessAnEndermanIsBelow() {
		float[] r = EnderSafety.idleLook(EYE, 30f, List.of(new EnderSafety.V(0.5, 66.55, 6.5)));
		assertEquals(90f, r[1]);
		assertEquals(30f, r[0]);
		// enderman directly below the spot: straight down would stare, the next candidate is used
		List<EnderSafety.V> below = List.of(new EnderSafety.V(0.5, 60.0, 0.5));
		float[] r2 = EnderSafety.idleLook(EYE, 30f, below);
		assertTrue(EnderSafety.safeView(EYE, EnderSafety.view(r2[0], r2[1]), below));
		assertNotEquals(90f, r2[1]);
		// every candidate checked: the result never stares when a safe one exists
		List<EnderSafety.V> many = List.of(new EnderSafety.V(0.5, 60.0, 0.5), new EnderSafety.V(0.5, 66.55, 6.5),
				new EnderSafety.V(6.5, 66.55, 0.5));
		float[] r3 = EnderSafety.idleLook(EYE, 0f, many);
		assertTrue(EnderSafety.safeView(EYE, EnderSafety.view(r3[0], r3[1]), many));
		assertEquals(-180f, EnderSafety.wrap(180f));
		assertEquals(90f, EnderSafety.wrap(450f));
	}
}
