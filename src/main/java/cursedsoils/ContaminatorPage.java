package cursedsoils;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.GameMode;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.registry.Registration;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.entity.entities.player.windows.ContainerBlockWindow;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.inventory.container.SimpleItemContainer;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.ui.Anchor;
import com.hypixel.hytale.server.core.ui.ItemGridSlot;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.joml.Vector3i;

final class ContaminatorPage extends InteractiveCustomUIPage<JsonObject> {
    private static final BuilderCodec<JsonObject> CODEC = BuilderCodec.builder(JsonObject.class, JsonObject::new).build();
    private static final short FUEL_SLOT = 0;
    private static final int INVENTORY_COLUMNS = 9;
    private static final int SLOT_PITCH = 58;
    private static final double USE_DISTANCE_SQUARED = 100;
    private static final String UI = "CursedSoils/";

    private enum Grid {
        FUEL("FuelHost", 0),
        STORAGE("StorageHost", InventoryComponent.STORAGE_SECTION_ID),
        HOTBAR("HotbarHost", InventoryComponent.HOTBAR_SECTION_ID),
        BACKPACK("BackpackHost", InventoryComponent.BACKPACK_SECTION_ID);

        private final String host;
        private final int playerSection;

        Grid(String host, int playerSection) {
            this.host = "#" + host;
            this.playerSection = playerSection;
        }

        String selector() {
            return host + " #Items";
        }
    }

    private record Pickup(Grid grid, int slot, ItemStack item, int quantity) {}
    private record Drop(Grid source, int sourceSlot, Grid destination, int destinationSlot) {}
    private record Display(SoilContaminator.Mode mode, SoilContaminator.Preview preview,
                           boolean precharged, boolean canTurnOn, String status) {}

    private final World world;
    private final Vector3i target;
    private final SoilContaminator.Mode fixedMode;
    private final String session = UUID.randomUUID().toString();
    private final SimpleItemContainer fuel;
    private final ContainerBlockWindow window;
    private final Map<Grid, ItemContainer> containers = new EnumMap<>(Grid.class);
    private final Map<Grid, ItemStack[]> shown = new EnumMap<>(Grid.class);
    private final Map<Grid, Integer> versions = new EnumMap<>(Grid.class);
    private Pickup pickup;
    private Drop completedDrop;
    private Registration fuelUpdates;
    private Display display;
    private String notice = "";
    private boolean dismissed;

    ContaminatorPage(PlayerRef playerRef, World world, Vector3i target, SoilContaminator.Device device,
                     SimpleItemContainer fuel) {
        super(playerRef, CustomPageLifetime.CanDismissOrCloseThroughInteraction, CODEC);
        this.world = world;
        this.target = new Vector3i(target);
        this.fixedMode = device.mode();
        this.fuel = fuel;
        int rotation = device.blocks().getRotationIndex(target.x, target.y, target.z);
        this.window = new ContainerBlockWindow(target.x, target.y, target.z, rotation, device.block(), fuel) {
            @Override
            public boolean validate(Ref<EntityStore> ref, ComponentAccessor<EntityStore> accessor) {
                return canAccess(ref, accessor);
            }

            @Override
            public void onClose0(Ref<EntityStore> ref, ComponentAccessor<EntityStore> accessor) {
                super.onClose0(ref, accessor);
                if (!dismissed && ref.isValid()) {
                    world.execute(() -> {
                        var player = ref.isValid() ? ref.getStore().getComponent(ref, Player.getComponentType()) : null;
                        if (player != null && player.getPageManager().getCustomPage() == ContaminatorPage.this) {
                            ContaminatorPage.this.close();
                        }
                    });
                }
            }
        };
    }

    ContainerBlockWindow window() {
        return window;
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder commands, UIEventBuilder events, Store<EntityStore> store) {
        commands.append(UI + "Contaminator.ui");
        containers.put(Grid.FUEL, fuel);
        addInventory(Grid.STORAGE, store.getComponent(ref, InventoryComponent.Storage.getComponentType()));
        addInventory(Grid.HOTBAR, store.getComponent(ref, InventoryComponent.Hotbar.getComponentType()));
        addInventory(Grid.BACKPACK, store.getComponent(ref, InventoryComponent.Backpack.getComponentType()));
        boolean backpack = containers.containsKey(Grid.BACKPACK);
        commands.set("#BackpackGroup.Visible", backpack);
        var panel = new Anchor();
        panel.setWidth(Value.of(680));
        panel.setHeight(Value.of(backpack ? 864 : 784));
        commands.setObject("#ContaminatorPanel.Anchor", panel);
        for (Grid grid : containers.keySet()) {
            mountGrid(grid, commands, events);
        }
        events.addEventBinding(CustomUIEventBindingType.Activating, "#TurnOn", binding("turn-on"), false);
        events.addEventBinding(CustomUIEventBindingType.Activating, "#CloseButton", binding("close"), false);
        render(commands, SoilContaminator.deviceAt(world.getChunkStore(), target));
        if (fuelUpdates == null) {
            fuelUpdates = fuel.registerChangeEvent(event -> world.execute(() -> refreshFuel(ref, store)));
            refreshLater(ref, store);
        }
    }

    private void addInventory(Grid grid, InventoryComponent component) {
        if (component != null && component.getInventory().getCapacity() > 0) {
            containers.put(grid, component.getInventory());
        }
    }

    private EventData binding(String action) {
        return EventData.of("Action", action).append("Session", session);
    }

    private int section(Grid grid) {
        return grid == Grid.FUEL ? window.getId() : grid.playerSection;
    }

    private void mountGrid(Grid grid, UICommandBuilder commands, UIEventBuilder events) {
        int version = versions.merge(grid, 1, Integer::sum);
        String selector = grid.selector();
        commands.clear(grid.host);
        commands.append(grid.host, UI + "ContaminatorGrid.ui");
        commands.set(selector + ".InventorySectionId", section(grid));
        if (grid == Grid.FUEL) {
            commands.set(selector + ".SlotsPerRow", 1);
        } else {
            int rows = (containers.get(grid).getCapacity() + INVENTORY_COLUMNS - 1) / INVENTORY_COLUMNS;
            var anchor = new Anchor();
            anchor.setHeight(Value.of(Math.min(rows, grid == Grid.BACKPACK ? 1 : 4) * SLOT_PITCH));
            commands.setObject(grid.host + ".Anchor", anchor);
            commands.set(selector + ".ShowScrollbar", rows > (grid == Grid.BACKPACK ? 1 : 4));
        }
        bindGrid(events, grid, version, CustomUIEventBindingType.SlotClicking, "pick");
        bindGrid(events, grid, version, CustomUIEventBindingType.SlotClickPressWhileDragging, "press");
        bindGrid(events, grid, version, CustomUIEventBindingType.SlotClickReleaseWhileDragging, "release");
        bindGrid(events, grid, version, CustomUIEventBindingType.Dropped, "drop");
        bindGrid(events, grid, version, CustomUIEventBindingType.DragCancelled, "cancel");
        shown.remove(grid);
    }

    private void bindGrid(UIEventBuilder events, Grid grid, int version,
                          CustomUIEventBindingType type, String action) {
        var data = binding(action).append("Grid", grid.name()).append("GridVersion", Integer.toString(version));
        events.addEventBinding(type, grid.selector(), data, false);
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, String raw) {
        if (dismissed || raw == null || raw.length() > 4096) {
            return;
        }
        String action;
        JsonObject data;
        try {
            data = JsonParser.parseString(raw).getAsJsonObject();
            if (!session.equals(text(data, "Session"))) {
                return;
            }
            action = text(data, "Action");
        } catch (RuntimeException invalid) {
            return;
        }
        if (action == null) {
            return;
        }
        var device = SoilContaminator.deviceAt(world.getChunkStore(), target);
        if (action.equals("close") || !canAccess(ref, store) || device == null) {
            close();
            return;
        }
        if (action.equals("turn-on")) {
            turnOn(ref, store, device);
            return;
        }
        try {
            handleDrag(device, action, data);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            // Ignore stale client envelopes, including events from a grid that has been remounted.
        }
    }

    private void handleDrag(SoilContaminator.Device device, String action, JsonObject data) {
        String gridName = text(data, "Grid");
        if (gridName == null) {
            return;
        }
        Grid grid = Grid.valueOf(gridName);
        if (!Objects.equals(number(data, "GridVersion"), versions.get(grid))) {
            return;
        }
        if (action.equals("cancel")) {
            pickup = null;
            return;
        }
        Integer slot = number(data, "SlotIndex");
        if (!validSlot(grid, slot)) {
            return;
        }
        if (action.equals("pick")) {
            pickup = null;
            completedDrop = null;
            var item = shownItem(grid, slot);
            if (!ItemStack.isEmpty(item) && Objects.equals(item, containers.get(grid).getItemStack(slot.shortValue()))) {
                pickup = new Pickup(grid, slot, item, rightClick(data) ? 1 : item.getQuantity());
            }
            return;
        }
        boolean press = action.equals("press");
        boolean release = action.equals("release");
        if (!press && !release && !action.equals("drop")) {
            return;
        }
        var source = dragSource(data);
        if (release && (pickup == null || source == null || (source.grid == grid && source.slot == slot))) {
            // The release on the origin can be part of picking up the item.
            return;
        }
        pickup = null;
        if (source == null) {
            return;
        }
        var drop = new Drop(source.grid, source.slot, grid, slot);
        if (drop.equals(completedDrop)) {
            return;
        }
        // A single gesture can report press, release, and drop events.
        completedDrop = drop;
        notice = "";
        if (source.grid != grid || source.slot != slot) {
            move(source, grid, slot.shortValue(), device.mode(), rightClick(data));
        }
        var commands = new UICommandBuilder();
        var events = new UIEventBuilder();
        if (press) {
            // The cursor can still be holding the item's image after a click-to-place.
            mountGrid(source.grid, commands, events);
        }
        paintGrid(commands, source.grid, containers.get(source.grid));
        if (grid != source.grid) {
            paintGrid(commands, grid, containers.get(grid));
        }
        renderDisplay(commands, device);
        if (commands.getCommands().length > 0) {
            sendUpdate(commands, events, false);
        }
    }

    private Pickup dragSource(JsonObject data) {
        Integer fromSection = number(data, "DragSourceInventorySectionId", "SourceInventorySectionId");
        Integer fromSlot = number(data, "DragSourceSlotId", "SourceSlotId");
        if ((fromSection == null) != (fromSlot == null)) {
            return null;
        }
        var source = pickup;
        if (fromSection != null) {
            Grid origin = null;
            for (Grid grid : containers.keySet()) {
                if (section(grid) == fromSection) {
                    origin = grid;
                    break;
                }
            }
            if (origin == null || !validSlot(origin, fromSlot)) {
                return null;
            }
            if (source == null) {
                var item = shownItem(origin, fromSlot);
                String id = text(data, "DragItemStackId");
                if (id == null) {
                    id = text(data, "ItemStackId");
                }
                if (ItemStack.isEmpty(item) || !item.getItemId().equals(id)) {
                    return null;
                }
                source = new Pickup(origin, fromSlot, item, item.getQuantity());
            } else if (source.grid != origin || source.slot != fromSlot) {
                return null;
            }
        }
        if (source == null || !stillHolding(source)) {
            return null;
        }
        Integer requested = number(data, "DragItemStackQuantity", "ItemStackQuantity");
        return requested == null ? source
                : new Pickup(source.grid, source.slot, source.item, Math.min(requested, source.quantity));
    }

    private boolean stillHolding(Pickup source) {
        return Objects.equals(source.item, containers.get(source.grid).getItemStack((short) source.slot));
    }

    private void move(Pickup source, Grid grid, short slot, SoilContaminator.Mode mode, boolean singleItem) {
        var destination = containers.get(grid);
        var current = destination.getItemStack(slot);
        var shown = shownItem(grid, slot);
        if (source.quantity < 1 || (!Objects.equals(current, shown) && !(ItemStack.isEmpty(current) && ItemStack.isEmpty(shown)))) {
            return;
        }
        if (grid == Grid.FUEL && !accepts(source.item, mode)) {
            notice = "This essence does not match the Contaminator.";
            return;
        }
        if ((grid == Grid.FUEL || source.grid == Grid.FUEL)
                && !ItemStack.isEmpty(current) && !current.isStackableWith(source.item)) {
            notice = "Drop the essence into an empty slot or onto a matching stack.";
            return;
        }
        int quantity = singleItem ? 1 : source.quantity;
        var from = containers.get(source.grid);
        from.moveItemStackFromSlotToSlot((short) source.slot, quantity, destination, slot);
    }

    private void turnOn(Ref<EntityStore> ref, Store<EntityStore> store, SoilContaminator.Device device) {
        var player = store.getComponent(ref, Player.getComponentType());
        if (player == null) {
            return;
        }
        var result = SoilContaminator.activate(world.getChunkStore(), target, fuel, player.getGameMode() == GameMode.Creative);
        if (result == SoilContaminator.Activation.STARTED) {
            close();
            return;
        }
        notice = switch (result) {
            case SPREADING -> "The Contaminator is already spreading soil.";
            case NEEDS_ESSENCE -> "Place the matching essence in the slot first.";
            case NEEDS_TERRAIN -> "";
            default -> "The Contaminator is unavailable.";
        };
        var commands = new UICommandBuilder();
        render(commands, device);
        sendUpdate(commands, false);
    }

    private static boolean accepts(ItemStack stack, SoilContaminator.Mode mode) {
        var essence = SoilContaminator.Mode.forEssence(stack);
        return essence != null && (mode == null || mode == essence);
    }

    private boolean canAccess(Ref<EntityStore> ref, ComponentAccessor<EntityStore> accessor) {
        if (dismissed || !ref.isValid() || accessor.getExternalData().getWorld() != world) {
            return false;
        }
        var transform = accessor.getComponent(ref, TransformComponent.getComponentType());
        var device = SoilContaminator.deviceAt(world.getChunkStore(), target);
        return transform != null && device != null && (fixedMode == null || fixedMode == device.mode())
                && SoilContaminator.fuelAt(device, target, false) == fuel
                && transform.getPosition().distanceSquared(target.x + .5, target.y + .5, target.z + .5) <= USE_DISTANCE_SQUARED;
    }

    private void refreshFuel(Ref<EntityStore> ref, Store<EntityStore> store) {
        if (dismissed || !ref.isValid()) {
            return;
        }
        var player = store.getComponent(ref, Player.getComponentType());
        if (player == null || player.getPageManager().getCustomPage() != this || !canAccess(ref, store)) {
            return;
        }
        if (pickup != null) {
            if (stillHolding(pickup)) {
                return;
            }
            pickup = null;
        }
        var commands = new UICommandBuilder();
        renderDisplay(commands, SoilContaminator.deviceAt(world.getChunkStore(), target));
        containers.forEach((grid, container) -> paintGrid(commands, grid, container));
        if (commands.getCommands().length > 0) {
            sendUpdate(commands, false);
        }
    }

    private void refreshLater(Ref<EntityStore> ref, Store<EntityStore> store) {
        CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS, world).execute(() -> {
            if (dismissed || !ref.isValid()) {
                return;
            }
            var player = store.getComponent(ref, Player.getComponentType());
            if (player == null || player.getPageManager().getCustomPage() != this) {
                return;
            }
            if (!canAccess(ref, store)) {
                close();
                return;
            }
            if (pickup == null) {
                var commands = new UICommandBuilder();
                render(commands, SoilContaminator.deviceAt(world.getChunkStore(), target));
                if (commands.getCommands().length > 0) {
                    sendUpdate(commands, false);
                }
            }
            refreshLater(ref, store);
        });
    }

    private void render(UICommandBuilder commands, SoilContaminator.Device device) {
        renderDisplay(commands, device);
        containers.forEach((grid, container) -> paintGrid(commands, grid, container));
    }

    private void renderDisplay(UICommandBuilder commands, SoilContaminator.Device device) {
        ItemStack item = fuel.getItemStack(FUEL_SLOT);
        var mode = device == null ? fixedMode : device.mode();
        if (mode == null) {
            mode = SoilContaminator.Mode.forEssence(item);
        }
        if (mode == null) {
            mode = SoilContaminator.Mode.Cursed;
        }
        boolean active = device != null && device.active();
        boolean precharged = device != null && device.precharged();
        var preview = SoilContaminator.preview(world.getChunkStore(), target);
        boolean canTurnOn = !active && preview.blocks() > 0 && (precharged || accepts(item, mode));
        String status = notice;
        if (notice.isEmpty()) {
            if (active) {
                status = "Spreading soil…";
            } else if (preview.blocks() == 0 && !preview.terrainPending()) {
                status = "Needs grass or dirt in the surrounding ground layer.";
            }
        }
        var next = new Display(mode, preview, precharged, canTurnOn, status);
        var previous = display;
        if (previous == null || previous.mode != mode) {
            var base = BlockType.getAssetMap().getAsset(mode.soil);
            List<String> mobs = base.getTickProcedure() instanceof SoilSpawnTick spawn ? spawn.mobNames() : List.of();
            int middle = (mobs.size() + 1) / 2;
            commands.set("#TitleLabel.Text", fixedMode == null ? "Soil Contaminator" : mode.name() + " Contaminator");
            commands.set("#EssenceGuide.ItemId", mode.essence);
            commands.set("#MobsLeft.Text", String.join("\n", mobs.subList(0, middle)));
            commands.set("#MobsRight.Text", String.join("\n", mobs.subList(middle, mobs.size())));
        }
        if (previous == null || previous.mode != mode || previous.precharged != precharged) {
            String required = fixedMode == null ? "an Essence of the Void or an Essence of Life" : "an " + mode.essenceName;
            commands.set("#ChargeHint.Text", precharged ? "One charge ready."
                    : "Put " + required + " in the slot to charge the Contaminator.");
        }
        if (previous == null || previous.canTurnOn != canTurnOn) {
            commands.set("#TurnOn.Disabled", !canTurnOn);
        }
        if (previous == null || !previous.preview.equals(preview)) {
            String unit = preview.blocks() == 1 ? " block" : " blocks";
            String count = preview.blocks() + unit;
            if (preview.terrainPending()) {
                count = preview.blocks() == 0 ? "checking terrain…" : "at least " + count;
            }
            commands.set("#Range.Text", "Will generate in a " + SoilContaminator.RADIUS + "-block radius (" + count + ").");
        }
        if (previous == null || !previous.status.equals(status)) {
            commands.set("#Status.Text", status);
        }
        display = next;
    }

    private void paintGrid(UICommandBuilder commands, Grid grid, ItemContainer container) {
        var snapshot = new ItemStack[container.getCapacity()];
        for (short slot = 0; slot < snapshot.length; slot++) {
            var item = container.getItemStack(slot);
            snapshot[slot] = ItemStack.isEmpty(item) ? null : item;
        }
        if (!Arrays.equals(snapshot, shown.get(grid))) {
            var slots = new ItemGridSlot[snapshot.length];
            for (int i = 0; i < snapshot.length; i++) {
                var item = snapshot[i];
                var slot = new ItemGridSlot();
                if (!ItemStack.isEmpty(item)) {
                    ItemPreview.set(slot, item, item.getQuantity());
                }
                slot.setActivatable(true);
                slots[i] = slot;
            }
            commands.set(grid.selector() + ".Slots", slots);
            shown.put(grid, snapshot);
        }
    }

    private boolean validSlot(Grid grid, Integer slot) {
        var inventory = containers.get(grid);
        return inventory != null && slot != null && slot >= 0 && slot < inventory.getCapacity();
    }

    private ItemStack shownItem(Grid grid, int slot) {
        var snapshot = shown.get(grid);
        return snapshot == null || slot >= snapshot.length ? null : snapshot[slot];
    }

    @Override
    public void onDismiss(Ref<EntityStore> ref, Store<EntityStore> store) {
        dismissed = true;
        pickup = null;
        if (fuelUpdates != null) {
            fuelUpdates.unregister();
            fuelUpdates = null;
        }
        var player = store.getComponent(ref, Player.getComponentType());
        if (player != null && player.getWindowManager().getWindow(window.getId()) == window) {
            player.getWindowManager().closeWindow(ref, window.getId(), store);
        }
    }

    private static boolean rightClick(JsonObject data) {
        String button = text(data, "ClickMouseButton");
        if (button == null) {
            button = text(data, "MouseButton");
        }
        return button != null && (button.equals("3") || button.toLowerCase(Locale.ROOT).contains("right"));
    }

    private static String text(JsonObject data, String key) {
        var value = data.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private static Integer number(JsonObject data, String... keys) {
        for (String key : keys) {
            String value = text(data, key);
            if (value != null) {
                return Integer.valueOf(value);
            }
        }
        return null;
    }
}
