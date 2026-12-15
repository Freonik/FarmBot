package dev.farmbot.mobfarm;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.config.Home;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Log;
import dev.farmbot.util.BaritoneBridge;
import dev.farmbot.util.Ids;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.phys.Vec3;

/**
 * Entry point for the mob-farm commands, called by CommandHandler before the main parser. All replies go
 * through the normal reply path ({@code ctx.chat().reply}).
 */
public final class MobFarmCommands {
	/** setmobchest looks for the nearest chest/barrel within this distance of the bot. */
	static final double CHEST_SEARCH = 6.0;

	private MobFarmCommands() {
	}

	/** @return true if the line was a mob-farm command (handled, or answered with an error) */
	public static boolean handle(FarmBot bot, BotContext ctx, String line, ReplyTarget reply) {
		MobFarmCommandParser.Parsed p;
		try {
			p = MobFarmCommandParser.parse(line);
		} catch (RuntimeException e) {
			Log.error("mobfarm command parsing failed: " + line, e);
			return false;
		}
		if (p == null) {
			return false;
		}
		try {
			if (p.kind() == MobFarmCommandParser.Kind.ERROR) {
				ctx.chat().reply(reply, p.error());
				return true;
			}
			Log.info("Command from " + reply.label() + ": " + p.describe());
			MobFarmConfig cfg = ctx.cfg().mobfarm;
			switch (p.kind()) {
				case SET_SPOT_HERE, SET_SPOT_AT -> {
					BlockPos pos = p.kind() == MobFarmCommandParser.Kind.SET_SPOT_AT ? new BlockPos(p.x(), p.y(), p.z())
							: ctx.player().blockPosition();
					String bad = dev.farmbot.protect.SpotRules.check(ctx, pos);
					if (bad != null) {
						ctx.chat().reply(reply, bad);
						return true;
					}
					cfg.spot = new Home(pos.getX(), pos.getY(), pos.getZ(), ctx.dimension());
					boolean saved = bot.saveConfig();
					MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_SPOT_SET, "at=" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
							+ " dim=" + ctx.dimension());
					ctx.chat().reply(reply, "Mob spot set to " + cfg.spot.describe() + (saved ? "" : " (WARNING: could not save config)"));
				}
				case CLEAR_SPOT -> {
					cfg.spot = null;
					boolean saved = bot.saveConfig();
					ctx.chat().reply(reply, "Mob spot cleared" + (saved ? "" : " (WARNING: could not save config)"));
				}
				case SET_CHEST -> setChest(bot, ctx, reply, cfg);
				case CLEAR_CHEST -> {
					cfg.chest = null;
					boolean saved = bot.saveConfig();
					ctx.chat().reply(reply, "Mob chest cleared - deposits go to the home chests" + (saved ? "" : " (WARNING: could not save config)"));
				}
				case START -> start(bot, ctx, p, reply);
				default -> ctx.chat().reply(reply, "usage: " + MobFarmCommandParser.USAGE);
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("mobfarm command failed: " + line, e);
			ctx.chat().reply(reply, "Command failed: " + e);
		}
		return true;
	}

	private static void setChest(FarmBot bot, BotContext ctx, ReplyTarget reply, MobFarmConfig cfg) {
		BlockPos me = ctx.player().blockPosition();
		Vec3 from = ctx.player().position();
		BlockPos best = null;
		double bestD = Double.MAX_VALUE;
		int r = (int) Math.ceil(CHEST_SEARCH);
		for (BlockPos q : BlockPos.betweenClosed(me.offset(-r, -r, -r), me.offset(r, r, r))) {
			Block b = ctx.level().getBlockState(q).getBlock();
			if (!(b instanceof ChestBlock) && !(b instanceof BarrelBlock)) {
				continue;
			}
			double d = Vec3.atCenterOf(q).distanceTo(from);
			if (d <= CHEST_SEARCH && d < bestD) {
				bestD = d;
				best = q.immutable();
			}
		}
		if (best == null) {
			ctx.chat().reply(reply, "No chest or barrel within " + (int) CHEST_SEARCH + " blocks of me - stand next to the mob farm's chest.");
			return;
		}
		cfg.chest = new Home(best.getX(), best.getY(), best.getZ(), ctx.dimension());
		boolean saved = bot.saveConfig();
		String what = Ids.shortId(Ids.of(ctx.level().getBlockState(best).getBlock()));
		MobFarmEvents.event(MobFarmEvents.Type.MOBFARM_CHEST_SET, "at=" + best.getX() + "," + best.getY() + "," + best.getZ()
				+ " dim=" + ctx.dimension() + " block=" + what);
		ctx.chat().reply(reply, "Mob chest set to the " + what + " at " + cfg.chest.describe() + (saved ? "" : " (WARNING: could not save config)"));
	}

	/** Same checks as CommandHandler.start, then hands the task to the TaskManager. */
	private static void start(FarmBot bot, BotContext ctx, MobFarmCommandParser.Parsed p, ReplyTarget reply) {
		if (p.item() != null && Ids.item(p.item()).isEmpty()) {
			ctx.chat().reply(reply, "Unknown item '" + p.item() + "'. usage: mobfarm <item> <count>, e.g. mobfarm gunpowder 640");
			return;
		}
		if (!BaritoneBridge.available()) {
			ctx.chat().reply(reply, "Baritone is not installed or failed to load - cannot move.");
			return;
		}
		if (bot.deaths().isDead()) {
			ctx.chat().reply(reply, "I am dead; respawn me first.");
			return;
		}
		if (!bot.survival().enabled()) {
			bot.survival().setEnabled(true);
			ctx.chat().reply(reply, "Automation re-enabled for the new task.");
		}
		if (!dev.farmbot.protect.FarmProtection.guardActive()) {
			ctx.chat().reply(reply, "Not starting the mob farm: protection not active (block guard missing: "
					+ String.join(", ", dev.farmbot.protect.FarmProtection.missingInGameMode()) + ").");
			return;
		}
		MobFarmProtection.ensureRegistered(bot);
		bot.tasks().start(ctx, new MobFarmTask(p), reply);
	}
}
