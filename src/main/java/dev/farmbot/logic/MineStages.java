package dev.farmbot.logic;

/**
 * Order of the ore-mining stages per mode:
 * auto = nearby (Baritone's normal search for known/visible ores) -> caves -> strip;
 * caves = caves only; strip = Baritone search + strip mining at the ore layer.
 */
public final class MineStages {
	public enum Stage { NEARBY, CAVES, STRIP, DONE }

	private MineStages() {
	}

	public static Stage first(String mode) {
		return switch (mode == null ? "" : mode) {
			case "auto" -> Stage.NEARBY;
			case "caves" -> Stage.CAVES;
			default -> Stage.STRIP;
		};
	}

	/** Stage after {@code current} ran out (nothing found / time limit). */
	public static Stage next(String mode, Stage current) {
		if ("auto".equals(mode)) {
			return switch (current) {
				case NEARBY -> Stage.CAVES;
				case CAVES -> Stage.STRIP;
				default -> Stage.DONE;
			};
		}
		return Stage.DONE;
	}
}
