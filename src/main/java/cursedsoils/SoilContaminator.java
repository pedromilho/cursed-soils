package cursedsoils;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.codecs.EnumCodec;
import com.hypixel.hytale.codec.validation.Validators;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.DrawType;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.asset.type.blocktick.BlockTickStrategy;
import com.hypixel.hytale.server.core.asset.type.blocktick.config.TickProcedure;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.inventory.container.SimpleItemContainer;
import com.hypixel.hytale.server.core.inventory.container.filter.FilterActionType;
import com.hypixel.hytale.server.core.modules.block.BlockEntity;
import com.hypixel.hytale.server.core.modules.block.components.ItemContainerBlock;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.SimpleBlockInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.SetBlockSettings;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockComponentSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.ChunkSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.universe.world.worldgen.IWorldGen;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.joml.Vector3i;

final class SoilContaminator {
    private static final String LEGACY_BLOCK = "CursedSoils_Contaminator";
    static final int RADIUS = 3;
    private static final int INTERVAL = 20;
    private static final int UPDATE_FLAGS = SetBlockSettings.PERFORM_BLOCK_UPDATE | SetBlockSettings.NO_SEND_PARTICLES;
    // A charge changes the pedestal's visible state while keeping its block inventory.
    private static final int PEDESTAL_UPDATE_FLAGS = UPDATE_FLAGS | SetBlockSettings.NO_UPDATE_STATE;
    private static final List<Offset> SPREAD = spreadOffsets();

    enum Mode {
        Cursed("CursedSoils_Cursed", "CursedSoils_Contaminator_Cursed", "Ingredient_Void_Essence", "Essence of the Void"),
        Holy("CursedSoils_Holy", "CursedSoils_Contaminator_Holy", "Ingredient_Life_Essence", "Essence of Life");

        final String soil;
        final String contaminator;
        final String essence;
        final String essenceName;

        Mode(String soil, String contaminator, String essence, String essenceName) {
            this.soil = soil;
            this.contaminator = contaminator;
            this.essence = essence;
            this.essenceName = essenceName;
        }

        static Mode forEssence(ItemStack stack) {
            if (!ItemStack.isEmpty(stack)) {
                for (Mode mode : values()) {
                    if (mode.essence.equals(stack.getItemId())) {
                        return mode;
                    }
                }
            }
            return null;
        }

        static Mode forContaminator(String blockId) {
            for (Mode mode : values()) {
                if (mode.contaminator.equals(blockId)) {
                    return mode;
                }
            }
            return null;
        }
    }

    record Device(BlockType block, Ref<ChunkStore> section, BlockSection blocks, Mode mode,
                  boolean active, boolean precharged) {}

    record Preview(int blocks, boolean terrainPending) {}

    enum Activation { STARTED, SPREADING, UNAVAILABLE, NEEDS_ESSENCE, NEEDS_TERRAIN }

    private record Terrain(List<Offset> offsets, boolean pending) {}

    private record Offset(int x, int z) {
        int distanceSquared() {
            return x * x + z * z;
        }
    }

    private SoilContaminator() {}

    static final class OpenMenu extends SimpleBlockInteraction {
        static final BuilderCodec<OpenMenu> CODEC = BuilderCodec.builder(
                OpenMenu.class, OpenMenu::new, SimpleBlockInteraction.CODEC).build();

        @Override
        protected void interactWithBlock(World world, CommandBuffer<EntityStore> commands, InteractionType type,
                                         InteractionContext context, ItemStack held, ChunkGrid grid, Vector3i target,
                                         CooldownHandler cooldowns) {
            if (grid != world.getChunkStore() || type != InteractionType.Use) {
                context.getState().state = InteractionState.Failed;
                return;
            }
            Ref<EntityStore> actor = context.getEntity();
            Player player = commands.getComponent(actor, Player.getComponentType());
            PlayerRef playerRef = commands.getComponent(actor, PlayerRef.getComponentType());
            Device device = deviceAt(world.getChunkStore(), target);
            if (player == null || playerRef == null || device == null) {
                context.getState().state = InteractionState.Failed;
                return;
            }
            if ((device.active || device.precharged) && device.blocks.setTicking(target.x, target.y, target.z, true)) {
                // Resume a charged block saved while block ticking was disabled.
                device.section.getStore().getComponent(device.section, ChunkSection.getComponentType()).markNeedsSaving();
            }
            var fuel = fuelAt(device, target, true);
            if (fuel == null) {
                context.getState().state = InteractionState.Failed;
                return;
            }
            var page = new ContaminatorPage(playerRef, world, target, device, fuel);
            if (!player.getPageManager().openCustomPageWithWindows(actor, commands.getStore(), page, page.window())) {
                context.getState().state = InteractionState.Failed;
            }
        }

        @Override
        protected void simulateInteractWithBlock(InteractionType type, InteractionContext context, ItemStack held,
                                                 World world, ChunkGrid grid, Vector3i target) {}
    }

    static Device deviceAt(ChunkStore chunks, Vector3i target) {
        Ref<ChunkStore> section = chunks.getChunkSectionReferenceAtBlock(target.x, target.y, target.z);
        BlockSection blocks = section == null || !section.isValid()
                ? null : section.getStore().getComponent(section, BlockSection.getComponentType());
        BlockType current = blocks == null ? null
                : BlockType.getAssetMap().getAsset(blocks.get(target.x, target.y, target.z));
        if (current == null) {
            return null;
        }
        if (current.getTickProcedure() instanceof SpreadTick spread) {
            return new Device(current, section, blocks, spread.mode, !spread.initialCharge, spread.initialCharge);
        }
        Mode mode = Mode.forContaminator(current.getId());
        return mode == null && !LEGACY_BLOCK.equals(current.getId())
                ? null : new Device(current, section, blocks, mode, false, false);
    }

    static SimpleItemContainer fuelAt(Device device, Vector3i target, boolean create) {
        var store = device.section.getStore();
        var components = store.getComponent(device.section, BlockComponentSection.getComponentType());
        if (components == null) {
            return null;
        }
        int index = ChunkUtil.indexBlock(target.x, target.y, target.z);
        var ref = components.getBlockReference(index);
        if ((ref == null || !ref.isValid()) && create) {
            // Pedestals placed before the slot existed need a block entity the first time they are used.
            ref = BlockEntity.ensureBlockEntity(store, device.section, components,
                    target.x, target.y, target.z, device.block, device.blocks.getFiller(target.x, target.y, target.z));
        }
        var container = ref == null || !ref.isValid() ? null : store.getComponent(ref, ItemContainerBlock.getComponentType());
        if (container == null) {
            return null;
        }
        var fuel = container.getItemContainer();
        if (create) {
            setFuelFilter(fuel, device.mode);
        }
        return fuel;
    }

    private static void setFuelFilter(ItemContainer fuel, Mode mode) {
        fuel.setSlotFilter(FilterActionType.ADD, (short) 0, (action, container, slot, item) -> {
            Mode essence = Mode.forEssence(item);
            return ItemStack.isEmpty(item) || (essence != null && (mode == null || mode == essence));
        });
    }

    static Activation activate(ChunkStore chunks, Vector3i target, ItemContainer fuel, boolean creative) {
        Device device = deviceAt(chunks, target);
        if (device == null || fuelAt(device, target, false) != fuel) {
            return Activation.UNAVAILABLE;
        }
        if (device.active) {
            return Activation.SPREADING;
        }
        ItemStack essence = fuel.getItemStack((short) 0);
        Mode mode = device.precharged ? device.mode : Mode.forEssence(essence);
        if (mode == null || (device.mode != null && mode != device.mode)) {
            return Activation.NEEDS_ESSENCE;
        }
        if (preview(chunks, target).blocks() == 0) {
            return Activation.NEEDS_TERRAIN;
        }
        BlockType active = activeBlock(mode);
        if (active == null) {
            return Activation.UNAVAILABLE;
        }
        boolean spendEssence = !creative && !device.precharged;
        ItemStack remaining = spendEssence ? essence.withQuantity(essence.getQuantity() - 1) : essence;
        if (spendEssence && !fuel.replaceItemStackInSlot((short) 0, essence, remaining).succeeded()) {
            return Activation.NEEDS_ESSENCE;
        }

        boolean changed = false;
        try {
            changed = setPedestal(chunks, device.section, device.blocks, target.x, target.y, target.z, active);
        } finally {
            if (!changed && spendEssence) {
                fuel.replaceItemStackInSlot((short) 0, remaining, essence);
            }
        }
        if (changed && device.mode == null) {
            setFuelFilter(fuel, mode);
        }
        return changed ? Activation.STARTED : Activation.UNAVAILABLE;
    }

    static Preview preview(ChunkStore chunks, Vector3i origin) {
        var terrain = terrainAt(chunks, origin.x, origin.y - 1, origin.z);
        return new Preview(terrain.offsets.size(), terrain.pending);
    }

    private static Terrain terrainAt(ChunkStore chunks, int x, int y, int z) {
        var store = chunks.getStore();
        boolean terrainPending = false;
        var convertible = new ArrayList<Offset>(SPREAD.size());
        for (Offset offset : offsetsAtHeight(chunks, y)) {
            int bx = x + offset.x(), bz = z + offset.z();
            var section = chunks.getChunkSectionReferenceAtBlock(bx, y, bz);
            if (section == null || !section.isValid()) {
                terrainPending = true;
            } else if (canConvert(store, section, bx, y, bz)) {
                convertible.add(offset);
            }
        }
        return new Terrain(convertible, terrainPending);
    }

    private static BlockType activeBlock(Mode mode) {
        var dormant = BlockType.getAssetMap().getAsset(mode.contaminator);
        return dormant == null ? null : dormant.getBlockForState("Active");
    }

    private static boolean setPedestal(ChunkStore chunks, Ref<ChunkStore> section, BlockSection blocks,
                                       int x, int y, int z, BlockType block) {
        return BlockOperations.setBlock(chunks, section, x, y, z, BlockType.getAssetMap().getIndex(block.getId()),
                block, blocks.getRotationIndex(x, y, z), 0, PEDESTAL_UPDATE_FLAGS);
    }

    static final class SpreadTick extends TickProcedure {
        static final BuilderCodec<SpreadTick> CODEC = BuilderCodec.builder(SpreadTick.class, SpreadTick::new, BASE_CODEC)
                .append(new KeyedCodec<>("Soil", new EnumCodec<>(Mode.class)),
                        (procedure, mode) -> procedure.mode = mode, procedure -> procedure.mode)
                .addValidator(Validators.nonNull())
                .add()
                .append(new KeyedCodec<>("InitialCharge", Codec.BOOLEAN),
                        (procedure, initialCharge) -> procedure.initialCharge = initialCharge,
                        procedure -> procedure.initialCharge)
                .add()
                .build();

        private Mode mode;
        private boolean initialCharge;

        @Override
        public BlockTickStrategy onTick(CommandBuffer<ChunkStore> commands, Ref<ChunkStore> section,
                                        int x, int y, int z, int blockId) {
            World world = commands.getExternalData().getWorld();
            int phase = Math.floorMod((x * 734287) ^ (y * 912931) ^ (z * 19349663), INTERVAL);
            if (Math.floorMod(world.getTick(), INTERVAL) == phase) {
                commands.run(store -> spread(store.getExternalData(), section, x, y, z, blockId, mode, initialCharge));
            }
            return BlockTickStrategy.CONTINUE;
        }
    }

    private static void spread(ChunkStore chunks, Ref<ChunkStore> origin, int x, int y, int z, int expected,
                               Mode mode, boolean initialCharge) {
        if (!origin.isValid()) {
            return;
        }
        var store = origin.getStore();
        BlockSection core = store.getComponent(origin, BlockSection.getComponentType());
        if (core == null || core.get(x, y, z) != expected) {
            return;
        }

        int groundY = y - 1;
        var terrain = terrainAt(chunks, x, groundY, z);
        int remaining = terrain.offsets.size();
        if (initialCharge) {
            if (remaining > 0) {
                BlockType active = activeBlock(mode);
                if (active != null) {
                    setPedestal(chunks, origin, core, x, y, z, active);
                }
            }
            return;
        }

        var types = BlockType.getAssetMap();
        BlockType soil = types.getAsset(mode.soil);
        int soilId = types.getIndex(mode.soil);
        for (Offset offset : terrain.offsets) {
            int bx = x + offset.x(), bz = z + offset.z();
            Ref<ChunkStore> section = chunks.getChunkSectionReferenceAtBlock(bx, groundY, bz);
            if (section != null && section.isValid()
                    && BlockOperations.setBlock(chunks, section, bx, groundY, bz, soilId, soil, 0, 0, UPDATE_FLAGS)) {
                SoilVegetation.clearAbove(chunks, bx, groundY, bz, true);
                SoilVisuals.refresh(chunks, bx, groundY, bz);
                remaining--;
                break;
            }
        }
        if (remaining == 0 && !terrain.pending) {
            setPedestal(chunks, origin, core, x, y, z, types.getAsset(mode.contaminator));
        }
    }

    private static List<Offset> offsetsAtHeight(ChunkStore chunks, int y) {
        return (y >= 0 && y < ChunkUtil.HEIGHT) || chunks.getGenerator() instanceof IWorldGen.Cubic
                ? SPREAD : List.of();
    }

    private static boolean canConvert(Store<ChunkStore> store, Ref<ChunkStore> section, int x, int y, int z) {
        BlockSection blocks = store.getComponent(section, BlockSection.getComponentType());
        int id = blocks == null ? BlockType.EMPTY_ID : blocks.get(x, y, z);
        if (id == BlockType.EMPTY_ID || blocks.getFiller(x, y, z) != 0
                || !isDirtOrGrass(BlockType.getAssetMap().getAsset(id))) {
            return false;
        }
        FluidSection fluid = store.getComponent(section, FluidSection.getComponentType());
        return fluid == null || fluid.getFluidId(x, y, z) == 0;
    }

    private static boolean isDirtOrGrass(BlockType type) {
        if (type == null || type.getMaterial() != BlockMaterial.Solid || type.getDrawType() != DrawType.Cube) {
            return false;
        }
        String id = type.getId();
        return id.startsWith("Soil_Grass") || id.startsWith("Soil_Dirt");
    }

    private static List<Offset> spreadOffsets() {
        var offsets = new ArrayList<Offset>();
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                Offset offset = new Offset(x, z);
                int distance = offset.distanceSquared();
                if (distance > 0 && distance <= RADIUS * RADIUS) {
                    offsets.add(offset);
                }
            }
        }
        offsets.sort(Comparator.comparingInt(Offset::distanceSquared));
        return List.copyOf(offsets);
    }
}
