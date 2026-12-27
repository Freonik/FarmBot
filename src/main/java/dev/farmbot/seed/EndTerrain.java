package dev.farmbot.seed;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;

/**
 * The vanilla End terrain generator for a seed (built from the code-defined vanilla registries, so it
 * matches an unmodified 26.4 server): the exact "lowest Y of the 5x5 box is at least 60" test of
 * EndCityStructure. Building it takes a moment; call off the render thread.
 */
public final class EndTerrain {
	private final long seed;
	private final NoiseBasedChunkGenerator generator;
	private final RandomState randomState;
	private final LevelHeightAccessor height = LevelHeightAccessor.create(0, 256);

	public EndTerrain(long seed) {
		this.seed = seed;
		HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();
		Holder<NoiseGeneratorSettings> settings = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.END);
		this.generator = new NoiseBasedChunkGenerator(TheEndBiomeSource.create(lookup.lookupOrThrow(Registries.BIOME)), settings);
		this.randomState = RandomState.createForGenerator(lookup.lookupOrThrow(Registries.NOISE), seed, generator, height);
	}

	/** First solid block height (WORLD_SURFACE_WG) at a column. */
	public int surface(int x, int z) {
		return generator.getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, height, randomState);
	}

	/** EndCityStructure's terrain test for a start chunk (rotation from the structure's own random). */
	public boolean cityFits(int chunkX, int chunkZ) {
		WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(0L));
		r.setLargeFeatureSeed(seed, chunkX, chunkZ);
		Rotation rot = Rotation.getRandom(r);
		int dx = 5, dz = 5;
		if (rot == Rotation.CLOCKWISE_90) {
			dx = -5;
		} else if (rot == Rotation.CLOCKWISE_180) {
			dx = -5;
			dz = -5;
		} else if (rot == Rotation.COUNTERCLOCKWISE_90) {
			dz = -5;
		}
		int x = chunkX * 16 + 7, z = chunkZ * 16 + 7;
		int low = Math.min(Math.min(surface(x, z), surface(x, z + dz)), Math.min(surface(x + dx, z), surface(x + dx, z + dz)));
		return low >= 60;
	}
}
