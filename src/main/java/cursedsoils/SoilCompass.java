package cursedsoils;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.ResourceType;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.DelayedEntitySystem;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatMap;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatValue;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

final class SoilCompass extends DelayedEntitySystem<EntityStore> {
    private static final String HUD_ID = "CursedSoils.Compass";
    private static final String BEARING_STAT = "CursedSoils_FinderBearing";
    private final ResourceType<ChunkStore, NaturalSoilSites> sites;
    private final SavedSoilSurvey survey;

    SoilCompass(ResourceType<ChunkStore, NaturalSoilSites> sites, SavedSoilSurvey survey) {
        super(0.05f);
        this.sites = sites;
        this.survey = survey;
    }

    @Override
    public Query<EntityStore> getQuery() {
        return Query.and(Player.getComponentType(), PlayerRef.getComponentType(),
                TransformComponent.getComponentType(), HeadRotation.getComponentType(), EntityStatMap.getComponentType());
    }

    @Override
    public void tick(float dt, int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                     CommandBuffer<EntityStore> commands) {
        var player = chunk.getComponent(index, Player.getComponentType());
        var playerRef = chunk.getComponent(index, PlayerRef.getComponentType());
        var manager = player.getHudManager();
        var currentHud = manager.getCustomHud(HUD_ID);
        var stats = chunk.getComponent(index, EntityStatMap.getComponentType());
        var bearing = stats.get(BEARING_STAT);
        var held = InventoryComponent.getItemInHand(store, chunk.getReferenceTo(index));
        String type = held == null ? null : switch (held.getItemId()) {
            case "CursedSoils_Compass_Cursed" -> "Cursed";
            case "CursedSoils_Compass_Holy" -> "Holy";
            default -> null;
        };
        if (type == null) {
            setBearing(stats, bearing, 0);
            if (currentHud != null) {
                manager.removeCustomHud(playerRef, HUD_ID);
            }
            return;
        }

        var position = chunk.getComponent(index, TransformComponent.getComponentType()).getPosition();
        var chunks = store.getExternalData().getWorld().getChunkStore();
        var indexOfSites = chunks.getStore().getResource(sites);
        survey.start(chunks, indexOfSites, position);
        var target = indexOfSites.nearest(chunks, "CursedSoils_" + type, position);
        int heading = 0;
        if (target != null) {
            double dx = target.x + 0.5 - position.x;
            double dz = target.z + 0.5 - position.z;
            float yaw = chunk.getComponent(index, HeadRotation.getComponentType()).getRotation().yaw();
            if (dx * dx + dz * dz >= 0.25 && bearing != null && bearing.getMax() > 0 && Float.isFinite(yaw)) {
                heading = direction(dx, dz, yaw, (int) bearing.getMax());
            }
        }
        setBearing(stats, bearing, heading);

        if (target != null) {
            if (currentHud != null) {
                manager.removeCustomHud(playerRef, HUD_ID);
            }
        } else if (currentHud instanceof CompassHud hud) {
            hud.refresh(indexOfSites.surveying);
        } else {
            manager.addCustomHud(playerRef, new CompassHud(playerRef, indexOfSites.surveying));
        }
    }

    private static void setBearing(EntityStatMap stats, EntityStatValue bearing, int heading) {
        if (bearing != null && bearing.get() != heading) {
            // The item's appearance conditions rotate the needle without replacing the held stack.
            stats.setStatValue(bearing.getIndex(), heading);
        }
    }

    static int direction(double dx, double dz, float yaw, int headings) {
        // Hytale yaw starts along -Z and increases to the left. The dial turns clockwise.
        double angle = Math.atan2(dx, -dz) + yaw;
        return 1 + Math.floorMod(Math.round(angle * headings / (2 * Math.PI)), headings);
    }

    private static final class CompassHud extends CustomUIHud {
        private boolean searching;

        private CompassHud(PlayerRef player, boolean searching) {
            super(player, HUD_ID);
            this.searching = searching;
        }

        @Override
        protected void build(UICommandBuilder ui) {
            ui.append("CursedSoils/CompassHud.ui");
            setStatus(ui);
        }

        private void refresh(boolean newSearching) {
            if (searching == newSearching) {
                return;
            }
            searching = newSearching;
            var ui = new UICommandBuilder();
            setStatus(ui);
            update(false, ui);
        }

        private void setStatus(UICommandBuilder ui) {
            ui.set("#SoilCompassStatus.TextSpans", Message.translation(searching
                    ? "server.cursedsoils.compass.searching" : "server.cursedsoils.compass.noTarget"));
        }
    }
}
