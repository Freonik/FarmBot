package dev.farmbot.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses the text after the command prefix (e.g. "mine diamonds 5") into a {@link BotCommand}.
 * Never throws; invalid input yields {@link Result#error()}.
 */
public final class CommandParser {
	public static final int DEFAULT_MINE_COUNT = 64;
	public static final int DEFAULT_WOOD_COUNT = 32;
	public static final int MAX_COUNT = 100_000;

	private static final java.util.regex.Pattern PLAYER_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9_]{1,16}");
	private static final java.util.regex.Pattern BLOCK_ID = java.util.regex.Pattern.compile("([a-z0-9_.-]+:)?[a-z0-9_./-]+");

	private CommandParser() {
	}

	public record Result(BotCommand command, String error) {
		public boolean ok() {
			return command != null;
		}

		static Result ok(BotCommand c) {
			return new Result(c, null);
		}

		static Result fail(String msg) {
			return new Result(null, msg);
		}
	}

	public static final String USAGE = "Commands: mine <block|alias> [count], wood [count], stop, pause, resume, status, sethome, "
			+ "home, deposit, follow <player>, come, hud, help";

	public static Result parse(String input) {
		if (input == null) {
			return Result.fail("empty command. " + USAGE);
		}
		List<String> args = tokenize(input);
		if (args.isEmpty()) {
			return Result.fail("empty command. " + USAGE);
		}
		String verb = args.get(0).toLowerCase(Locale.ROOT);
		List<String> rest = args.subList(1, args.size());
		switch (verb) {
			case "mine":
			case "m": {
				if (rest.isEmpty()) {
					return Result.fail("usage: mine <block_id|alias> [count]");
				}
				if (rest.size() > 2) {
					return Result.fail("too many arguments. usage: mine <block_id|alias> [count]");
				}
				String block = rest.get(0).toLowerCase(Locale.ROOT);
				if (!BLOCK_ID.matcher(block).matches()) {
					return Result.fail("invalid block id '" + rest.get(0) + "'");
				}
				int count = DEFAULT_MINE_COUNT;
				if (rest.size() == 2) {
					Integer c = parseCount(rest.get(1));
					if (c == null) {
						return Result.fail("count must be a number 1-" + MAX_COUNT + ", got '" + rest.get(1) + "'");
					}
					count = c;
				}
				return Result.ok(new BotCommand(BotCommand.Type.MINE, block, count));
			}
			case "wood":
			case "logs":
			case "chop": {
				if (rest.size() > 1) {
					return Result.fail("too many arguments. usage: wood [count]");
				}
				int count = DEFAULT_WOOD_COUNT;
				if (rest.size() == 1) {
					Integer c = parseCount(rest.get(0));
					if (c == null) {
						return Result.fail("count must be a number 1-" + MAX_COUNT + ", got '" + rest.get(0) + "'");
					}
					count = c;
				}
				return Result.ok(new BotCommand(BotCommand.Type.WOOD, "", count));
			}
			case "follow": {
				if (rest.size() != 1) {
					return Result.fail("usage: follow <player>");
				}
				String name = rest.get(0);
				if (!PLAYER_NAME.matcher(name).matches()) {
					return Result.fail("invalid player name '" + name + "'");
				}
				return Result.ok(new BotCommand(BotCommand.Type.FOLLOW, name, 0));
			}
			default:
				break;
		}
		BotCommand.Type simple = switch (verb) {
			case "stop", "cancel", "halt", "s" -> BotCommand.Type.STOP;
			case "pause", "off" -> BotCommand.Type.PAUSE;
			case "resume", "on" -> BotCommand.Type.RESUME;
			case "status", "st", "info" -> BotCommand.Type.STATUS;
			case "sethome" -> BotCommand.Type.SETHOME;
			case "home" -> BotCommand.Type.HOME;
			case "deposit", "dump", "store" -> BotCommand.Type.DEPOSIT;
			case "come", "here" -> BotCommand.Type.COME;
			case "help", "?" -> BotCommand.Type.HELP;
			case "hud" -> BotCommand.Type.HUD;
			default -> null;
		};
		if (simple == null) {
			return Result.fail("unknown command '" + args.get(0) + "'. " + USAGE);
		}
		if (!rest.isEmpty()) {
			return Result.fail("'" + verb + "' takes no arguments");
		}
		return Result.ok(BotCommand.of(simple));
	}

	static Integer parseCount(String s) {
		if (s == null || s.isEmpty() || s.length() > 7) {
			return null;
		}
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i)) || s.charAt(i) > '9') {
				return null;
			}
		}
		int v;
		try {
			v = Integer.parseInt(s);
		} catch (NumberFormatException e) {
			return null;
		}
		if (v < 1 || v > MAX_COUNT) {
			return null;
		}
		return v;
	}

	static List<String> tokenize(String input) {
		List<String> out = new ArrayList<>();
		for (String part : input.trim().split("\\s+")) {
			if (!part.isEmpty()) {
				out.add(part);
			}
		}
		return out;
	}
}
