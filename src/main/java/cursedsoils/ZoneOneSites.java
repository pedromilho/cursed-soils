package cursedsoils;

import com.hypixel.hytale.component.Resource;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;

final class ZoneOneSites implements Resource<ChunkStore> {
    private static final int MAX_PER_SOIL = 2;
    private static final String FILE_NAME = "cursed-soils-zone1.txt";

    private Set<String> sites;

    boolean reserve(Path worldDirectory, String soil, long chunkIndex) throws IOException {
        Path file = worldDirectory.resolve(FILE_NAME);
        load(file);
        String prefix = soil + ":";
        String site = prefix + chunkIndex;
        if (sites.contains(site)) {
            return true;
        }
        if (sites.stream().filter(saved -> saved.startsWith(prefix)).count() >= MAX_PER_SOIL) {
            return false;
        }

        Set<String> updated = new HashSet<>(sites);
        updated.add(site);
        // Reserve the slot before placing blocks so a crash cannot grant a third site.
        Path staged = Files.createTempFile(worldDirectory, "cursed-soils-zone1-", ".tmp");
        try {
            Files.write(staged, updated.stream().sorted().toList());
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            sites = updated;
        } finally {
            Files.deleteIfExists(staged);
        }
        return true;
    }

    boolean recorded(Path worldDirectory, long chunkIndex) throws IOException {
        String suffix = ":" + chunkIndex;
        return reservations(worldDirectory).stream().anyMatch(site -> site.endsWith(suffix));
    }

    Set<String> reservations(Path worldDirectory) throws IOException {
        load(worldDirectory.resolve(FILE_NAME));
        return Set.copyOf(sites);
    }

    private void load(Path file) throws IOException {
        if (sites == null) {
            sites = Files.notExists(file) ? Set.of() : Set.copyOf(Files.readAllLines(file));
        }
    }

    @Override
    public ZoneOneSites clone() {
        var copy = new ZoneOneSites();
        copy.sites = sites == null ? null : Set.copyOf(sites);
        return copy;
    }
}
