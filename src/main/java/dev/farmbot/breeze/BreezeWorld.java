package dev.farmbot.breeze;

import dev.farmbot.util.Ids;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Client-world helpers for the breeze feature: block grid view and trial spawner lookup. */
final class BreezeWorld {
	private static final String[] HAZARD_IDS = {"minecraft:lava", "minecraft:fire", "minecraft:soul_fire",
			"minecraft:magma_block", "minecraft:campfire", "minecraft:soul_campfire", "minecraft:powder_snow",
			"minecraft:cactus", "minecraft:sweet_berry_bush", "minecraft:wither_rose", "minecraft:pointed_dripstone",
			"minecraft:cobweb"};
	private static Set<Block> hazards;

	private BreezeWorld() {
	}

	private static Set<Block> hazards() {
		if (hazards == null) {
			Set<Block> s = new HashSet<>();
			for (String id : HAZARD_IDS) {
				Ids.block(id).ifPresent(s::add);
			}
			hazards = s;
		}
		return hazards;
	}

	/** The live client world as a {@link DropEdge.Grid}; unloaded blocks are air (never solid) and hazardous. */
	static DropEdge.Grid grid(ClientLevel level) {
		return new DropEdge.Grid() {
			private final BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

			@Override
			public boolean solid(int x, int y, int z) {
				m.set(x, y, z);
				if (!level.isLoaded(m)) {
					return false;
				}
				BlockState s = level.getBlockState(m);
				return !s.getCollisionShape(level, m).isEmpty();
			}

			@Override
			public boolean hazard(int x, int y, int z) {
				m.set(x, y, z);
				if (!level.isLoaded(m)) {
					return true;
				}
				BlockState s = level.getBlockState(m);
				return !s.getFluidState().isEmpty() || hazards().contains(s.getBlock());
			}
		};
	}

	/** A trial spawner as the client sees it. */
	record SpawnerInfo(BlockPos pos, String phaseName, String mobId, boolean ominous) {
		SpawnerStates.Phase phase() {
			return SpawnerStates.parse(phaseName);
		}
	}

	/** Trial spawners whose block is within {@code radius} of {@code center} (loaded chunks only). */
	static List<SpawnerInfo> spawners(ClientLevel level, BlockPos center, int radius) {
		List<SpawnerInfo> out = new ArrayList<>();
		long r2 = (long) radius * radius;
		int minCx = (center.getX() - radius) >> 4;
		int maxCx = (center.getX() + radius) >> 4;
		int minCz = (center.getZ() - radius) >> 4;
		int maxCz = (center.getZ() + radius) >> 4;
		for (int cx = minCx; cx <= maxCx; cx++) {
			for (int cz = minCz; cz <= maxCz; cz++) {
				if (!level.hasChunk(cx, cz)) {
					continue;
				}
				LevelChunk chunk = level.getChunk(cx, cz);
				for (BlockEntity be : new ArrayList<>(chunk.getBlockEntities().values())) {
					if (!(be instanceof TrialSpawnerBlockEntity ts) || be.isRemoved()) {
						continue;
					}
					BlockPos p = be.getBlockPos();
					if (p.distSqr(center) > r2) {
						continue;
					}
					BlockState bs = be.getBlockState();
					boolean ominous = bs.getValueOrElse(BlockStateProperties.OMINOUS, false);
					out.add(new SpawnerInfo(p.immutable(), ts.getState().getSerializedName(), mobId(ts), ominous));
				}
			}
		}
		return out;
	}

	/**
	 * Entity id of the spawner's next spawn, from the data the server sends for the spinning display mob
	 * ("spawn_data" in the block entity update tag); "" if the client does not know it.
	 */
	static String mobId(TrialSpawnerBlockEntity ts) {
		try {
			var next = ts.getTrialSpawner().getStateData().pack().nextSpawnData();
			if (next.isEmpty()) {
				return "";
			}
			return next.get().entityToSpawn().getString("id").orElse("");
		} catch (RuntimeException e) {
			return "";
		}
	}
}
