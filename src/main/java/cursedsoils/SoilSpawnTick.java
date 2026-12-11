package cursedsoils;

import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.codecs.EnumCodec;
import com.hypixel.hytale.codec.validation.Validators;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Resource;
import com.hypixel.hytale.component.ResourceType;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.spatial.SpatialResource;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.server.core.asset.type.blocktick.BlockTickStrategy;
import com.hypixel.hytale.server.core.asset.type.blocktick.config.TickProcedure;
import com.hypixel.hytale.server.core.modules.entity.EntityModule;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.modules.time.WorldTimeResource;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.NPCPlugin;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import com.hypixel.hytale.server.spawning.SpawnTestResult;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.joml.Vector3d;

final class SoilSpawnTick extends TickProcedure {
    private static final int ATTEMPT_INTERVAL_TICKS = 900;
    private static final int VISUAL_RECHECK_INTERVAL_TICKS = 30;
    private static final int LOCAL_COOLDOWN_TICKS = 90;
    private static final int LOCAL_RADIUS = 16;
    private static final int LOCAL_LIMIT = 12;
    private static final String SHADOW_KNIGHT = "Shadow_Knight";
    private static final String GRIZZLY_BEAR = "CursedSoils_GrizzlyBear";
    private static final String BLACK_WOLF = "CursedSoils_BlackWolf";
    private static final Set<String> NIGHT_TORCH_ROLES = Set.of("Skeleton_Fighter", "Skeleton_Archer", "Skeleton_Mage");
    // Match the daytime window used by Hytale's Component_Sensor_Day for off-hand equipment.
    private static final double TORCH_FREE_START = 6.01 / WorldTimeResource.HOURS_PER_DAY;
    private static final double TORCH_FREE_END = 17.99 / WorldTimeResource.HOURS_PER_DAY;
    private final ResourceType<EntityStore, RecentSpawns> recentSpawnsType;
    private Soil soil;

    private enum Soil {
        Cursed("CursedSoils_Cursed", List.of(
                "Zombie", "Skeleton_Fighter", "Skeleton_Archer", "Skeleton_Mage",
                "Ghoul", "Wraith", "Hound_Bleached", SHADOW_KNIGHT,
                "Spider_Cave", "Scorpion", "Snake_Cobra", "Crawler_Void"), Map.of(SHADOW_KNIGHT, 1)),
        Holy("CursedSoils_Holy", List.of(
                "Chicken", "Pig", "Sheep", "Rabbit", "Turkey", "Deer_Doe", "Armadillo",
                GRIZZLY_BEAR, "CursedSoils_Stag", BLACK_WOLF), Map.of(GRIZZLY_BEAR, 2, BLACK_WOLF, 5));

        private final String blockTypeId;
        private final List<String> roles;
        private final Map<String, Integer> roleLimits;

        Soil(String blockTypeId, List<String> roles, Map<String, Integer> roleLimits) {
            this.blockTypeId = blockTypeId;
            this.roles = roles;
            this.roleLimits = roleLimits;
        }
    }

    private SoilSpawnTick(ResourceType<EntityStore, RecentSpawns> recentSpawnsType) {
        this.recentSpawnsType = recentSpawnsType;
    }

    static BuilderCodec<SoilSpawnTick> codec(ResourceType<EntityStore, RecentSpawns> recentSpawnsType) {
        return BuilderCodec.builder(SoilSpawnTick.class, () -> new SoilSpawnTick(recentSpawnsType), BASE_CODEC)
                .append(new KeyedCodec<>("Soil", new EnumCodec<>(Soil.class)),
                        (procedure, soil) -> procedure.soil = soil, procedure -> procedure.soil)
                .addValidator(Validators.nonNull())
                .add()
                .build();
    }

    @Override
    public BlockTickStrategy onTick(CommandBuffer<ChunkStore> commands, Ref<ChunkStore> section,
                                    int x, int y, int z, int blockId) {
        World world = commands.getExternalData().getWorld();
        // Distribute adjacent blocks across ticks without storing a timer for each block.
        int phase = Math.floorMod((x * 734287) ^ (y * 912931) ^ (z * 19349663), ATTEMPT_INTERVAL_TICKS);
        long tick = world.getTick();
        boolean checkVisuals = tick % VISUAL_RECHECK_INTERVAL_TICKS == phase % VISUAL_RECHECK_INTERVAL_TICKS;
        boolean attemptSpawn = tick % ATTEMPT_INTERVAL_TICKS == phase && world.getWorldConfig().isSpawningNPC();
        if (checkVisuals || attemptSpawn) {
            commands.run(store -> {
                if (!section.isValid()) {
                    return;
                }
                BlockSection blocks = store.getComponent(section, BlockSection.getComponentType());
                if (blocks == null || blocks.get(x, y, z) != blockId) {
                    return;
                }
                if (checkVisuals) {
                    SoilVisuals.refresh(section, blocks, x, y, z);
                }
                if (attemptSpawn) {
                    trySpawn(store, x, y, z);
                }
            });
        }
        return BlockTickStrategy.CONTINUE;
    }

    String blockTypeId() {
        return soil.blockTypeId;
    }

    List<String> mobNames() {
        return soil.roles.stream().map(role -> switch (role) {
            case "Hound_Bleached" -> "Bleached Hound";
            case "Spider_Cave" -> "Cave Spider";
            case "Snake_Cobra" -> "Cobra";
            case "Crawler_Void" -> "Void Crawler";
            case "Deer_Doe" -> "Doe";
            case GRIZZLY_BEAR -> "Grizzly Bear";
            case "CursedSoils_Stag" -> "Stag";
            case BLACK_WOLF -> "Black Wolf";
            default -> role.replace('_', ' ');
        }).toList();
    }

    private void trySpawn(Store<ChunkStore> chunks, int x, int y, int z) {
        World world = chunks.getExternalData().getWorld();
        Vector3d position = new Vector3d(x + 0.5, y + 1, z + 0.5);
        if (!SoilVisuals.isDryAir(chunks.getExternalData(), x, y + 1, z)) {
            return;
        }

        Store<EntityStore> entities = world.getEntityStore().getStore();
        RecentSpawns recentSpawns = entities.getResource(recentSpawnsType);
        long tick = world.getTick();
        if (recentSpawns.hasNearby(soil, position, tick)) {
            return;
        }

        List<String> roles = availableRoles(entities, position);
        if (roles.isEmpty()) {
            return;
        }

        ThreadLocalRandom random = ThreadLocalRandom.current();
        String role = roles.get(random.nextInt(roles.size()));
        Rotation3f rotation = new Rotation3f(0, random.nextFloat() * (float) (2 * Math.PI), 0);
        if (NPCPlugin.get().spawnNPCWithSpaceValidation(entities, role, null, position, rotation) == SpawnTestResult.TEST_OK) {
            recentSpawns.spawns.addLast(new RecentSpawn(soil, position, tick));
        }
    }

    private List<String> availableRoles(Store<EntityStore> entities, Vector3d position) {
        var spatial = entities.getResource(EntityModule.get().getEntitySpatialResourceType());
        List<Ref<EntityStore>> nearby = SpatialResource.getThreadLocalReferenceList();
        spatial.getSpatialStructure().collect(position, LOCAL_RADIUS, nearby);
        Map<String, Integer> roleCounts = new HashMap<>();
        int count = 0;
        for (Ref<EntityStore> ref : nearby) {
            if (!ref.isValid()) {
                continue;
            }
            NPCComponent npc = entities.getComponent(ref, NPCComponent.getComponentType());
            if (npc == null) {
                continue;
            }
            String role = npc.getRoleName();
            if (role == null) {
                continue;
            }
            boolean inRoster = soil.roles.contains(role);
            // The original bear and wolf count toward the caps for their Holy Soil variants.
            String limitedRole = switch (role) {
                case "Bear_Grizzly" -> GRIZZLY_BEAR;
                case "Wolf_Black" -> BLACK_WOLF;
                default -> role;
            };
            boolean hasRoleLimit = soil.roleLimits.containsKey(limitedRole);
            if ((!inRoster && !hasRoleLimit) || entities.getComponent(ref, DeathComponent.getComponentType()) != null) {
                continue;
            }
            TransformComponent transform = entities.getComponent(ref, TransformComponent.getComponentType());
            if (transform == null || transform.getPosition().distanceSquared(position) > LOCAL_RADIUS * LOCAL_RADIUS) {
                continue;
            }
            if (inRoster && ++count == LOCAL_LIMIT) {
                return List.of();
            }
            if (hasRoleLimit) {
                roleCounts.merge(limitedRole, 1, Integer::sum);
            }
        }
        boolean excludeTorchRoles = soil == Soil.Cursed && !entities.getResource(WorldTimeResource.getResourceType())
                .isScaledDayTimeWithinRange(TORCH_FREE_START, TORCH_FREE_END);
        if (roleCounts.isEmpty() && !excludeTorchRoles) {
            return soil.roles;
        }
        return soil.roles.stream()
                .filter(role -> !excludeTorchRoles || !NIGHT_TORCH_ROLES.contains(role))
                .filter(role -> roleCounts.getOrDefault(role, 0) < soil.roleLimits.getOrDefault(role, LOCAL_LIMIT))
                .toList();
    }

    private record RecentSpawn(Soil soil, Vector3d position, long tick) {}

    static final class RecentSpawns implements Resource<EntityStore> {
        private final ArrayDeque<RecentSpawn> spawns = new ArrayDeque<>();

        boolean hasNearby(Soil soil, Vector3d position, long tick) {
            // A spatial index can lag behind new entities until the next world tick.
            while (!spawns.isEmpty() && tick - spawns.getFirst().tick() >= LOCAL_COOLDOWN_TICKS) {
                spawns.removeFirst();
            }
            for (RecentSpawn spawn : spawns) {
                if (spawn.soil() == soil && spawn.position().distanceSquared(position) <= LOCAL_RADIUS * LOCAL_RADIUS) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public RecentSpawns clone() {
            RecentSpawns copy = new RecentSpawns();
            copy.spawns.addAll(spawns);
            return copy;
        }
    }
}
