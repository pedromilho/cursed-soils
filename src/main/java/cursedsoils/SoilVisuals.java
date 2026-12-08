package cursedsoils;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.ResourceType;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.event.events.ecs.BreakBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.PlaceBlockEvent;
import com.hypixel.hytale.server.core.universe.world.SetBlockSettings;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3ic;

final class SoilVisuals {
    private static final int HORIZONTAL_FACE_MASK = 15;
    private static final int[][] FACE_NEIGHBORS = {
        {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}, {0, -1, 0}
    };
    private static final int VISUAL_STATE_CHANGE = SetBlockSettings.NO_UPDATE_STATE
            | SetBlockSettings.NO_SEND_PARTICLES | SetBlockSettings.NO_UPDATE_NEIGHBOR_CONNECTIONS;

    private SoilVisuals() {}

    static void refresh(ChunkStore chunks, int x, int y, int z) {
        Ref<ChunkStore> section = chunks.getChunkSectionReferenceAtBlock(x, y, z);
        BlockSection blocks = getBlocks(section);
        if (blocks != null) {
            refresh(section, blocks, x, y, z);
        }
    }

    static void refresh(Ref<ChunkStore> section, BlockSection blocks, int x, int y, int z) {
        var types = BlockType.getAssetMap();
        int currentId = blocks.get(x, y, z);
        BlockType current = types.getAsset(currentId);
        if (current == null || !(current.getTickProcedure() instanceof SoilSpawnTick soil)) {
            return;
        }
        BlockType base = types.getAsset(soil.blockTypeId());
        ChunkStore chunks = section.getStore().getExternalData();
        int matchingFaces = 0;
        for (int face = 0; face < FACE_NEIGHBORS.length; face++) {
            int[] offset = FACE_NEIGHBORS[face];
            int nx = x + offset[0], ny = y + offset[1], nz = z + offset[2];
            BlockSection neighbor = getBlocks(chunks.getChunkSectionReferenceAtBlock(nx, ny, nz));
            if (neighbor != null) {
                BlockType adjacent = types.getAsset(neighbor.get(nx, ny, nz));
                if (adjacent != null && (adjacent == base || base.getStateForBlock(adjacent) != null)) {
                    matchingFaces |= 1 << face;
                }
            }
        }

        boolean grouped = matchingFaces != 0;
        int edges = HORIZONTAL_FACE_MASK & ~matchingFaces;
        BlockType target = base;
        if (edges != 0 && isDryAir(chunks, x, y + 1, z)) {
            String state = (grouped && edges == HORIZONTAL_FACE_MASK ? "GroupedEdges" : "Edges") + edges;
            target = base.getBlockForState(state);
        } else if (grouped) {
            target = base.getBlockForState("Grouped");
        }
        if (target != null && target != current) {
            BlockOperations.setBlock(chunks, section, x, y, z, types.getIndex(target.getId()), target,
                    blocks.getRotationIndex(x, y, z), 0, VISUAL_STATE_CHANGE);
        }
    }

    static boolean isDryAir(ChunkStore chunks, int x, int y, int z) {
        Ref<ChunkStore> section = chunks.getChunkSectionReferenceAtBlock(x, y, z);
        BlockSection blocks = getBlocks(section);
        if (blocks == null || blocks.get(x, y, z) != 0) {
            return false;
        }
        FluidSection fluids = section.getStore().getComponent(section, FluidSection.getComponentType());
        return fluids == null || fluids.getFluidId(x, y, z) == 0;
    }

    private static BlockSection getBlocks(Ref<ChunkStore> section) {
        return section == null || !section.isValid()
                ? null : section.getStore().getComponent(section, BlockSection.getComponentType());
    }

    private static void refreshAfterEdit(World world, Vector3ic position, ResourceType<ChunkStore, NaturalSoilSites> sites) {
        int x = position.x(), y = position.y(), z = position.z();
        // Block events fire before the edit is written to the chunk.
        world.execute(() -> {
            ChunkStore chunks = world.getChunkStore();
            if (sites != null) {
                chunks.getStore().getResource(sites).removeMissingBlock(chunks, x, y, z);
            }
            refresh(chunks, x, y, z);
            for (int[] offset : FACE_NEIGHBORS) {
                refresh(chunks, x + offset[0], y + offset[1], z + offset[2]);
            }
        });
    }

    static final class OnPlace extends EntityEventSystem<EntityStore, PlaceBlockEvent> {
        OnPlace() {
            super(PlaceBlockEvent.class);
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                           CommandBuffer<EntityStore> commands, PlaceBlockEvent event) {
            refreshAfterEdit(store.getExternalData().getWorld(), event.getTargetBlock(), null);
        }
    }

    static final class OnBreak extends EntityEventSystem<EntityStore, BreakBlockEvent> {
        private final ResourceType<ChunkStore, NaturalSoilSites> sites;

        OnBreak(ResourceType<ChunkStore, NaturalSoilSites> sites) {
            super(BreakBlockEvent.class);
            this.sites = sites;
        }

        @Override
        public Query<EntityStore> getQuery() {
            return Query.any();
        }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                           CommandBuffer<EntityStore> commands, BreakBlockEvent event) {
            refreshAfterEdit(store.getExternalData().getWorld(), event.getTargetBlock(), sites);
        }
    }
}
