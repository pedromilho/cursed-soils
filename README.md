# Cursed Soils

Cursed Soils adds two creature-spawning blocks to Hytale 0.7.7. Cursed Soil is violet and attracts monsters. Holy Soil is gold and attracts peaceful animals. Each soil lights up in its own color, and a translucent curtain follows the outside edge of connected blocks of the same type.

## Soils

| Block | Item ID | Recipe for four blocks | Natural patch size |
| --- | --- | --- | --- |
| Cursed Soil | `CursedSoils_Cursed` | 4 Dirt and 1 Essence of the Void | 10–25 blocks |
| Holy Soil | `CursedSoils_Holy` | 4 Dirt and 1 Essence of Life | 10–20 blocks |

Both recipes are in the Decorative category of the Farmer's Workbench. Harvest either soil with a shovel to collect the block.

## Creatures

- **Cursed Soil** spawns Zombies, Skeleton Fighters, Skeleton Archers, Skeleton Mages, Ghouls, Wraiths, Bleached Hounds, Shadow Knights, Cave Spiders, Scorpions, Cobras, and Void Crawlers.
- **Holy Soil** spawns Chickens, Pigs, Sheep, Rabbits, Turkeys, Does, Armadillos, Grizzly Bears, Stags, and Black Wolves. Its bears, stags, and wolves are peaceful variants with the corresponding Hytale loot.

With NPC spawning enabled, each soil in an active chunk tries to spawn a creature every 900 ticks if the space above it is clear and dry. Spawning pauses when 12 creatures from that soil's roster are within 16 blocks. Species limits in the same radius are one Shadow Knight, two Grizzly Bears, and five Black Wolves. Cursed Soil spawns its three skeleton types during daylight, when they carry no torches.

## World generation

Both soils form surface patches on suitable dry terrain in newly generated chunks. Each patch has a face-connected core and can have diagonal tips.

Zone 1 allows up to two patches of each soil per world and records those sites in the world save. In other zones, a 256 × 256 block sector can generate at most one patch. Roughly half of those sectors are eligible, depending on the world seed.
