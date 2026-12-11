package cursedsoils;

import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.world.chunk.ChunkColumn;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.worldgen.GenerationContext;
import com.hypixel.hytale.server.core.universe.world.worldgen.IWorldGen;
import com.hypixel.hytale.server.core.work.WorkBand;
import com.hypixel.hytale.server.core.work.WorkItem;
import com.hypixel.hytale.server.core.work.WorkScope;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class OriginalTerrain {
    record Area(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

    private final WorkScope scope;

    OriginalTerrain(WorkScope scope) {
        this.scope = scope;
    }

    CompletableFuture<Map<Integer, Holder<ChunkStore>>> generate(IWorldGen generator, int seed, int x, int z,
                                                                 Area area, Ref<ChunkStore> column) {
        int bottom = ChunkUtil.chunkCoordinate(area.minY());
        int top = ChunkUtil.chunkCoordinate(area.maxY());
        // Generate detached data using the active world's provider. These holders are never loaded into the world.
        if (generator instanceof IWorldGen.Cubic cubic) {
            var context = new GenerationContext(column);
            var sections = new ArrayList<CompletableFuture<Holder<ChunkStore>>>(top - bottom + 1);
            for (int y = bottom; y <= top; y++) {
                sections.add(submit(cubic.generate(seed, x, y, z, context)));
            }
            return CompletableFuture.allOf(sections.toArray(CompletableFuture[]::new)).thenApply(ignored -> {
                Map<Integer, Holder<ChunkStore>> result = new HashMap<>();
                for (int i = 0; i < sections.size(); i++) {
                    result.put(bottom + i, sections.get(i).join());
                }
                return result;
            });
        }

        return submit(generator.generate(seed, ChunkUtil.indexChunk(x, z), x, z)).thenApply(generated -> {
            var generatedColumn = generated.toHolder().getComponent(ChunkColumn.getComponentType());
            var sections = generatedColumn.getSectionHolders();
            Map<Integer, Holder<ChunkStore>> result = new HashMap<>();
            for (int y = Math.max(bottom, 0); y <= Math.min(top, sections.length - 1); y++) {
                result.put(y, sections[y]);
            }
            return result;
        });
    }

    private <T> CompletableFuture<T> submit(WorkItem<T> work) {
        work.setPriority(WorkBand.LOW, WorkItem.LOWEST_PRIORITY_COST);
        return scope.submit(work);
    }

    static boolean matches(ChunkStore chunks, Area area, Map<Integer, Holder<ChunkStore>> original) {
        int first = ChunkUtil.chunkCoordinate(area.minY());
        int last = ChunkUtil.chunkCoordinate(area.maxY());
        for (int sectionY = first; sectionY <= last; sectionY++) {
            var baseline = original.get(sectionY);
            Ref<ChunkStore> live = chunks.getChunkSectionReference(
                    ChunkUtil.chunkCoordinate(area.minX()), sectionY, ChunkUtil.chunkCoordinate(area.minZ()));
            if (baseline == null || live == null || !live.isValid()) {
                return false;
            }
            BlockSection expected = baseline.getComponent(BlockSection.getComponentType());
            BlockSection actual = live.getStore().getComponent(live, BlockSection.getComponentType());
            FluidSection expectedFluid = baseline.getComponent(FluidSection.getComponentType());
            FluidSection actualFluid = live.getStore().getComponent(live, FluidSection.getComponentType());
            int minY = Math.max(area.minY(), ChunkUtil.minBlock(sectionY));
            int maxY = Math.min(area.maxY(), ChunkUtil.minBlock(sectionY + 1) - 1);
            if (actual == null || !matchesSection(area, minY, maxY, expected, actual, expectedFluid, actualFluid)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesSection(Area area, int minY, int maxY, BlockSection expected, BlockSection actual,
                                          FluidSection expectedFluid, FluidSection actualFluid) {
        for (int y = minY; y <= maxY; y++) {
            for (int z = area.minZ(); z <= area.maxZ(); z++) {
                for (int x = area.minX(); x <= area.maxX(); x++) {
                    int i = ChunkUtil.indexBlock(x, y, z);
                    // The legacy generator leaves the BlockSection out of all-air holders.
                    int originalBlock = expected == null ? 0 : expected.get(i);
                    if (actual.get(i) != originalBlock || (originalBlock != 0 && !samePlacement(i, expected, actual))
                            || fluidId(actualFluid, i) != fluidId(expectedFluid, i)
                            || fluidLevel(actualFluid, i) != fluidLevel(expectedFluid, i)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean samePlacement(int i, BlockSection expected, BlockSection actual) {
        return actual.getFiller(i) == expected.getFiller(i) && actual.getRotationIndex(i) == expected.getRotationIndex(i);
    }

    private static int fluidId(FluidSection section, int i) {
        return section == null ? 0 : section.getFluidId(i);
    }

    private static int fluidLevel(FluidSection section, int i) {
        return section == null ? 0 : section.getFluidLevel(i);
    }
}
