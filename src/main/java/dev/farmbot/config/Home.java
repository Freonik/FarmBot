package dev.farmbot.config;

/** Saved home position; {@code dimension} is a dimension id like "minecraft:overworld". */
public record Home(int x, int y, int z, String dimension) {
	public String describe() {
		return x + " " + y + " " + z + " (" + dimension + ")";
	}
}
