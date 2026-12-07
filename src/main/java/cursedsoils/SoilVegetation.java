package cursedsoils;

import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.modules.interaction.BlockHarvestUtils;
import com.hypixel.hytale.server.core.universe.world.SetBlockSettings;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import org.joml.Vector3i;

final class SoilVegetation {
    private SoilVegetation() {}

    static boolean isGroundCover(BlockType block) {
        if (block == null) {
            return false;
        }
        // Growth states, including ripe berry bushes, share the item of their base block.
        var item = block.getItem();
        String id = item == null ? block.getId() : item.getId();
        return id.startsWith("Plant_Grass_") || id.equals("Plant_Bush") || id.startsWith("Plant_Bush_")
                || id.startsWith("Plant_Crop_Berry_") || id.startsWith("Plant_Flower_")
                || id.equals("Plant_Fern") || (id.startsWith("Plant_Fern_") && !id.endsWith("_Trunk"))
                || id.startsWith("Plant_Bramble_") || id.startsWith("Plant_Reeds_");
    }

    static BlockType rootedCover(BlockSection blocks, int x, int y, int z) {
        int id = blocks.get(x, y, z);
        if (id == BlockType.EMPTY_ID || blocks.getFiller(x, y, z) != 0) {
            return null;
        }
        BlockType block = BlockType.getAssetMap().getAsset(id);
        return isGroundCover(block) ? block : null;
    }

    static void clearAbove(ChunkStore chunks, int x, int soilY, int z, boolean dropItems) {
        int y = soilY + 1;
        var section = chunks.getChunkSectionReferenceAtBlock(x, y, z);
        if (section == null || !section.isValid()) {
            return;
        }
        var store = section.getStore();
        BlockSection blocks = store.getComponent(section, BlockSection.getComponentType());
        BlockType plant = blocks == null ? null : rootedCover(blocks, x, y, z);
        if (plant == null) {
            return;
        }
        FluidSection fluids = store.getComponent(section, FluidSection.getComponentType());
        if (fluids != null && fluids.getFluidId(x, y, z) != 0) {
            return;
        }
        if (dropItems) {
            BlockHarvestUtils.naturallyRemoveBlockByPhysics(new Vector3i(x, y, z), plant, 0,
                    SetBlockSettings.PERFORM_BLOCK_UPDATE, section,
                    chunks.getWorld().getEntityStore().getStore(), store);
        } else {
            BlockOperations.setBlock(chunks, section, x, y, z, BlockType.EMPTY_ID, BlockType.EMPTY, 0, 0,
                    SetBlockSettings.PERFORM_BLOCK_UPDATE | SetBlockSettings.NO_SEND_PARTICLES);
        }
    }
}
