package cursedsoils;

import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.RemoveReason;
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
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.logging.Level;

final class SurfacePatchSystem extends RefSystem<ChunkStore> {
    private static final int SECTOR_CHUNKS = 8;
    private static final int MIN_BLOCKS = 10;
    private static final int PATCH_RADIUS = 5;
    private static final int CENTER_ATTEMPTS = 12;
    private static final int UPDATE_FLAGS = SetBlockSettings.PERFORM_BLOCK_UPDATE | SetBlockSettings.NO_SEND_PARTICLES;
    private static final int[][] FACE_STEPS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIAGONAL_STEPS = {{1, 1}, {-1, 1}, {1, -1}, {-1, -1}};

    private enum Soil {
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

    private record Candidate(Soil soil, boolean enabledOutsideZoneOne, long seed) {}

    private record Surface(int x, int y, int z, int zone, int blockId, int rotation, Ref<ChunkStore> section) {}

    private final ResourceType<ChunkStore, ZoneOneSites> zoneOneSites;
    private final HytaleLogger logger;

    SurfacePatchSystem(ResourceType<ChunkStore, ZoneOneSites> zoneOneSites, HytaleLogger logger) {
        this.zoneOneSites = zoneOneSites;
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
        if (!chunk.is(ChunkFlag.NEWLY_GENERATED)) {
            return;
        }
        World world = store.getExternalData().getWorld();
        Candidate candidate = candidateFor(world.getWorldConfig().getSeed(), chunk.getX(), chunk.getZ());
        if (candidate != null) {
            // The column is added before its sections. Wait for the load task to finish.
            world.execute(() -> generate(world, ref, chunk, candidate));
        }
    }

    @Override
    public void onEntityRemove(Ref<ChunkStore> ref, RemoveReason reason, Store<ChunkStore> store,
                               CommandBuffer<ChunkStore> commands) {}

    private static Candidate candidateFor(long worldSeed, int chunkX, int chunkZ) {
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

    private void generate(World world, Ref<ChunkStore> ref, WorldChunk chunk, Candidate candidate) {
        if (!ref.isValid()) {
            return;
        }
        Store<ChunkStore> store = ref.getStore();
        HeightmapColumn heights = store.getComponent(ref, HeightmapColumn.getComponentType());
        if (heights == null) {
            return;
        }
        var random = new SplittableRandom(candidate.seed());
        int baseX = ChunkUtil.minBlock(chunk.getX());
        int baseZ = ChunkUtil.minBlock(chunk.getZ());
        for (int attempt = 0; attempt < CENTER_ATTEMPTS; attempt++) {
            int x = baseX + random.nextInt(PATCH_RADIUS + 1, ChunkUtil.SIZE - PATCH_RADIUS - 1);
            int z = baseZ + random.nextInt(PATCH_RADIUS + 1, ChunkUtil.SIZE - PATCH_RADIUS - 1);
            Surface center = surfaceAt(store, heights, x, z);
            if (center == null || (center.zone() != 1 && !candidate.enabledOutsideZoneOne())) {
                continue;
            }

            Soil preferred = candidate.soil();
            int targetSize = random.nextInt(MIN_BLOCKS, preferred.maximumSize + 1);
            List<Surface> patch = growPatch(store, heights, center, targetSize, random);
            if (patch.size() < MIN_BLOCKS) {
                continue;
            }
            try {
                Soil chosen = center.zone() == 1 ? reserveZoneOne(world, store, chunk, preferred) : preferred;
                if (chosen != null) {
                    placePatch(store.getExternalData(), patch.subList(0, Math.min(patch.size(), chosen.maximumSize)), chosen);
                }
            } catch (IOException | RuntimeException error) {
                logger.at(Level.WARNING).withCause(error).log("Could not generate a soil patch in chunk %d, %d",
                        chunk.getX(), chunk.getZ());
            }
            return;
        }
    }

    private Soil reserveZoneOne(World world, Store<ChunkStore> store, WorldChunk chunk, Soil preferred) throws IOException {
        ZoneOneSites sites = store.getResource(zoneOneSites);
        if (sites.reserve(world.getSavePath(), preferred.blockId, chunk.getIndex())) {
            return preferred;
        }
        Soil other = preferred.other();
        return sites.reserve(world.getSavePath(), other.blockId, chunk.getIndex()) ? other : null;
    }

    private static List<Surface> growPatch(Store<ChunkStore> store, HeightmapColumn heights,
                                           Surface center, int targetSize, SplittableRandom random) {
        var patch = new ArrayList<Surface>(targetSize);
        var frontier = new ArrayList<Surface>();
        var visited = new HashSet<Long>();
        visited.add(ChunkUtil.indexChunk(center.x(), center.z()));
        frontier.add(center);
        while (!frontier.isEmpty() && patch.size() < targetSize) {
            Surface next = frontier.remove(random.nextInt(frontier.size()));
            patch.add(next);
            for (int[] step : FACE_STEPS) {
                Surface neighbor = visit(store, heights, center, next.x() + step[0], next.z() + step[1], visited, 0);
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
                    Surface tip = visit(store, heights, center, block.x() + step[0], block.z() + step[1], tipPositions, 1);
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

    private static Surface visit(Store<ChunkStore> store, HeightmapColumn heights, Surface center,
                                 int x, int z, Set<Long> visited, int heightTolerance) {
        if (Math.abs(x - center.x()) > PATCH_RADIUS || Math.abs(z - center.z()) > PATCH_RADIUS
                || !visited.add(ChunkUtil.indexChunk(x, z))) {
            return null;
        }
        Surface surface = surfaceAt(store, heights, x, z);
        return surface != null && surface.zone() == center.zone() && Math.abs(surface.y() - center.y()) <= heightTolerance
                ? surface : null;
    }

    private static Surface surfaceAt(Store<ChunkStore> store, HeightmapColumn heights, int x, int z) {
        int y = heights.getCollisionHeight(x & ChunkUtil.SIZE_MASK, z & ChunkUtil.SIZE_MASK);
        if (y == HeightmapColumn.NO_HEIGHT) {
            return null;
        }
        ChunkStore chunks = store.getExternalData();
        Ref<ChunkStore> ground = chunks.getChunkSectionReferenceAtBlock(x, y, z);
        Ref<ChunkStore> above = chunks.getChunkSectionReferenceAtBlock(x, y + 1, z);
        if (ground == null || !ground.isValid() || above == null || !above.isValid()) {
            return null;
        }
        BlockSection groundBlocks = store.getComponent(ground, BlockSection.getComponentType());
        BlockSection aboveBlocks = store.getComponent(above, BlockSection.getComponentType());
        if (groundBlocks == null || aboveBlocks == null || aboveBlocks.get(x, y + 1, z) != 0
                || containsFluid(store, ground, x, y, z) || containsFluid(store, above, x, y + 1, z)) {
            return null;
        }
        int blockId = groundBlocks.get(x, y, z);
        BlockType type = BlockType.getAssetMap().getAsset(blockId);
        if (!isNaturalSoil(type)) {
            return null;
        }
        EnvironmentSection environments = store.getComponent(above, EnvironmentSection.getComponentType());
        int zone = environments == null ? -1 : zoneOf(environments.get(x, y + 1, z));
        if (zone < 0) {
            EnvironmentSection groundEnvironments = store.getComponent(ground, EnvironmentSection.getComponentType());
            zone = groundEnvironments == null ? -1 : zoneOf(groundEnvironments.get(x, y, z));
        }
        return zone < 0 ? null : new Surface(x, y, z, zone, blockId, groundBlocks.getRotationIndex(x, y, z), ground);
    }

    private static boolean containsFluid(Store<ChunkStore> store, Ref<ChunkStore> section, int x, int y, int z) {
        FluidSection fluids = store.getComponent(section, FluidSection.getComponentType());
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
            SoilVisuals.refresh(chunks, block.x(), block.y(), block.z());
        }
    }
}
