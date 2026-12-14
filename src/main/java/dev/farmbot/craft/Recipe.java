package dev.farmbot.craft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A shaped crafting recipe. {@code cells} is row-major, {@code width} x {@code height}; null = empty.
 * Fits the 2x2 inventory grid when both sides are at most 2.
 */
public record Recipe(String output, int outputCount, int width, int height, List<Ingredient> cells) {
	public Recipe {
		if (cells.size() != width * height) {
			throw new IllegalArgumentException("pattern size");
		}
		cells = java.util.Collections.unmodifiableList(new ArrayList<>(cells));
	}

	public boolean fits2x2() {
		return width <= 2 && height <= 2;
	}

	/** How many of each ingredient one craft consumes (by ingredient key). */
	public Map<Ingredient, Integer> perCraft() {
		Map<Ingredient, Integer> m = new LinkedHashMap<>();
		for (Ingredient i : cells) {
			if (i != null) {
				m.merge(i, 1, Integer::sum);
			}
		}
		return m;
	}

	/** Grid cell index (row-major in a {@code gridSide} grid) of pattern cell {@code i}. */
	public int gridIndex(int i, int gridSide) {
		int row = i / width;
		int col = i % width;
		return row * gridSide + col;
	}

	/** Builds a recipe from rows like "PPP", " S ", " S " and a legend. */
	static Recipe shaped(String output, int count, Map<Character, Ingredient> legend, String... rows) {
		int h = rows.length;
		int w = 0;
		for (String r : rows) {
			w = Math.max(w, r.length());
		}
		List<Ingredient> cells = new ArrayList<>();
		for (String r : rows) {
			for (int c = 0; c < w; c++) {
				char ch = c < r.length() ? r.charAt(c) : ' ';
				cells.add(ch == ' ' ? null : legend.get(ch));
			}
		}
		return new Recipe(output.startsWith("minecraft:") ? output : "minecraft:" + output, count, w, h, cells);
	}
}
