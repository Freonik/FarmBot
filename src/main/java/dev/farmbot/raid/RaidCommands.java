package dev.farmbot.raid;

import dev.farmbot.chat.ReplyTarget;
import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.BotCommand;
import dev.farmbot.util.BaritoneBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Entry point of the raid feature ({@code raid}, {@code setraidspot}, {@code setraidchest}); called before the main parser. */
public final class RaidCommands {
	private static final int CHEST_SEARCH = 6;

	private RaidCommands() {
	}

	/** True if the line was a raid command (handled, including errors). Never throws. */
	public static boolean handle(BotContext ctx, String line, ReplyTarget reply, String sender) {
		RaidCommandParser.Parsed p;
		try {
			p = RaidCommandParser.parse(line);
		} catch (RuntimeException e) {
			Log.error("raid command parsing failed: " + line, e);
			return false;
		}
		if (p == null) {
			return false;
		}
		try {
			switch (p.kind()) {
				case ERROR -> ctx.chat().reply(reply, p.error());
				case SET_SPOT, SET_SPOT_AT -> setSpot(ctx, p, reply);
				case SET_CHEST -> setChest(ctx, reply);
				case CLEAR_SPOT -> {
					ctx.cfg().raid.spot = null;
					boolean saved = ctx.bot().saveConfig();
					ctx.chat().reply(reply, "Raid spot cleared - its farm protection zone is off" + (saved ? "" : " (WARNING: could not save config)"));
				}
				case SET_KILL, SET_KILL_AT -> {
					BlockPos k = p.kind() == RaidCommandParser.Kind.SET_KILL_AT ? new BlockPos(p.x(), p.y(), p.z()) : killCell(ctx);
					if (k == null) {
						ctx.chat().reply(reply, "No hopper next to me and no block under my crosshair - use setraidkill x y z.");
					} else {
						ctx.cfg().raid.killCell = new RaidConfig.Pos(k.getX(), k.getY(), k.getZ(), ctx.dimension());
						boolean saved = ctx.bot().saveConfig();
						ctx.chat().reply(reply, "Raid kill cell set to " + ctx.cfg().raid.killCell.describe()
								+ (saved ? "" : " (WARNING: could not save config)"));
					}
				}
				case CLEAR_KILL -> {
					ctx.cfg().raid.killCell = null;
					boolean saved = ctx.bot().saveConfig();
					ctx.chat().reply(reply, "Raid kill cell cleared" + (saved ? "" : " (WARNING: could not save config)"));
				}
				case CLEAR_CHEST -> {
					ctx.cfg().raid.chest = null;
					boolean saved = ctx.bot().saveConfig();
					ctx.chat().reply(reply, "Raid chest cleared" + (saved ? "" : " (WARNING: could not save config)"));
				}
				case RAID -> start(ctx, p, reply);
			}
		} catch (RuntimeException | LinkageError e) {
			Log.error("raid command failed: " + line, e);
			ctx.chat().reply(reply, "Command failed: " + e);
		}
		return true;
	}

	private static void setSpot(BotContext ctx, RaidCommandParser.Parsed p, ReplyTarget reply) {
		BlockPos pos = p.kind() == RaidCommandParser.Kind.SET_SPOT_AT ? new BlockPos(p.x(), p.y(), p.z()) : ctx.player().blockPosition();
		String bad = dev.farmbot.protect.SpotRules.check(ctx, pos);
		if (bad != null) {
			ctx.chat().reply(reply, bad);
			return;
		}
		ctx.cfg().raid.spot = new RaidConfig.Pos(pos.getX(), pos.getY(), pos.getZ(), ctx.dimension());
		boolean saved = ctx.bot().saveConfig();
		RaidEvents.log(RaidEvents.Type.RAID_SPOT_SET, "pos=" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + " dim=" + ctx.dimension());
		ctx.chat().reply(reply, "Raid spot set to " + ctx.cfg().raid.spot.describe() + "; farm protection "
				+ ctx.cfg().raid.protectRadius + " blocks around it" + (saved ? "" : " (WARNING: could not save config)"));
	}

	private static void setChest(BotContext ctx, ReplyTarget reply) {
		BlockPos chest = null;
		if (ctx.mc().hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && isChest(ctx, hit.getBlockPos())) {
			chest = hit.getBlockPos();
		} else {
			BlockPos me = ctx.player().blockPosition();
			double best = Double.MAX_VALUE;
			for (BlockPos q : BlockPos.betweenClosed(me.offset(-CHEST_SEARCH, -3, -CHEST_SEARCH), me.offset(CHEST_SEARCH, 3, CHEST_SEARCH))) {
				if (isChest(ctx, q) && q.distSqr(me) < best) {
					best = q.distSqr(me);
					chest = q.immutable();
				}
			}
		}
		if (chest == null) {
			ctx.chat().reply(reply, "No chest or barrel within " + CHEST_SEARCH + " blocks (or looked at).");
			return;
		}
		ctx.cfg().raid.chest = new RaidConfig.Pos(chest.getX(), chest.getY(), chest.getZ(), ctx.dimension());
		boolean saved = ctx.bot().saveConfig();
		RaidEvents.log(RaidEvents.Type.RAID_CHEST_SET, "pos=" + chest.getX() + "," + chest.getY() + "," + chest.getZ()
				+ " dim=" + ctx.dimension());
		ctx.chat().reply(reply, "Raid chest set to " + ctx.cfg().raid.chest.describe() + (saved ? "" : " (WARNING: could not save config)"));
	}

	/**
	 * The kill cell: the crosshair's block itself (BlockHitResult.getBlockPos, never the face-adjacent cell) when it is a
	 * hopper; else the hopper within 3 blocks of the bot nearest to the crosshair (the bot's own crosshair is often not
	 * on it); else the crosshair's block.
	 */
	private static BlockPos killCell(BotContext ctx) {
		BlockPos hitPos = ctx.mc().hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos() : null;
		if (hitPos != null && ctx.level().getBlockState(hitPos).getBlock() instanceof net.minecraft.world.level.block.HopperBlock) {
			return hitPos.immutable();
		}
		BlockPos me = ctx.player().blockPosition();
		BlockPos ref = hitPos != null ? hitPos : me;
		BlockPos best = null;
		for (BlockPos q : BlockPos.betweenClosed(me.offset(-3, -2, -3), me.offset(3, 2, 3))) {
			if (ctx.level().getBlockState(q).getBlock() instanceof net.minecraft.world.level.block.HopperBlock
					&& (best == null || q.distSqr(ref) < best.distSqr(ref))) {
				best = q.immutable();
			}
		}
		return best != null ? best : hitPos == null ? null : hitPos.immutable();
	}

	private static boolean isChest(BotContext ctx, BlockPos p) {
		Block b = ctx.level().getBlockState(p).getBlock();
		return b instanceof ChestBlock || b instanceof BarrelBlock;
	}

	private static void start(BotContext ctx, RaidCommandParser.Parsed p, ReplyTarget reply) {
		if (!BaritoneBridge.available()) {
			ctx.chat().reply(reply, "Baritone is not installed or failed to load - cannot move.");
			return;
		}
		if (ctx.bot().deaths().isDead()) {
			ctx.chat().reply(reply, "I am dead; respawn me first.");
			return;
		}
		if (!ctx.bot().survival().enabled()) {
			ctx.bot().survival().setEnabled(true);
			ctx.chat().reply(reply, "Automation re-enabled for the new task.");
		}
		if (!dev.farmbot.protect.FarmProtection.guardActive()) {
			ctx.chat().reply(reply, "Not starting the raid farm: protection not active (block guard missing: "
					+ String.join(", ", dev.farmbot.protect.FarmProtection.missingInGameMode()) + ").");
			return;
		}
		BotCommand cmd = new BotCommand(BotCommand.Type.RAID, p.describe(), p.raids(), p.minutes() > 0 ? p.minutes() + "m" : "");
		ctx.bot().tasks().start(ctx, new RaidTask(cmd, p), reply);
	}
}
