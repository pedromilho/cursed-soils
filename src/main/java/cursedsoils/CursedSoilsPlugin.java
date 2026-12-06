package cursedsoils;

import com.hypixel.hytale.server.core.asset.type.blocktick.config.TickProcedure;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;

public final class CursedSoilsPlugin extends JavaPlugin {
    public CursedSoilsPlugin(JavaPluginInit init) {
        super(init);
    }

    @Override
    protected void setup() {
        var recentSpawns = getEntityStoreRegistry().registerResource(
                SoilSpawnTick.RecentSpawns.class, SoilSpawnTick.RecentSpawns::new);
        getCodecRegistry(TickProcedure.CODEC).register(
                "CursedSoilsSpawn", SoilSpawnTick.class, SoilSpawnTick.codec(recentSpawns));
        getEntityStoreRegistry().registerSystem(new SoilVisuals.OnPlace());
        getEntityStoreRegistry().registerSystem(new SoilVisuals.OnBreak());

        var zoneOneSites = getChunkStoreRegistry().registerResource(ZoneOneSites.class, ZoneOneSites::new);
        getChunkStoreRegistry().registerSystem(new SurfacePatchSystem(zoneOneSites, getLogger()));
    }
}
