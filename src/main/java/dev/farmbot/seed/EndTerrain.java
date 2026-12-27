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
		return lowestY(chunkX, chunkZ) >= 60;
	}

	/** The structure's random right after its rotation was drawn (what EndCityPieces continues with). */
	WorldgenRandom cityRandom(int chunkX, int chunkZ) {
		WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(0L));
		r.setLargeFeatureSeed(seed, chunkX, chunkZ);
		return r;
	}

	/** Lowest corner height of the city's 5x5 box (the city is built at this Y). */
	public int lowestY(int chunkX, int chunkZ) {
		WorldgenRandom r = cityRandom(chunkX, chunkZ);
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
		return Math.min(Math.min(surface(x, z), surface(x, z + dz)), Math.min(surface(x + dx, z), surface(x + dx, z + dz)));
	}

	private net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates;

	/** Runs the vanilla EndCityPieces generator for the city (templates from the vanilla data pack): true if it has a ship. */
	public synchronized boolean hasShip(int chunkX, int chunkZ, int lowestY) throws java.io.IOException {
		if (templates == null) {
			java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("farmbot-endcity");
			var access = net.minecraft.world.level.storage.LevelStorageSource.createDefault(tmp).createAccess("t");
			var rm = net.minecraft.server.packs.repository.ServerPacksSource.createVanillaPackSource().asResourceManager();
			templates = new net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager(rm, access,
					net.minecraft.util.datafix.DataFixers.getDataFixer(), net.minecraft.core.registries.BuiltInRegistries.BLOCK);
		}
		var ship = templates.getOrEmpty(net.minecraft.resources.Identifier.withDefaultNamespace("end_city/ship"));
		if (ship.getSize().getX() == 0) {
			throw new java.io.IOException("end city templates not found in the vanilla data pack");
		}
		WorldgenRandom r = cityRandom(chunkX, chunkZ);
		Rotation rot = Rotation.getRandom(r);
		java.util.List<net.minecraft.world.level.levelgen.structure.StructurePiece> pieces = new java.util.ArrayList<>();
		net.minecraft.world.level.levelgen.structure.structures.EndCityPieces.startHouseTower(templates,
				new net.minecraft.core.BlockPos(chunkX * 16 + 7, lowestY, chunkZ * 16 + 7), rot, pieces, r);
		for (var p : pieces) {
			if (p instanceof net.minecraft.world.level.levelgen.structure.TemplateStructurePiece tp && tp.template() == ship) {
				return true;
			}
		}
		return false;
	}
}
