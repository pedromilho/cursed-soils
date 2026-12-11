package cursedsoils;

import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.ResourceType;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.world.chunk.ChunkColumn;
import com.hypixel.hytale.server.core.universe.world.chunk.heightmap.HeightmapColumn;
import com.hypixel.hytale.server.core.universe.world.chunk.heightmap.LegacyHeightmap;
import com.hypixel.hytale.server.core.universe.world.chunk.heightmap.TreeHeightmap;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.IChunkLoader;
import com.hypixel.hytale.server.core.universe.world.worldgen.IWorldGen;
import cursedsoils.SurfacePatchSystem.Footprint;
import cursedsoils.SurfacePatchSystem.Soil;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.joml.Vector3d;
import org.joml.Vector3i;

final class SavedSoilSurvey {
    private final ResourceType<ChunkStore, ZoneOneSites> zoneOneSites;
    private final ComponentType<ChunkStore, SurfacePatchSystem.CheckedChunk> checkedChunks;
    private final OriginalTerrain terrain;
    private final HytaleLogger logger;

    SavedSoilSurvey(ResourceType<ChunkStore, ZoneOneSites> zoneOneSites,
                    ComponentType<ChunkStore, SurfacePatchSystem.CheckedChunk> checkedChunks, OriginalTerrain terrain,
                    HytaleLogger logger) {
        this.zoneOneSites = zoneOneSites;
        this.checkedChunks = checkedChunks;
        this.terrain = terrain;
        this.logger = logger;
    }

    void start(ChunkStore chunks, NaturalSoilSites sites, Vector3d position) {
        if (sites.savedSurveyComplete || sites.surveying
                || (sites.retrySurveyAt != 0 && System.nanoTime() - sites.retrySurveyAt < 0)) {
            return;
        }
        IChunkLoader loader = chunks.getLoader();
        IWorldGen generator = chunks.getGenerator();
        if (loader == null || generator == null) {
            return;
        }
        var world = chunks.getWorld();
        var reservations = new HashMap<Long, Soil>();
        try {
            for (String reservation : chunks.getStore().getResource(zoneOneSites).reservations(world.getSavePath())) {
                int separator = reservation.lastIndexOf(':');
                if (separator >= 0) {
                    for (Soil soil : Soil.values()) {
                        if (soil.blockId.equals(reservation.substring(0, separator))) {
                            reservations.put(Long.parseLong(reservation.substring(separator + 1)), soil);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException error) {
            finish(sites, error);
            return;
        }

        sites.surveying = true;
        long seed = world.getWorldConfig().getSeed();
        var known = new LongOpenHashSet(sites.recordedColumns());
        double originX = position.x, originZ = position.z;
        CompletableFuture.supplyAsync(() -> {
            try {
                return loader.getIndexes().longStream().filter(index -> !known.contains(index))
                        .filter(index -> candidate(seed, index) != null)
                        .boxed().sorted(Comparator.comparingDouble(index -> distance(index, originX, originZ)))
                        .iterator();
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }).whenComplete((columns, failure) -> world.execute(() -> {
            if (failure == null) {
                next(chunks, sites, loader, generator, seed, reservations, columns, null);
            } else {
                finish(sites, failure);
            }
        }));
    }

    private void next(ChunkStore chunks, NaturalSoilSites sites, IChunkLoader loader, IWorldGen generator, long seed,
                      Map<Long, Soil> reservations, Iterator<Long> columns, Throwable previousFailure) {
        var world = chunks.getWorld();
        if (!world.isAlive()) {
            return;
        }
        if (!columns.hasNext()) {
            finish(sites, previousFailure);
            return;
        }
        long index = columns.next();
        var loadedColumn = chunks.getChunkReference(index);
        // A detached survey leaves the column unloaded. The context then reports its components as absent.
        var column = loadedColumn == null ? new Ref<>(chunks.getStore()) : loadedColumn;
        CompletableFuture.completedFuture(index).thenComposeAsync(ignored ->
                recover(loader, generator, seed, index, reservations.get(index), column))
                .whenComplete((footprint, failure) -> world.execute(() -> {
                    if (footprint != null) {
                        sites.recover(chunks, index, footprint.soil().blockId, footprint.blocks());
                    }
                    next(chunks, sites, loader, generator, seed, reservations, columns,
                            failure == null ? previousFailure : failure);
                }));
    }

    private CompletableFuture<Footprint> recover(IChunkLoader loader, IWorldGen generator, long seed, long index,
                                                 Soil reserved, Ref<ChunkStore> column) {
        int x = ChunkUtil.xOfChunkIndex(index), z = ChunkUtil.zOfChunkIndex(index);
        var candidate = candidate(seed, index);
        Soil expected = reserved == null ? candidate.soil() : reserved;
        return loader.loadHolder(x, z).thenCompose(saved -> {
            if (saved == null || (reserved == null && saved.getComponent(checkedChunks) == null)) {
                return CompletableFuture.completedFuture(null);
            }
            var savedSections = sectionsOf(saved);
            boolean cubic = loader instanceof IChunkLoader.Cubic;
            if (!cubic && !containsSoil(savedSections, expected)) {
                return CompletableFuture.completedFuture(null);
            }
            return rebuild(generator, (int) seed, x, z, candidate, reserved, column).thenCompose(footprint -> {
                if (footprint == null) {
                    return CompletableFuture.completedFuture(null);
                }
                if (cubic) {
                    return readSurfaceSections((IChunkLoader.Cubic) loader, x, z, footprint)
                            .thenApply(sections -> confirm(footprint, sections));
                }
                return CompletableFuture.completedFuture(confirm(footprint, savedSections));
            });
        });
    }

    private CompletableFuture<Footprint> rebuild(IWorldGen generator, int seed, int x, int z,
                                                 SurfacePatchSystem.Candidate candidate, Soil reserved,
                                                 Ref<ChunkStore> column) {
        int minY = 0, maxY = ChunkUtil.HEIGHT_MINUS_1;
        var heights = new HeightmapColumn(new LegacyHeightmap());
        if (generator instanceof IWorldGen.Cubic cubic) {
            int[] predicted = cubic.predictSurfaceTops(seed, x, z);
            if (predicted == null || predicted.length == 0) {
                return CompletableFuture.completedFuture(null);
            }
            var bounds = Arrays.stream(predicted).filter(top -> top != HeightmapColumn.NO_HEIGHT).summaryStatistics();
            if (bounds.getCount() == 0) {
                return CompletableFuture.completedFuture(null);
            }
            minY = bounds.getMin() - ChunkUtil.SIZE;
            maxY = bounds.getMax() + ChunkUtil.SIZE;
            heights.setHeightmap(new TreeHeightmap());
        }
        var area = new OriginalTerrain.Area(ChunkUtil.minBlock(x), minY, ChunkUtil.minBlock(z),
                ChunkUtil.maxBlock(x), maxY, ChunkUtil.maxBlock(z));
        return terrain.generate(generator, seed, x, z, area, column).thenApply(sections -> {
            for (int y = ChunkUtil.chunkCoordinate(area.minY()); y <= ChunkUtil.chunkCoordinate(area.maxY()); y++) {
                BlockSection blocks = blocksOf(sections.get(y));
                if (blocks != null) {
                    heights.onSectionGenerated(y, blocks);
                }
            }
            return SurfacePatchSystem.recoverFootprint(x, z, candidate, reserved, heights, sections);
        });
    }

    private static Map<Integer, Holder<ChunkStore>> sectionsOf(Holder<ChunkStore> saved) {
        var result = new HashMap<Integer, Holder<ChunkStore>>();
        var column = saved.getComponent(ChunkColumn.getComponentType());
        if (column != null && column.getSectionHolders() != null) {
            var sections = column.getSectionHolders();
            for (int y = 0; y < sections.length; y++) {
                result.put(y, sections[y]);
            }
        }
        return result;
    }

    private static CompletableFuture<Map<Integer, Holder<ChunkStore>>> readSurfaceSections(
            IChunkLoader.Cubic loader, int x, int z, Footprint footprint) {
        var pending = new HashMap<Integer, CompletableFuture<Holder<ChunkStore>>>();
        int[] blocks = footprint.blocks();
        for (int i = 1; i < blocks.length; i += 3) {
            for (int y = ChunkUtil.chunkCoordinate(blocks[i] - 1); y <= ChunkUtil.chunkCoordinate(blocks[i] + 1); y++) {
                pending.computeIfAbsent(y, section -> loader.loadSectionHolder(x, section, z));
            }
        }
        return CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new)).thenApply(ignored -> {
            var result = new HashMap<Integer, Holder<ChunkStore>>();
            pending.forEach((y, section) -> result.put(y, section.join()));
            return result;
        });
    }

    private static boolean containsSoil(Map<Integer, Holder<ChunkStore>> sections, Soil soil) {
        var ids = new HashSet<Integer>();
        for (var holder : sections.values()) {
            BlockSection blocks = blocksOf(holder);
            if (blocks != null) {
                blocks.forEachValue(ids::add);
            }
        }
        var types = BlockType.getAssetMap();
        return ids.stream().anyMatch(id -> NaturalSoilSites.isSoil(types.getAsset(id), soil.blockId));
    }

    private static Footprint confirm(Footprint footprint, Map<Integer, Holder<ChunkStore>> sections) {
        int[] blocks = footprint.blocks();
        int[] matched = new int[blocks.length];
        int count = 0;
        for (int i = 0; i < blocks.length; i += 3) {
            if (isSavedSoil(sections, footprint.soil(), blocks[i], blocks[i + 1], blocks[i + 2])) {
                System.arraycopy(blocks, i, matched, count, 3);
                count += 3;
            } else if (!footprint.reserved()) {
                // Outside Zone 1, old saves have no reservation. Require the original footprint.
                return null;
            }
        }
        // A converted area can cover the footprint by chance. Check its outline when ownership is unknown.
        if (!footprint.reserved() && hasExtraSoil(footprint, sections)) {
            return null;
        }
        return count == 0 ? null : new Footprint(footprint.soil(), Arrays.copyOf(matched, count), footprint.reserved());
    }

    private static boolean hasExtraSoil(Footprint footprint, Map<Integer, Holder<ChunkStore>> sections) {
        int[] blocks = footprint.blocks();
        var expected = new HashSet<Vector3i>();
        for (int i = 0; i < blocks.length; i += 3) {
            expected.add(new Vector3i(blocks[i], blocks[i + 1], blocks[i + 2]));
        }
        var neighbor = new Vector3i();
        for (Vector3i block : expected) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        neighbor.set(block.x + dx, block.y + dy, block.z + dz);
                        if (!expected.contains(neighbor)
                                && isSavedSoil(sections, footprint.soil(), neighbor.x, neighbor.y, neighbor.z)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean isSavedSoil(Map<Integer, Holder<ChunkStore>> sections, Soil soil, int x, int y, int z) {
        BlockSection section = blocksOf(sections.get(ChunkUtil.chunkCoordinate(y)));
        return section != null && NaturalSoilSites.isSoil(BlockType.getAssetMap().getAsset(section.get(x, y, z)), soil.blockId);
    }

    private static BlockSection blocksOf(Holder<ChunkStore> section) {
        return section == null ? null : section.getComponent(BlockSection.getComponentType());
    }

    private static SurfacePatchSystem.Candidate candidate(long seed, long index) {
        return SurfacePatchSystem.candidateFor(seed, ChunkUtil.xOfChunkIndex(index), ChunkUtil.zOfChunkIndex(index));
    }

    private static double distance(long index, double originX, double originZ) {
        double dx = ChunkUtil.minBlock(ChunkUtil.xOfChunkIndex(index)) + ChunkUtil.SIZE / 2.0 - originX;
        double dz = ChunkUtil.minBlock(ChunkUtil.zOfChunkIndex(index)) + ChunkUtil.SIZE / 2.0 - originZ;
        return dx * dx + dz * dz;
    }

    private void finish(NaturalSoilSites sites, Throwable error) {
        sites.surveying = false;
        sites.savedSurveyComplete = error == null;
        if (error != null) {
            sites.retrySurveyAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            logger.at(Level.WARNING).withCause(error).log("Could not finish checking saved soil sites");
        }
    }
}
