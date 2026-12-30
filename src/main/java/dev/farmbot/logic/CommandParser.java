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

	public static final String USAGE = "Commands: (/farmbot gui = menu) mine <block|alias> [count] [caves|strip|auto] [y10-20], wood [count], farm [loops], setfield [radius], "
			+ "animals [type], setpen [radius], webs [count], give <item|all> [count], stop, pause, resume, status, "
			+ "sethome, home, deposit, follow <player>, come, hud, help, craft <item> [count], smelt [item|all] [count], "
			+ "xp <levels> [ores|mobfarm|auto], setxpspot [clear], breeze [rods], setbreeze [x y z], raid [raids|<minutes>m], setraidspot [x y z | clear], setraidchest [clear], setraidkill [x y z | clear], "
			+ "mobfarm [minutes | <item> <count>], setmobspot [x y z | clear], setmobchest [clear], msgs [all|replies|off], stash, seed <number>, endcities [n], elytra [ships] [min <distance>], fly <x> <z>";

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
				if (rest.size() > 4) {
					return Result.fail("too many arguments. usage: " + MINE_USAGE);
				}
				String block = rest.get(0).toLowerCase(Locale.ROOT);
				if (!BLOCK_ID.matcher(block).matches()) {
					return Result.fail("invalid block id '" + rest.get(0) + "'");
				}
				int count = DEFAULT_MINE_COUNT;
				String mode = "";
				boolean haveCount = false;
				int[] yr = null;
				for (String arg : rest.subList(1, rest.size())) {
					String a = arg.toLowerCase(Locale.ROOT);
					if (MINE_MODES.contains(a) && mode.isEmpty()) {
						mode = a;
						continue;
					}
					if (yr == null && a.startsWith("y") && a.length() > 1) {
						yr = parseYRange(a.substring(1));
						if (yr == null) {
							return Result.fail("bad Y range '" + arg + "' - use e.g. y10-20 (or y-60..-50)");
						}
						continue;
					}
					Integer c = haveCount ? null : parseCount(arg);
					if (c == null) {
						return Result.fail("bad argument '" + arg + "'. usage: " + MINE_USAGE);
					}
					count = c;
					haveCount = true;
				}
				return Result.ok(yr == null ? new BotCommand(BotCommand.Type.MINE, block, count, mode)
						: new BotCommand(BotCommand.Type.MINE, block, count, mode, yr[0], yr[1]));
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
			case "setfield":
			case "setpen": {
				BotCommand.Type t = verb.equals("setfield") ? BotCommand.Type.SETFIELD : BotCommand.Type.SETPEN;
				if (rest.isEmpty()) {
					return Result.ok(new BotCommand(t, "", 0));
				}
				Integer r = rest.size() == 1 ? parseCount(rest.get(0)) : null;
				if (r == null || r > MAX_AREA_RADIUS) {
					return Result.fail("usage: " + verb + " [radius 1-" + MAX_AREA_RADIUS + "] (no radius: call twice at opposite corners)");
				}
				return Result.ok(new BotCommand(t, "", r));
			}
			case "farm": {
				return countOnly(BotCommand.Type.FARM, rest, 1, MAX_LOOPS, "farm [loops]");
			}
			case "webs":
			case "cobwebs": {
				return countOnly(BotCommand.Type.WEBS, rest, DEFAULT_WEB_COUNT, MAX_COUNT, "webs [count]");
			}
			case "animals": {
				if (rest.size() > 1) {
					return Result.fail("usage: animals [cow|sheep|pig|chicken|all]");
				}
				String type = rest.isEmpty() ? "all" : rest.get(0).toLowerCase(Locale.ROOT);
				if (type.endsWith("s") && ANIMAL_TYPES.contains(type.substring(0, type.length() - 1))) {
					type = type.substring(0, type.length() - 1);
				}
				if (!ANIMAL_TYPES.contains(type)) {
					return Result.fail("unknown animal '" + rest.get(0) + "' (cow, sheep, pig, chicken or all)");
				}
				return Result.ok(new BotCommand(BotCommand.Type.ANIMALS, type, 0));
			}
			case "give": {
				if (rest.isEmpty() || rest.size() > 2) {
					return Result.fail("usage: give <item|all> [count]");
				}
				String item = rest.get(0).toLowerCase(Locale.ROOT);
				if (!item.equals("all") && !BLOCK_ID.matcher(item).matches()) {
					return Result.fail("invalid item id '" + rest.get(0) + "'");
				}
				int count = 0;
				if (rest.size() == 2) {
					Integer c = parseCount(rest.get(1));
					if (c == null) {
						return Result.fail("count must be a number 1-" + MAX_COUNT);
					}
					count = c;
				}
				return Result.ok(new BotCommand(BotCommand.Type.GIVE, item, count));
			}
			case "elytra": {
				// elytra [ships] [min <distance from the End centre>]
				int ships = 1;
				int min = 0;
				for (int i = 0; i < rest.size(); i++) {
					String a = rest.get(i).toLowerCase(Locale.ROOT);
					if (a.equals("min") && i + 1 < rest.size()) {
						Long v = dev.farmbot.util.CoordParse.block(rest.get(++i));
						if (v == null || v < 0 || v > 29_000_000) {
							return Result.fail("usage: elytra [ships] [min <distance from the End centre>]");
						}
						min = v.intValue();
					} else {
						Integer c = parseCount(a);
						if (c == null || c > 100) {
							return Result.fail("usage: elytra [ships 1-100] [min <distance from the End centre>]");
						}
						ships = c;
					}
				}
				return Result.ok(new BotCommand(BotCommand.Type.ELYTRA, Integer.toString(min), ships));
			}
			case "fly": {
				if (rest.size() != 2) {
					return Result.fail("usage: fly <x> <z>");
				}
				Long x = dev.farmbot.util.CoordParse.block(rest.get(0));
				Long z = dev.farmbot.util.CoordParse.block(rest.get(1));
				if (x == null || z == null || Math.abs(x) > 29_000_000 || Math.abs(z) > 29_000_000) {
					return Result.fail("usage: fly <x> <z> (numbers)");
				}
				return Result.ok(new BotCommand(BotCommand.Type.FLY, x + " " + z, 0));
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
			case "stash", "shulker" -> BotCommand.Type.STASH;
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

	public static final int MAX_AREA_RADIUS = 64;
	public static final java.util.Set<String> MINE_MODES = java.util.Set.of("caves", "strip", "auto");
	static final String MINE_USAGE = "mine <block_id|alias> [count] [caves|strip|auto] [y<min>-<max>]";

	/** "10-20", "10..20", "-60..-50", "-60--50" -> {min, max} within -2048..2048, max - min <= 512; else null. */
	static int[] parseYRange(String s) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("(-?\\d{1,4})(?:\\.\\.|-)(-?\\d{1,4})").matcher(s);
		if (!m.matches()) {
			return null;
		}
		int a = Integer.parseInt(m.group(1));
		int b = Integer.parseInt(m.group(2));
		int lo = Math.min(a, b), hi = Math.max(a, b);
		if (lo < -2048 || hi > 2048 || hi - lo > 512) {
			return null;
		}
		return new int[] {lo, hi};
	}
	public static final int MAX_LOOPS = 1000;
	public static final int DEFAULT_WEB_COUNT = 16;
	public static final java.util.Set<String> ANIMAL_TYPES = java.util.Set.of("cow", "sheep", "pig", "chicken", "all");

	private static Result countOnly(BotCommand.Type type, List<String> rest, int def, int max, String usage) {
		if (rest.size() > 1) {
			return Result.fail("usage: " + usage);
		}
		int count = def;
		if (rest.size() == 1) {
			Integer c = parseCount(rest.get(0));
			if (c == null || c > max) {
				return Result.fail("usage: " + usage + " (number 1-" + max + ")");
			}
			count = c;
		}
		return Result.ok(new BotCommand(type, "", count));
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
