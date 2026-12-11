package cursedsoils;

import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.component.Resource;
import com.hypixel.hytale.component.ResourceType;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.DrawType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.environment.config.Environment;
import com.hypixel.hytale.server.core.universe.world.SetBlockSettings;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.ChunkFlag;
import com.hypixel.hytale.server.core.universe.world.chunk.WorldChunk;
import com.hypixel.hytale.server.core.universe.world.chunk.heightmap.HeightmapColumn;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.EnvironmentSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.worldgen.IWorldGen;
import com.hypixel.hytale.server.core.util.FillerBlockUtil;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.IntFunction;
import java.util.logging.Level;

final class SurfacePatchSystem extends RefSystem<ChunkStore> {
    private static final int SECTOR_CHUNKS = 8;
    private static final int MIN_BLOCKS = 10;
    private static final int PATCH_RADIUS = 5;
    private static final int CENTER_ATTEMPTS = 12;
    private static final int UPDATE_FLAGS = SetBlockSettings.PERFORM_BLOCK_UPDATE | SetBlockSettings.NO_SEND_PARTICLES;
    private static final int[][] FACE_STEPS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIAGONAL_STEPS = {{1, 1}, {-1, 1}, {1, -1}, {-1, -1}};

    enum Soil {
        CURSED("CursedSoils_Cursed", 25),
        HOLY("CursedSoils_Holy", 20);

        final String blockId;
        final int maximumSize;

        Soil(String blockId, int maximumSize) {
            this.blockId = blockId;
            this.maximumSize = maximumSize;
        }

        Soil other() {
            return this == CURSED ? HOLY : CURSED;
        }
    }

    record Candidate(Soil soil, boolean enabledOutsideZoneOne, long seed) {}

    private record Surface(int x, int y, int z, int zone, int blockId, int rotation, Ref<ChunkStore> section) {}

    private record Patch(Soil soil, List<Surface> blocks) {}

    record Footprint(Soil soil, int[] blocks, boolean reserved) {}

    private record TerrainSection(Ref<ChunkStore> ref, BlockSection blocks,
                                  FluidSection fluids, EnvironmentSection environments) {}

    private record SurfaceTerrain(HeightmapColumn heights, IntFunction<TerrainSection> sections) {}

    private record RetrofitRequest(Ref<ChunkStore> column, Candidate candidate) {}

    static final class CheckedChunk implements Component<ChunkStore> {
        static final BuilderCodec<CheckedChunk> CODEC = BuilderCodec.builder(CheckedChunk.class, CheckedChunk::new).build();

        @Override
        public CheckedChunk clone() {
            return new CheckedChunk();
        }
    }

    static final class RetrofitQueue implements Resource<ChunkStore> {
        private final ArrayDeque<RetrofitRequest> waiting = new ArrayDeque<>();
        private boolean comparing;

        @Override
        public RetrofitQueue clone() {
            return new RetrofitQueue();
        }
    }

    private final ResourceType<ChunkStore, ZoneOneSites> zoneOneSites;
    private final ComponentType<ChunkStore, CheckedChunk> checkedChunks;
    private final ResourceType<ChunkStore, RetrofitQueue> retrofits;
    private final ResourceType<ChunkStore, NaturalSoilSites> naturalSites;
    private final OriginalTerrain terrain;
    private final HytaleLogger logger;

    SurfacePatchSystem(ResourceType<ChunkStore, ZoneOneSites> zoneOneSites,
                       ComponentType<ChunkStore, CheckedChunk> checkedChunks,
                       ResourceType<ChunkStore, RetrofitQueue> retrofits,
                       ResourceType<ChunkStore, NaturalSoilSites> naturalSites, OriginalTerrain terrain,
                       HytaleLogger logger) {
        this.zoneOneSites = zoneOneSites;
        this.checkedChunks = checkedChunks;
        this.retrofits = retrofits;
        this.naturalSites = naturalSites;
        this.terrain = terrain;
        this.logger = logger;
    }

    @Override
    public Query<ChunkStore> getQuery() {
        return WorldChunk.getComponentType();
    }

    @Override
    public void onEntityAdded(Ref<ChunkStore> ref, AddReason reason, Store<ChunkStore> store,
                              CommandBuffer<ChunkStore> commands) {
        WorldChunk chunk = store.getComponent(ref, WorldChunk.getComponentType());
        World world = store.getExternalData().getWorld();
        Candidate candidate = candidateFor(world.getWorldConfig().getSeed(), chunk.getX(), chunk.getZ());
        if (candidate != null && store.getComponent(ref, checkedChunks) == null) {
            boolean fresh = chunk.is(ChunkFlag.NEWLY_GENERATED);
            // The column is added before its sections. Wait for the load task to finish.
            world.execute(() -> onChunkReady(world, ref, candidate, fresh));
        }
    }

    @Override
    public void onEntityRemove(Ref<ChunkStore> ref, RemoveReason reason, Store<ChunkStore> store,
                               CommandBuffer<ChunkStore> commands) {}

    static Candidate candidateFor(long worldSeed, int chunkX, int chunkZ) {
        long sectorX = Math.floorDiv(chunkX, SECTOR_CHUNKS);
        long sectorZ = Math.floorDiv(chunkZ, SECTOR_CHUNKS);
        long sectorSeed = worldSeed ^ (sectorX * 0x9E3779B97F4A7C15L) ^ (sectorZ * 0xC2B2AE3D27D4EB4FL);
        var random = new SplittableRandom(sectorSeed);
        // Keep rival sector centers in the middle, even when a candidate is near a biome boundary.
        int offsetX = random.nextInt(2, 6);
        int offsetZ = random.nextInt(2, 6);
        if (Math.floorMod(chunkX, SECTOR_CHUNKS) != offsetX || Math.floorMod(chunkZ, SECTOR_CHUNKS) != offsetZ) {
            return null;
        }
        Soil soil = random.nextBoolean() ? Soil.CURSED : Soil.HOLY;
        return new Candidate(soil, random.nextBoolean(), random.nextLong());
    }

    private void onChunkReady(World world, Ref<ChunkStore> ref, Candidate candidate, boolean fresh) {
        if (!ref.isValid()) {
            return;
        }
        Store<ChunkStore> store = ref.getStore();
        if (store.getComponent(ref, checkedChunks) != null) {
            return;
        }
        if (fresh) {
            WorldChunk chunk = store.getComponent(ref, WorldChunk.getComponentType());
            HeightmapColumn heights = store.getComponent(ref, HeightmapColumn.getComponentType());
            if (heights != null) {
                apply(world, ref, chunk, findPatch(store, chunk, heights, candidate));
            }
        } else {
            RetrofitQueue queue = store.getResource(retrofits);
            queue.waiting.addLast(new RetrofitRequest(ref, candidate));
            compareNext(world, queue);
        }
    }

    private void compareNext(World world, RetrofitQueue queue) {
        // Keep just one detached generation request in flight per world.
        while (!queue.comparing && !queue.waiting.isEmpty()) {
            RetrofitRequest request = queue.waiting.removeFirst();
            Ref<ChunkStore> ref = request.column();
            if (!ref.isValid()) {
                continue;
            }
            var store = ref.getStore();
            var chunk = store.getComponent(ref, WorldChunk.getComponentType());
            var heights = store.getComponent(ref, HeightmapColumn.getComponentType());
            IWorldGen generator = store.getExternalData().getGenerator();
            if (heights == null || generator == null || store.getComponent(ref, checkedChunks) != null) {
                continue;
            }

            try {
                if (store.getResource(zoneOneSites).recorded(world.getSavePath(), chunk.getIndex())) {
                    markChecked(ref, chunk);
                    continue;
                }
                Patch patch = findPatch(store, chunk, heights, request.candidate());
                if (patch == null) {
                    markChecked(ref, chunk);
                    continue;
                }
                OriginalTerrain.Area area = comparisonArea(patch.blocks(), generator instanceof IWorldGen.Cubic);
                var original = terrain.generate(generator, (int) world.getWorldConfig().getSeed(),
                        chunk.getX(), chunk.getZ(), area, ref);
                queue.comparing = true;
                original.whenComplete((sections, failure) -> {
                    if (world.isAlive()) {
                        world.execute(() -> {
                            try {
                                if (ref.isValid()) {
                                    if (failure != null) {
                                        logger.at(Level.FINE).withCause(failure)
                                                .log("Original terrain unavailable for chunk %d, %d", chunk.getX(), chunk.getZ());
                                        markChecked(ref, chunk);
                                    } else if (OriginalTerrain.matches(store.getExternalData(), area, sections)
                                            && patch.blocks().stream().allMatch(block -> block.section().isValid())) {
                                        apply(world, ref, chunk, patch);
                                    } else {
                                        markChecked(ref, chunk);
                                    }
                                }
                            } finally {
                                queue.comparing = false;
                                compareNext(world, queue);
                            }
                        });
                    }
                });
            } catch (IOException | RuntimeException error) {
                logger.at(Level.WARNING).withCause(error)
                        .log("Could not check saved surface in chunk %d, %d", chunk.getX(), chunk.getZ());
            }
        }
    }

    private static Patch findPatch(Store<ChunkStore> store, WorldChunk chunk, HeightmapColumn heights, Candidate candidate) {
        var terrain = new SurfaceTerrain(heights, y -> {
            Ref<ChunkStore> ref = store.getExternalData().getChunkSectionReference(chunk.getX(), y, chunk.getZ());
            return ref == null || !ref.isValid() ? null : new TerrainSection(ref,
                    store.getComponent(ref, BlockSection.getComponentType()),
                    store.getComponent(ref, FluidSection.getComponentType()),
                    store.getComponent(ref, EnvironmentSection.getComponentType()));
        });
        return findPatch(chunk.getX(), chunk.getZ(), terrain, candidate);
    }

    static Footprint recoverFootprint(int chunkX, int chunkZ, Candidate candidate, Soil reserved,
                                      HeightmapColumn heights, Map<Integer, Holder<ChunkStore>> sections) {
        BlockSection air = new BlockSection();
        var terrain = new SurfaceTerrain(heights, y -> {
            var holder = sections.get(y);
            if (holder == null) {
                return null;
            }
            var blocks = holder.getComponent(BlockSection.getComponentType());
            return new TerrainSection(null, blocks == null ? air : blocks,
                    holder.getComponent(FluidSection.getComponentType()),
                    holder.getComponent(EnvironmentSection.getComponentType()));
        });
        Patch patch = findPatch(chunkX, chunkZ, terrain, candidate);
        if (patch == null || (patch.blocks().getFirst().zone() == 1 && reserved == null)) {
            return null;
        }
        Soil soil = reserved == null ? patch.soil() : reserved;
        int count = Math.min(patch.blocks().size(), soil.maximumSize);
        return new Footprint(soil, positionsOf(patch.blocks().subList(0, count)), reserved != null);
    }

    private static Patch findPatch(int chunkX, int chunkZ, SurfaceTerrain terrain, Candidate candidate) {
        var random = new SplittableRandom(candidate.seed());
        int baseX = ChunkUtil.minBlock(chunkX);
        int baseZ = ChunkUtil.minBlock(chunkZ);
        for (int attempt = 0; attempt < CENTER_ATTEMPTS; attempt++) {
            int x = baseX + random.nextInt(PATCH_RADIUS + 1, ChunkUtil.SIZE - PATCH_RADIUS - 1);
            int z = baseZ + random.nextInt(PATCH_RADIUS + 1, ChunkUtil.SIZE - PATCH_RADIUS - 1);
            Surface center = surfaceAt(terrain, x, z);
            if (center == null || (center.zone() != 1 && !candidate.enabledOutsideZoneOne())) {
                continue;
            }

            Soil preferred = candidate.soil();
            int targetSize = random.nextInt(MIN_BLOCKS, preferred.maximumSize + 1);
            List<Surface> patch = growPatch(terrain, center, targetSize, random);
            if (patch.size() >= MIN_BLOCKS) {
                return new Patch(preferred, patch);
            }
        }
        return null;
    }

    private void apply(World world, Ref<ChunkStore> ref, WorldChunk chunk, Patch patch) {
        try {
            if (patch != null) {
                var store = ref.getStore();
                Soil preferred = patch.soil();
                Soil chosen = patch.blocks().getFirst().zone() == 1
                        ? reserveZoneOne(world, store, chunk, preferred) : preferred;
                if (chosen != null) {
                    int count = Math.min(patch.blocks().size(), chosen.maximumSize);
                    List<Surface> blocks = patch.blocks().subList(0, count);
                    placePatch(store.getExternalData(), blocks, chosen);
                    store.getResource(naturalSites).record(chosen.blockId, positionsOf(blocks));
                }
            }
            markChecked(ref, chunk);
        } catch (IOException | RuntimeException error) {
            logger.at(Level.WARNING).withCause(error).log("Could not generate a soil patch in chunk %d, %d",
                    chunk.getX(), chunk.getZ());
        }
    }

    private static int[] positionsOf(List<Surface> blocks) {
        int[] positions = new int[blocks.size() * 3];
        for (int i = 0; i < blocks.size(); i++) {
            Surface block = blocks.get(i);
            positions[3 * i] = block.x();
            positions[3 * i + 1] = block.y();
            positions[3 * i + 2] = block.z();
        }
        return positions;
    }

    private void markChecked(Ref<ChunkStore> ref, WorldChunk chunk) {
        ref.getStore().putComponent(ref, checkedChunks, new CheckedChunk());
        chunk.markNeedsSaving();
    }

    private static OriginalTerrain.Area comparisonArea(List<Surface> blocks, boolean cubic) {
        Surface first = blocks.getFirst();
        int minX = first.x(), maxX = first.x(), minY = first.y(), maxY = first.y(), minZ = first.z(), maxZ = first.z();
        for (Surface block : blocks) {
            minX = Math.min(minX, block.x());
            maxX = Math.max(maxX, block.x());
            minY = Math.min(minY, block.y());
            maxY = Math.max(maxY, block.y());
            minZ = Math.min(minZ, block.z());
            maxZ = Math.max(maxZ, block.z());
        }
        int bottom = cubic ? minY - 2 : Math.max(0, minY - 2);
        int top = cubic ? maxY + 3 : Math.min(ChunkUtil.HEIGHT_MINUS_1, maxY + 3);
        return new OriginalTerrain.Area(minX - 1, bottom, minZ - 1, maxX + 1, top, maxZ + 1);
    }

    private Soil reserveZoneOne(World world, Store<ChunkStore> store, WorldChunk chunk, Soil preferred) throws IOException {
        ZoneOneSites sites = store.getResource(zoneOneSites);
        if (sites.reserve(world.getSavePath(), preferred.blockId, chunk.getIndex())) {
            return preferred;
        }
        Soil other = preferred.other();
        return sites.reserve(world.getSavePath(), other.blockId, chunk.getIndex()) ? other : null;
    }

    private static List<Surface> growPatch(SurfaceTerrain terrain, Surface center, int targetSize, SplittableRandom random) {
        var patch = new ArrayList<Surface>(targetSize);
        var frontier = new ArrayList<Surface>();
        var visited = new HashSet<Long>();
        visited.add(ChunkUtil.indexChunk(center.x(), center.z()));
        frontier.add(center);
        while (!frontier.isEmpty() && patch.size() < targetSize) {
            Surface next = frontier.remove(random.nextInt(frontier.size()));
            patch.add(next);
            for (int[] step : FACE_STEPS) {
                Surface neighbor = visit(terrain, center, next.x() + step[0], next.z() + step[1], visited, 0);
                if (neighbor != null) {
                    frontier.add(neighbor);
                }
            }
        }
        if (patch.size() >= MIN_BLOCKS && patch.size() < targetSize) {
            // Only extend the existing core. A diagonal tip never seeds its own branch.
            var tips = new ArrayList<Surface>();
            var tipPositions = new HashSet<Long>();
            patch.forEach(block -> tipPositions.add(ChunkUtil.indexChunk(block.x(), block.z())));
            for (Surface block : patch) {
                for (int[] step : DIAGONAL_STEPS) {
                    Surface tip = visit(terrain, center, block.x() + step[0], block.z() + step[1], tipPositions, 1);
                    if (tip != null) {
                        tips.add(tip);
                    }
                }
            }
            int additions = Math.min(2, targetSize - patch.size());
            for (int i = 0; i < additions && !tips.isEmpty(); i++) {
                patch.add(tips.remove(random.nextInt(tips.size())));
            }
        }
        return patch;
    }

    private static Surface visit(SurfaceTerrain terrain, Surface center,
                                 int x, int z, Set<Long> visited, int heightTolerance) {
        if (Math.abs(x - center.x()) > PATCH_RADIUS || Math.abs(z - center.z()) > PATCH_RADIUS
                || !visited.add(ChunkUtil.indexChunk(x, z))) {
            return null;
        }
        Surface surface = surfaceAt(terrain, x, z);
        return surface != null && surface.zone() == center.zone() && Math.abs(surface.y() - center.y()) <= heightTolerance
                ? surface : null;
    }

    private static Surface surfaceAt(SurfaceTerrain terrain, int x, int z) {
        int y = terrain.heights().getCollisionHeight(x & ChunkUtil.SIZE_MASK, z & ChunkUtil.SIZE_MASK);
        if (y == HeightmapColumn.NO_HEIGHT) {
            return null;
        }
        TerrainSection ground = terrain.sections().apply(ChunkUtil.chunkCoordinate(y));
        if (ground == null || ground.blocks() == null) {
            return null;
        }
        var types = BlockType.getAssetMap();
        if (SoilVegetation.isGroundCover(types.getAsset(ground.blocks().get(x, y, z)))) {
            // Some shrubs count toward the collision height. Step below the root, including tall fillers.
            int filler = ground.blocks().getFiller(x, y, z);
            if (FillerBlockUtil.unpackX(filler) != 0 || FillerBlockUtil.unpackZ(filler) != 0) {
                return null;
            }
            y -= FillerBlockUtil.unpackY(filler) + 1;
            ground = terrain.sections().apply(ChunkUtil.chunkCoordinate(y));
            if (ground == null || ground.blocks() == null) {
                return null;
            }
        }
        TerrainSection above = terrain.sections().apply(ChunkUtil.chunkCoordinate(y + 1));
        if (above == null || above.blocks() == null
                || containsFluid(ground, x, y, z) || containsFluid(above, x, y + 1, z)) {
            return null;
        }
        if (above.blocks().get(x, y + 1, z) != BlockType.EMPTY_ID
                && SoilVegetation.rootedCover(above.blocks(), x, y + 1, z) == null) {
            return null;
        }
        int blockId = ground.blocks().get(x, y, z);
        BlockType type = types.getAsset(blockId);
        if (!isNaturalSoil(type)) {
            return null;
        }
        EnvironmentSection environments = above.environments();
        int zone = environments == null ? -1 : zoneOf(environments.get(x, y + 1, z));
        if (zone < 0) {
            EnvironmentSection groundEnvironments = ground.environments();
            zone = groundEnvironments == null ? -1 : zoneOf(groundEnvironments.get(x, y, z));
        }
        return zone < 0 ? null : new Surface(x, y, z, zone, blockId, ground.blocks().getRotationIndex(x, y, z), ground.ref());
    }

    private static boolean containsFluid(TerrainSection section, int x, int y, int z) {
        FluidSection fluids = section.fluids();
        return fluids != null && fluids.getFluidId(x, y, z) != 0;
    }

    private static boolean isNaturalSoil(BlockType block) {
        if (block == null || block.getMaterial() != BlockMaterial.Solid || block.getDrawType() != DrawType.Cube) {
            return false;
        }
        String id = block.getId();
        return id.startsWith("Soil_Grass") || id.startsWith("Soil_Dirt") || id.startsWith("Soil_Sand")
                || id.startsWith("Soil_Gravel") || id.startsWith("Soil_Snow");
    }

    private static int zoneOf(int environmentId) {
        Environment environment = Environment.getAssetMap().getAsset(environmentId);
        if (environment == null) {
            return -1;
        }
        String id = environment.getId();
        for (int zone = 0; zone <= 4; zone++) {
            String name = "Zone" + zone;
            if (id.equals("Env_" + name) || id.startsWith("Env_" + name + "_") || id.startsWith(name + "_")) {
                return zone;
            }
        }
        return -1;
    }

    private static void placePatch(ChunkStore chunks, List<Surface> patch, Soil soil) {
        var types = BlockType.getAssetMap();
        BlockType replacement = types.getAsset(soil.blockId);
        int replacementId = types.getIndex(soil.blockId);
        int written = 0;
        try {
            for (Surface block : patch) {
                if (!BlockOperations.setBlock(chunks, block.section(), block.x(), block.y(), block.z(),
                        replacementId, replacement, 0, 0, UPDATE_FLAGS)) {
                    throw new IllegalStateException("Unable to place a block of " + soil.blockId);
                }
                written++;
            }
        } catch (RuntimeException error) {
            for (Surface block : patch.subList(0, written).reversed()) {
                BlockOperations.setBlock(chunks, block.section(), block.x(), block.y(), block.z(),
                        block.blockId(), types.getAsset(block.blockId()), block.rotation(), 0, UPDATE_FLAGS);
            }
            throw error;
        }
        for (Surface block : patch) {
            SoilVegetation.clearAbove(chunks, block.x(), block.y(), block.z(), false);
        }
        for (Surface block : patch) {
            SoilVisuals.refresh(chunks, block.x(), block.y(), block.z());
        }
    }
}
