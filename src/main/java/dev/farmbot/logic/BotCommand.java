package dev.farmbot.logic;

import java.util.Objects;

/**
 * A parsed bot command. Pure data, no Minecraft types, so it can be unit tested.
 *
 * @param type   command kind
 * @param target block/alias for {@link Type#MINE}, player name for {@link Type#FOLLOW}, the whole command
 *               line for {@link Type#SMELT}/{@link Type#XP}/{@link Type#BREEZE}/{@link Type#RAID}/{@link Type#MOBFARM}, otherwise empty
 * @param count  requested amount for MINE/WOOD (always >= 1), otherwise 0
 */
public record BotCommand(Type type, String target, int count, String mode, int minY, int maxY) {
	/** minY/maxY value meaning "no Y range given". */
	public static final int NO_Y = Integer.MIN_VALUE;

	public BotCommand(Type type, String target, int count) {
		this(type, target, count, "");
	}

	public BotCommand(Type type, String target, int count, String mode) {
		this(type, target, count, mode, NO_Y, NO_Y);
	}

	/** A Y range was given (mine ... y10-20). */
	public boolean hasYRange() {
		return minY != NO_Y && maxY != NO_Y;
	}

	public enum Type {
		MINE, WOOD, STOP, PAUSE, RESUME, STATUS, SETHOME, HOME, DEPOSIT, FOLLOW, COME, HELP, HUD,
		SETFIELD, FARM, SETPEN, ANIMALS, WEBS, GIVE,
		CRAFT, SMELT, XP, BREEZE, RAID, MOBFARM, STASH, ELYTRA, FLY
	}

	public BotCommand {
		Objects.requireNonNull(type, "type");
		target = target == null ? "" : target;
		mode = mode == null ? "" : mode;
	}

	public static BotCommand of(Type type) {
		return new BotCommand(type, "", 0);
	}

	/** True for commands that start a long-running work task. */
	public boolean isWork() {
		return switch (type) {
			case MINE, WOOD, HOME, DEPOSIT, FOLLOW, COME, FARM, ANIMALS, WEBS, CRAFT, SMELT, XP, BREEZE, RAID, MOBFARM, STASH, ELYTRA, FLY -> true;
			default -> false;
		};
	}

	/** Canonical text form, e.g. "mine diamonds 5" (used for logs and resume-after-death). */
	public String describe() {
		return switch (type) {
			case MINE -> "mine " + target + " " + count + (mode.isEmpty() ? "" : " " + mode) + (hasYRange() ? " y" + minY + ".." + maxY : "");
			case WOOD -> "wood " + count;
			case FOLLOW -> "follow " + target;
			case FARM -> "farm " + count;
			case WEBS -> "webs " + count;
			case ANIMALS -> "animals " + target;
			case SETFIELD -> count > 0 ? "setfield " + count : "setfield";
			case SETPEN -> count > 0 ? "setpen " + count : "setpen";
			case GIVE -> "give " + target + (count > 0 ? " " + count : "");
			case CRAFT -> "craft " + target.replace("minecraft:", "") + " " + Math.max(1, count);
			// feature commands keep their canonical command line in target (re-parsed by their own parser)
			case SMELT, XP, BREEZE, RAID, MOBFARM -> target;
			default -> type.name().toLowerCase(java.util.Locale.ROOT);
		};
	}
}
