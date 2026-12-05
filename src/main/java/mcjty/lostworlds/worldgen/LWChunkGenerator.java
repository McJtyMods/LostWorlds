package mcjty.lostworlds.worldgen;

import com.google.common.base.Suppliers;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import mcjty.lostcities.varia.NoiseGeneratorPerlin;
import mcjty.lostworlds.LostWorlds;
import mcjty.lostcities.api.ILostWorldsChunkGenerator;
import mcjty.lostworlds.compat.LostCitiesCompat;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

public class LWChunkGenerator extends NoiseBasedChunkGenerator implements ILostWorldsChunkGenerator {

    public static final Identifier LOSTWORLDS_CHUNKGEN = Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lostworlds");
    public static final ResourceKey<NoiseGeneratorSettings> LOST_ISLANDS = ResourceKey.create(Registries.NOISE_SETTINGS, Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lost_islands"));
    public static final ResourceKey<NoiseGeneratorSettings> LOST_CAVES = ResourceKey.create(Registries.NOISE_SETTINGS, Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lost_caves"));
    public static final ResourceKey<NoiseGeneratorSettings> LOST_SPHERES = ResourceKey.create(Registries.NOISE_SETTINGS, Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lost_spheres"));
    public static final ResourceKey<NoiseGeneratorSettings> LOST_NORMAL = ResourceKey.create(Registries.NOISE_SETTINGS, Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lost_normal"));
    public static final ResourceKey<NoiseGeneratorSettings> LOST_ATLANTIS = ResourceKey.create(Registries.NOISE_SETTINGS, Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lost_atlantis"));
    public static final ResourceKey<NoiseGeneratorSettings> LOST_CAVESPHERES = ResourceKey.create(Registries.NOISE_SETTINGS, Identifier.fromNamespaceAndPath(LostWorlds.MODID, "lost_cavespheres"));
    public static final float GROUND_SCALE = 3.0f;

    private final LWSettings lwSettings;
    private final Holder<NoiseGeneratorSettings> sourceNoiseSettings;
    private final NoiseGeneratorPerlin groundNoise; // For the deep ground in the ocean
    private Level cachedLevel;

    public static final MapCodec<LWChunkGenerator> CODEC = RecordCodecBuilder.mapCodec((instance) -> instance.group(
                LWSettings.CODEC.fieldOf("lwsettings").forGetter(LWChunkGenerator::getLwSettings),
                BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource),
                NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(generator -> generator.sourceNoiseSettings))
            .apply(instance, instance.stable(LWChunkGenerator::new)));

    public LWChunkGenerator(LWSettings lwSettings, BiomeSource source, Holder<NoiseGeneratorSettings> settings) {
        super(source, withNoiseSeaLevel(settings, lwSettings.noiseSeaLevel()));
        this.lwSettings = lwSettings;
        this.sourceNoiseSettings = settings;
        RandomSource rand = new LegacyRandomSource(0L);
        this.groundNoise = new NoiseGeneratorPerlin(rand, 4);
    }

    private static Holder<NoiseGeneratorSettings> withNoiseSeaLevel(Holder<NoiseGeneratorSettings> settings, Integer seaLevel) {
        if (seaLevel == null) {
            return settings;
        }
        if (settings instanceof Holder.Reference<NoiseGeneratorSettings> reference) {
            return new SeaLevelNoiseSettings(reference, seaLevel);
        }
        return Holder.direct(copyNoiseSettings(settings.value(), seaLevel));
    }

    private static NoiseGeneratorSettings copyNoiseSettings(NoiseGeneratorSettings base, int seaLevel) {
        return new NoiseGeneratorSettings(base.noiseSettings(), base.defaultBlock(), base.defaultFluid(),
                base.noiseRouter(), base.surfaceRule(), base.spawnTarget(), seaLevel, base.disableMobGeneration(),
                base.isAquifersEnabled(), base.oreVeinsEnabled(), base.useLegacyRandomSource());
    }

    @Override
    public boolean stable(ResourceKey<NoiseGeneratorSettings> expectedPreset) {
        return lwSettings.noiseSeaLevel() == null && super.stable(expectedPreset);
    }

    public LWSettings getLwSettings() {
        return lwSettings;
    }

    @Override
    public ChunkAccess doFill(Blender blender, StructureManager structureManager, RandomState random, ChunkAccess chunkAccess, int minCellY, int cellCountY) {
        boolean customSea = lwSettings.hasCustomSea();
        double[] groundBuffer = customSea || lwSettings.type() == LostWorldType.CAVESPHERES
                ? sampleGroundNoise(chunkAccess.getPos())
                : null;

        if (lwSettings.type() == LostWorldType.SPHERES) {
            chunkAccess = doFillSpheres(blender, structureManager, random, chunkAccess, minCellY, cellCountY, groundBuffer);
        } else if (lwSettings.type() == LostWorldType.CAVESPHERES) {
            chunkAccess = doFillCaveSpheres(blender, structureManager, random, chunkAccess, minCellY, cellCountY, groundBuffer);
        } else {
            chunkAccess = super.doFill(blender, structureManager, random, chunkAccess, minCellY, cellCountY);
            if (customSea) {
                fillCustomSea(chunkAccess, groundBuffer);
            }
        }
        return chunkAccess;
    }

    private @NotNull ChunkAccess doFillCaveSpheres(Blender blender, StructureManager structureManager, RandomState random,
                                                ChunkAccess chunkAccess, int minCellY, int cellCountY, double[] groundBuffer) {
        chunkAccess = super.doFill(blender, structureManager, random, chunkAccess, minCellY, cellCountY);
        ChunkPos cp = chunkAccess.getPos();
        WorldGenRegion region = (WorldGenRegion) structureManager.level;
        cachedLevel = region.getLevel();
        LostCitiesCompat.LostCitiesContext context = LostCitiesCompat.getLostCitiesContext(region.getLevel());
        if (context == null) {
            return chunkAccess;
        }
        int minBuildHeight = chunkAccess.getMinY();
        int maxBuildHeight = (chunkAccess.getMaxY() + 1);
        int minSphereY = context.getMinSphereY(cp.getMinBlockX(), cp.getMinBlockZ());
        int maxSphereY = context.getMaxSphereY(cp.getMinBlockX(), cp.getMinBlockZ());
        BlockState defaultBlock = generatorSettings().value().defaultBlock();
        BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        int middleY = (minSphereY + maxSphereY) / 2;
        for (int x = 0; x < 16; ++x) {
            for (int z = 0; z < 16; ++z) {
                int height = getGroundLevel(groundBuffer, x, z) + middleY + 15;
                for (int y = Math.max(minBuildHeight, minSphereY); y <= Math.min(maxBuildHeight-1, maxSphereY); ++y) {
                    LevelChunkSection levelchunksection = chunkAccess.getSection(chunkAccess.getSectionIndex(y));
                    if (context.isInSphere(cp.getMinBlockX() + x, y, cp.getMinBlockZ() + z)) {
                        if (y < height) {
                            levelchunksection.setBlockState(x, y & 15, z, y < minBuildHeight + 2 ? bedrock : defaultBlock, false);
                        } else {
                            levelchunksection.setBlockState(x, y & 15, z, air, false);
                        }
                    }
                }
            }
        }
        return chunkAccess;
    }

    private ChunkAccess doFillSpheres(Blender blender, StructureManager structureManager, RandomState random,
                                     ChunkAccess chunkAccess, int minCellY, int cellCountY, double[] groundBuffer) {
        ChunkPos cp = chunkAccess.getPos();
        boolean customSea = lwSettings.hasCustomSea();
        WorldGenRegion region = (WorldGenRegion) structureManager.level;
        cachedLevel = region.getLevel();
        LostCitiesCompat.LostCitiesContext context = LostCitiesCompat.getLostCitiesContext(region.getLevel());
        // Only generate the chunk if we have Lost Cities and we are in a sphere
        if (context != null && context.isInSphereFullOrPartially(cp.getMinBlockX(), cp.getMinBlockZ())) {
            chunkAccess = super.doFill(blender, structureManager, random, chunkAccess, minCellY, cellCountY);
            int minBuildHeight = chunkAccess.getMinY();
            int maxBuildHeight = (chunkAccess.getMaxY() + 1);
            int minSphereY = context.getMinSphereY(cp.getMinBlockX(), cp.getMinBlockZ());
            int maxSphereY = context.getMaxSphereY(cp.getMinBlockX(), cp.getMinBlockZ());
            BlockState defaultBlock = generatorSettings().value().defaultBlock();
            BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState water;
            if (customSea) {
                water = Blocks.WATER.defaultBlockState();
            } else {
                water = air;
            }
            int level = lwSettings.seaLevel() == null ? -63 : lwSettings.seaLevel();
            for (int y = minBuildHeight; y < maxBuildHeight; ++y) {
                BlockState block = y <= level ? water : air;
                LevelChunkSection levelchunksection = chunkAccess.getSection(chunkAccess.getSectionIndex(y));
                if (y >= minSphereY && y <= maxSphereY) {
                    for (int x = 0; x < 16; ++x) {
                        for (int z = 0; z < 16; ++z) {
                            if (!context.isInSphere(cp.getMinBlockX() + x, y, cp.getMinBlockZ() + z)) {
                                if (customSea && y < getGroundLevel(groundBuffer, x, z)) {
                                    levelchunksection.setBlockState(x, y & 15, z, y < minBuildHeight + 2 ? bedrock : defaultBlock, false);
                                } else {
                                    levelchunksection.setBlockState(x, y & 15, z, block, false);
                                }
                            }
                        }
                    }
                } else {
                    for (int x = 0; x < 16; ++x) {
                        for (int z = 0; z < 16; ++z) {
                            if (customSea && y < getGroundLevel(groundBuffer, x, z)) {
                                levelchunksection.setBlockState(x, y & 15, z, y < minBuildHeight + 2 ? bedrock : defaultBlock, false);
                            } else {
                                levelchunksection.setBlockState(x, y & 15, z, block, false);
                            }
                        }
                    }
                }
            }
        } else {
            if (customSea) {
                fillCustomSea(chunkAccess, groundBuffer);
            }
        }
        return chunkAccess;
    }

    private double[] sampleGroundNoise(ChunkPos chunkPos) {
        return groundNoise.getRegion(null, chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(), 16, 16, 1.0 / 16.0, 1.0 / 16.0, 1.0D);
    }

    private int getGroundLevel(double[] groundBuffer, int x, int z) {
        double vr = -15 + groundBuffer[x + z * 16] / GROUND_SCALE;
        return (int) vr;
    }

    @Override
    public void applyCarvers(WorldGenRegion level, long seed, RandomState random, BiomeManager biomeManager, StructureManager structureManager, ChunkAccess chunk) {
        if (lwSettings.type() == LostWorldType.CAVES || lwSettings.type() == LostWorldType.NORMAL || lwSettings.type() == LostWorldType.ATLANTIS || lwSettings.type() == LostWorldType.CAVESPHERES) {
            super.applyCarvers(level, seed, random, biomeManager, structureManager, chunk);
        }  else if (lwSettings.type() == LostWorldType.SPHERES) {
            ChunkPos cp = chunk.getPos();
            WorldGenRegion region = (WorldGenRegion) structureManager.level;
            cachedLevel = region.getLevel();
            LostCitiesCompat.LostCitiesContext context = LostCitiesCompat.getLostCitiesContext(region.getLevel());
            // Only apply carvers if we have Lost Cities and we are in a sphere
            if (lwSettings.hasCustomSea()) {
                // We only do carvers if the chunk is fully in a sphere because otherwise we get weird caves in the water
                if (context != null && context.isInSphereFull(cp.getMinBlockX(), cp.getMinBlockZ())) {
                    super.applyCarvers(level, seed, random, biomeManager, structureManager, chunk);
                }
            } else {
                if (context != null && context.isInSphereFullOrPartially(cp.getMinBlockX(), cp.getMinBlockZ())) {
                    super.applyCarvers(level, seed, random, biomeManager, structureManager, chunk);
                }
            }
        }
    }

    private void fillCustomSea(ChunkAccess chunkAccess, double[] groundBuffer) {
        Heightmap oceanFloor = chunkAccess.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunkAccess.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);

        BlockState defaultBlock = generatorSettings().value().defaultBlock();
        BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        int minBuildHeight = chunkAccess.getMinY();
        int seaLevel = Math.min(lwSettings.seaLevel(), (chunkAccess.getMaxY() + 1) - 1);
        boolean islands = lwSettings.type() == LostWorldType.ISLANDS;
        int bedrockCeiling = islands ? Math.min(minBuildHeight + 2, seaLevel) : minBuildHeight + 2;
        int groundOffset = Math.min(0, seaLevel);

        for (int x = 0; x < 16; ++x) {
            for (int z = 0; z < 16; ++z) {
                int firstWaterY = getGroundLevel(groundBuffer, x, z);
                if (islands) {
                    // Lower the seabed with a negative sea level and leave room for water near the bottom.
                    firstWaterY = Mth.clamp(firstWaterY + groundOffset, bedrockCeiling, seaLevel);
                }
                for (int y = minBuildHeight; y <= seaLevel; ++y) {
                    LevelChunkSection section = chunkAccess.getSection(chunkAccess.getSectionIndex(y));
                    if (islands && section.getBlockState(x, y & 15, z) != air) {
                        continue;
                    }
                    BlockState block = water;
                    if (y < firstWaterY) {
                        block = y < bedrockCeiling ? bedrock : defaultBlock;
                    }
                    section.setBlockState(x, y & 15, z, block, false);
                    oceanFloor.update(x, y, z, block);
                    worldSurface.update(x, y, z, block);
                }
            }
        }
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
        if (lwSettings.type() == LostWorldType.SPHERES && cachedLevel != null) {
            LostCitiesCompat.LostCitiesContext context = LostCitiesCompat.getLostCitiesContext(cachedLevel);
            if (context != null && !context.isInSphereFullOrPartially(x, z)) {
                return level.getMinY();
            }
        }
        return super.getBaseHeight(x, z, type, level, random);
    }

    // We override buildSurface because there is some hardcoded badlands stuff that is done here and we don't want that
    @Override
    public void buildSurface(ChunkAccess chunkAccess, WorldGenerationContext wgContext, RandomState random, StructureManager structureManager, BiomeManager biomeManager, Blender blender, Set<Holder<Biome>> possibleBiomes) {
        if (lwSettings.type() == LostWorldType.SPHERES) {
            ChunkPos cp = chunkAccess.getPos();
            boolean customSea = lwSettings.hasCustomSea();
            double[] groundBuffer = customSea ? sampleGroundNoise(cp) : null;
            BlockState water;
            BlockState air = Blocks.AIR.defaultBlockState();
            if (customSea) {
                water = Blocks.WATER.defaultBlockState();
            } else {
                water = air;
            }
            BlockState defaultBlock = generatorSettings().value().defaultBlock();
            BlockState bedrock = Blocks.BEDROCK.defaultBlockState();

            WorldGenRegion region = (WorldGenRegion) structureManager.level;
            cachedLevel = region.getLevel();
            LostCitiesCompat.LostCitiesContext context = LostCitiesCompat.getLostCitiesContext(region.getLevel());
            // Only generate the chunk if we have Lost Cities and we are in a sphere
            if (context != null) {
                if (context.isInSphereFull(cp.getMinBlockX(), cp.getMinBlockZ())) {
                    // We are fully in the sphere. Just generate the chunk as normal
                    super.buildSurface(chunkAccess, wgContext, random, structureManager, biomeManager, blender, possibleBiomes);
                } else if (context.isInSphereFullOrPartially(cp.getMinBlockX(), cp.getMinBlockZ())) {
                    // We are partially in the sphere. Generate the chunk but remove blocks that are outside the sphere
                    super.buildSurface(chunkAccess, wgContext, random, structureManager, biomeManager, blender, possibleBiomes);
                    int minBuildHeight = chunkAccess.getMinY();
                    int maxBuildHeight = (chunkAccess.getMaxY() + 1);
                    int minSphereY = context.getMinSphereY(cp.getMinBlockX(), cp.getMinBlockZ());
                    int maxSphereY = context.getMaxSphereY(cp.getMinBlockX(), cp.getMinBlockZ());
                    int level = lwSettings.seaLevel() == null ? -63 : lwSettings.seaLevel();
                    for (int y = minBuildHeight; y < maxBuildHeight; ++y) {
                        BlockState block = y <= level ? water : air;
                        LevelChunkSection levelchunksection = chunkAccess.getSection(chunkAccess.getSectionIndex(y));
                        if (y >= minSphereY && y <= maxSphereY) {
                            for (int x = 0; x < 16; ++x) {
                                for (int z = 0; z < 16; ++z) {
                                    if (!context.isInSphere(cp.getMinBlockX() + x, y, cp.getMinBlockZ() + z)) {
                                        if (customSea && y < getGroundLevel(groundBuffer, x, z)) {
                                            levelchunksection.setBlockState(x, y & 15, z, y < minBuildHeight + 2 ? bedrock : defaultBlock, false);
                                        } else {
                                            levelchunksection.setBlockState(x, y & 15, z, block, false);
                                        }
                                    }
                                }
                            }
                        } else {
                            for (int x = 0; x < 16; ++x) {
                                for (int z = 0; z < 16; ++z) {
                                    if (customSea && y < getGroundLevel(groundBuffer, x, z)) {
                                        levelchunksection.setBlockState(x, y & 15, z, y < minBuildHeight + 2 ? bedrock : defaultBlock, false);
                                    } else {
                                        levelchunksection.setBlockState(x, y & 15, z, block, false);
                                    }
                                }
                            }
                        }
                    }
                }
                return;
            }
        }
        super.buildSurface(chunkAccess, wgContext, random, structureManager, biomeManager, blender, possibleBiomes);
    }

    @Override
    public void createStructures(RegistryAccess access, ChunkGeneratorStructureState structureState, StructureManager structureManager, ChunkAccess chunk, StructureTemplateManager templateManager, ResourceKey<Level> level) {
        if (structureManager.level instanceof ServerLevel serverLevel) {
            cachedLevel = serverLevel;
        } else if (structureManager.level instanceof WorldGenRegion region) {
            cachedLevel = region.getLevel();
        }
        ChunkPos cp = chunk.getPos();
        SectionPos sectionpos = SectionPos.bottomOf(chunk);
        RandomState randomstate = structureState.randomState();
        structureState.possibleStructureSets().forEach((set) -> {
            StructurePlacement structureplacement = set.value().placement();
            List<StructureSet.StructureSelectionEntry> list = set.value().structures();
            ResourceKey<StructureSet> key = set.unwrapKey().get();
            if (lwSettings.type().blocksStructure(key)) {
                return;
            }

            for (StructureSet.StructureSelectionEntry entry : list) {
                StructureStart structurestart = structureManager.getStartForStructure(sectionpos, entry.structure().value(), chunk);
                if (structurestart != null && structurestart.isValid()) {
                    return;
                }
            }

            if (structureplacement.isStructureChunk(structureState, cp.x(), cp.z())) {
                if (list.size() == 1) {
                    this.tryGenerateStructure(list.get(0), structureManager, access, randomstate, templateManager, structureState.getLevelSeed(), chunk, cp, sectionpos, level);
                } else {
                    List<StructureSet.StructureSelectionEntry> listCopy = new ArrayList<>(list);
                    WorldgenRandom worldgenrandom = new WorldgenRandom(new LegacyRandomSource(0L));
                    worldgenrandom.setLargeFeatureSeed(structureState.getLevelSeed(), cp.x(), cp.z());
                    int totalweight = 0;
                    for (StructureSet.StructureSelectionEntry entry : listCopy) {
                        totalweight += entry.weight();
                    }

                    while (!listCopy.isEmpty()) {
                        int w = worldgenrandom.nextInt(totalweight);
                        int selected = 0;

                        for (StructureSet.StructureSelectionEntry entry : listCopy) {
                            w -= entry.weight();
                            if (w < 0) {
                                break;
                            }
                            ++selected;
                        }

                        StructureSet.StructureSelectionEntry entry = listCopy.get(selected);
                        if (this.tryGenerateStructure(entry, structureManager, access, randomstate, templateManager, structureState.getLevelSeed(), chunk, cp, sectionpos, level)) {
                            return;
                        }

                        listCopy.remove(selected);
                        totalweight -= entry.weight();
                    }

                }
            }
        });
    }

    private boolean tryGenerateStructure(StructureSet.StructureSelectionEntry entry, StructureManager structureManager, RegistryAccess registryAccess, RandomState rnd, StructureTemplateManager templateManager, long seed, ChunkAccess chunk, ChunkPos cp, SectionPos sp, ResourceKey<Level> level) {
        Structure structure = entry.structure().value();
        StructureStart start = structureManager.getStartForStructure(sp, structure, chunk);
        int references = start != null ? start.getReferences() : 0;
        StructureStart structurestart = structure.generate(entry.structure(), level, registryAccess, this, this.biomeSource, rnd, templateManager, seed, cp, references, chunk, structure.biomes()::contains);
        if (structurestart.isValid()) {
            structureManager.setStartForStructure(sp, structure, structurestart, chunk);
            return true;
        } else {
            return false;
        }
    }

    @Override
    public int getSeaLevel() {
        if (lwSettings.hasCustomSea()) {
            return lwSettings.seaLevel();
        }
        return super.getSeaLevel();
    }

    @Override
    public Integer getOuterSeaLevel() {
        return lwSettings.seaLevel();
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    /**
     * Named noise settings may still be unbound while the datapack's preset is decoded.
     * The generator reads the derived value after registries have finished loading.
     */
    private static final class SeaLevelNoiseSettings extends Holder.Reference<NoiseGeneratorSettings> {

        private static final HolderOwner<NoiseGeneratorSettings> OWNER = new HolderOwner<>() {};

        private final Holder.Reference<NoiseGeneratorSettings> source;
        private final Supplier<NoiseGeneratorSettings> effective;

        private SeaLevelNoiseSettings(Holder.Reference<NoiseGeneratorSettings> source, int seaLevel) {
            super(Type.STAND_ALONE, OWNER, source.key(), null);
            this.source = source;
            this.effective = Suppliers.memoize(() -> copyNoiseSettings(source.value(), seaLevel));
        }

        @Override
        public NoiseGeneratorSettings value() {
            return effective.get();
        }

        @Override
        public boolean isBound() {
            return source.isBound();
        }

        @Override
        public boolean is(TagKey<NoiseGeneratorSettings> tag) {
            return source.is(tag);
        }

        @Override
        public Stream<TagKey<NoiseGeneratorSettings>> tags() {
            return source.tags();
        }

        @Override
        public boolean areComponentsBound() {
            return source.areComponentsBound();
        }

        @Override
        public DataComponentMap components() {
            return source.components();
        }
    }
}
