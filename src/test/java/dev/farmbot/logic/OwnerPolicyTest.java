package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OwnerPolicyTest {
	@Test
	void defaultIsFreonik() {
		assertEquals(List.of("Freonik"), OwnerPolicy.effectiveOwners(List.of()));
		assertEquals(List.of("Freonik"), OwnerPolicy.effectiveOwners(null));
		assertTrue(OwnerPolicy.isOwner("freonik", List.of()));
	}

	@Test
	void configCanOnlyNarrow() {
		assertEquals(List.of("Freonik"), OwnerPolicy.effectiveOwners(List.of("Steve", "FREONIK")));
		assertEquals(List.of(), OwnerPolicy.effectiveOwners(List.of("Steve")));
		assertFalse(OwnerPolicy.isOwner("Steve", List.of("Steve")));
		assertFalse(OwnerPolicy.isOwner("Steve", List.of()));
		assertFalse(OwnerPolicy.isOwner(null, List.of()));
		assertFalse(OwnerPolicy.isOwner("Freonik", List.of("Steve")), "narrowed to nobody");
	}
}
