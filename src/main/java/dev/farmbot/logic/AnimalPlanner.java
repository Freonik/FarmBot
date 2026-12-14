package dev.farmbot.logic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Decides which animals of one type to cull and which to feed (breed). Pure logic. */
public final class AnimalPlanner {
	/** Vanilla breeding cooldown of a parent (5 minutes). */
	public static final long BREED_COOLDOWN_TICKS = 6000;

	/**
	 * @param lastBred tick when FarmBot last fed this animal, or -1
	 */
	public record Animal(int id, boolean baby, boolean named, boolean tamed, long lastBred) {
		boolean protectedFromHarm() {
			return baby || named || tamed;
		}
	}

	public record Plan(List<Integer> cull, List<Integer> breed) {
	}

	private AnimalPlanner() {
	}

	public static Plan plan(List<Animal> animals, int keep, long now) {
		List<Animal> adults = new ArrayList<>();
		for (Animal a : animals) {
			if (!a.baby()) {
				adults.add(a);
			}
		}
		int keepCount = Math.max(2, keep);
		int surplus = adults.size() - keepCount;
		List<Animal> cullable = new ArrayList<>();
		for (Animal a : adults) {
			if (!a.protectedFromHarm()) {
				cullable.add(a);
			}
		}
		// cull animals that cannot breed right now first, then by id (deterministic)
		cullable.sort(Comparator.comparing((Animal a) -> !onCooldown(a, now)).thenComparingInt(Animal::id));
		List<Integer> cull = new ArrayList<>();
		for (int i = 0; i < cullable.size() && cull.size() < surplus; i++) {
			cull.add(cullable.get(i).id());
		}
		List<Animal> breedable = new ArrayList<>();
		for (Animal a : adults) {
			if (!cull.contains(a.id()) && !a.tamed() && !onCooldown(a, now)) {
				breedable.add(a);
			}
		}
		breedable.sort(Comparator.comparingInt(Animal::id));
		List<Integer> breed = new ArrayList<>();
		int pairs = breedable.size() / 2;
		for (int i = 0; i < pairs * 2; i++) {
			breed.add(breedable.get(i).id());
		}
		return new Plan(cull, breed);
	}

	static boolean onCooldown(Animal a, long now) {
		return a.lastBred() >= 0 && now - a.lastBred() < BREED_COOLDOWN_TICKS;
	}
}
