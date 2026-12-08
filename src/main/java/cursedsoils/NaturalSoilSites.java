package cursedsoils;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.codecs.array.ArrayCodec;
import com.hypixel.hytale.component.Resource;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.joml.Vector3d;
import org.joml.Vector3i;

final class NaturalSoilSites implements Resource<ChunkStore> {
    static final BuilderCodec<NaturalSoilSites> CODEC = BuilderCodec.builder(NaturalSoilSites.class, NaturalSoilSites::new)
            .append(new KeyedCodec<>("Sites", ArrayCodec.ofBuilderCodec(Site.CODEC, Site[]::new)),
                    (index, sites) -> {
                        for (Site site : sites) {
                            if (site.blocks.length >= 3 && site.blocks.length % 3 == 0) {
                                index.record(site.soil, site.blocks);
                            }
                        }
                    }, index -> index.sites.values().toArray(Site[]::new))
            .add()
            .append(new KeyedCodec<>("RecordedColumns", Codec.LONG_ARRAY),
                    (index, columns) -> index.recordedColumns.addAll(new LongOpenHashSet(columns)),
                    index -> index.recordedColumns.toLongArray())
            .add()
            .append(new KeyedCodec<>("SavedSurveyComplete", Codec.BOOLEAN),
                    (index, complete) -> index.savedSurveyComplete = complete, index -> index.savedSurveyComplete)
            .add().build();

    private final Map<Long, Site> sites = new HashMap<>();
    private final LongOpenHashSet recordedColumns = new LongOpenHashSet();
    boolean savedSurveyComplete;
    boolean surveying;
    long retrySurveyAt;

    void record(String soil, int[] blocks) {
        long column = ChunkUtil.indexChunkFromBlock(blocks[0], blocks[2]);
        recordedColumns.add(column);
        sites.put(column, new Site(soil, blocks));
    }

    long[] recordedColumns() {
        return recordedColumns.toLongArray();
    }

    void recover(ChunkStore chunks, long column, String soil, int[] blocks) {
        if (!recordedColumns.add(column)) {
            return;
        }
        int[] surviving = new int[blocks.length];
        int count = 0;
        for (int i = 0; i < blocks.length; i += 3) {
            if (isPresentOrUnloaded(chunks, soil, blocks[i], blocks[i + 1], blocks[i + 2])) {
                System.arraycopy(blocks, i, surviving, count, 3);
                count += 3;
            }
        }
        if (count != 0) {
            sites.put(column, new Site(soil, Arrays.copyOf(surviving, count)));
        }
    }

    void removeMissingBlock(ChunkStore chunks, int x, int y, int z) {
        long key = ChunkUtil.indexChunkFromBlock(x, z);
        Site site = sites.get(key);
        if (site == null) {
            return;
        }
        int[] blocks = site.blocks;
        for (int i = 0; i < blocks.length; i += 3) {
            if (blocks[i] == x && blocks[i + 1] == y && blocks[i + 2] == z
                    && !isPresentOrUnloaded(chunks, site.soil, x, y, z)) {
                if (blocks.length == 3) {
                    sites.remove(key);
                } else {
                    int[] remaining = new int[blocks.length - 3];
                    System.arraycopy(blocks, 0, remaining, 0, i);
                    System.arraycopy(blocks, i + 3, remaining, i, blocks.length - i - 3);
                    sites.put(key, new Site(site.soil, remaining));
                }
                return;
            }
        }
    }

    Vector3i nearest(ChunkStore chunks, String soil, Vector3d origin) {
        Vector3i nearest = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (Site site : sites.values()) {
            if (!site.soil.equals(soil)) {
                continue;
            }
            int[] blocks = site.blocks;
            for (int i = 0; i < blocks.length; i += 3) {
                int x = blocks[i], y = blocks[i + 1], z = blocks[i + 2];
                double dx = x + 0.5 - origin.x;
                double dz = z + 0.5 - origin.z;
                double distance = dx * dx + dz * dz;
                if (distance < bestDistance && isPresentOrUnloaded(chunks, soil, x, y, z)) {
                    bestDistance = distance;
                    if (nearest == null) {
                        nearest = new Vector3i();
                    }
                    nearest.set(x, y, z);
                }
            }
        }
        return nearest;
    }

    private static boolean isPresentOrUnloaded(ChunkStore chunks, String soil, int x, int y, int z) {
        var section = chunks.getChunkSectionReferenceAtBlock(x, y, z);
        if (section == null || !section.isValid()) {
            return true;
        }
        BlockSection blocks = section.getStore().getComponent(section, BlockSection.getComponentType());
        BlockType block = blocks == null ? null : BlockType.getAssetMap().getAsset(blocks.get(x, y, z));
        return isSoil(block, soil);
    }

    static boolean isSoil(BlockType block, String soil) {
        return block != null && block.getTickProcedure() instanceof SoilSpawnTick spawning
                && spawning.blockTypeId().equals(soil);
    }

    @Override
    public NaturalSoilSites clone() {
        var copy = new NaturalSoilSites();
        copy.sites.putAll(sites);
        copy.recordedColumns.addAll(recordedColumns);
        copy.savedSurveyComplete = savedSurveyComplete;
        return copy;
    }

    private static final class Site {
        private static final BuilderCodec<Site> CODEC = BuilderCodec.builder(Site.class, Site::new)
                .append(new KeyedCodec<>("Soil", Codec.STRING), (site, soil) -> site.soil = soil, site -> site.soil)
                .add()
                .append(new KeyedCodec<>("Blocks", Codec.INT_ARRAY), (site, blocks) -> site.blocks = blocks, site -> site.blocks)
                .add().build();

        private String soil = "";
        private int[] blocks = {};

        private Site() {}

        private Site(String soil, int[] blocks) {
            this.soil = soil;
            this.blocks = blocks;
        }
    }
}
