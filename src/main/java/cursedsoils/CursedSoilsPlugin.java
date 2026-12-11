package cursedsoils;

import com.hypixel.hytale.server.core.asset.type.blocktick.config.TickProcedure;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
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
        getCodecRegistry(TickProcedure.CODEC).register(
                "CursedSoilsContaminate", SoilContaminator.SpreadTick.class, SoilContaminator.SpreadTick.CODEC);
        getCodecRegistry(Interaction.CODEC).register(
                "OpenSoilContaminator", SoilContaminator.OpenMenu.class, SoilContaminator.OpenMenu.CODEC);
        getEntityStoreRegistry().registerSystem(new SoilVisuals.OnPlace());
        var naturalSites = getChunkStoreRegistry().registerResource(
                NaturalSoilSites.class, "CursedSoilsNaturalSites", NaturalSoilSites.CODEC);
        getEntityStoreRegistry().registerSystem(new SoilVisuals.OnBreak(naturalSites));

        var zoneOneSites = getChunkStoreRegistry().registerResource(ZoneOneSites.class, ZoneOneSites::new);
        var checkedChunks = getChunkStoreRegistry().registerComponent(
                SurfacePatchSystem.CheckedChunk.class, "CursedSoilsSurfaceChecked", SurfacePatchSystem.CheckedChunk.CODEC);
        var terrain = new OriginalTerrain(getWorkScope());
        getEntityStoreRegistry().registerSystem(new SoilCompass(naturalSites,
                new SavedSoilSurvey(zoneOneSites, checkedChunks, terrain, getLogger())));
        var retrofits = getChunkStoreRegistry().registerResource(
                SurfacePatchSystem.RetrofitQueue.class, SurfacePatchSystem.RetrofitQueue::new);
        getChunkStoreRegistry().registerSystem(new SurfacePatchSystem(
                zoneOneSites, checkedChunks, retrofits, naturalSites, terrain, getLogger()));
    }
}
