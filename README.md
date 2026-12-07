# Cursed Soils

Cursed Soils adds two creature-spawning blocks to Hytale 0.7.7. Cursed Soil is violet and attracts monsters. Holy Soil is gold and attracts peaceful animals. Each soil lights up in its own color, and a translucent curtain follows the outside edge of connected blocks of the same type.

## Soils

| Block | Item ID | Natural patch size |
| --- | --- | --- |
| Cursed Soil | `CursedSoils_Cursed` | 10–25 blocks |
| Holy Soil | `CursedSoils_Holy` | 10–20 blocks |

Harvest either soil with a shovel to collect the block.

Natural patches and contaminators clear grass tufts, bushes, flowers, and other low vegetation rooted on the blocks they convert. Contaminators leave the plants' normal drops.

## Soil contaminators

The Cursed Contaminator holds a Hytale Essence of the Void, and the Holy Contaminator holds an Essence of Life tinted gold. Their pedestals glow while charged. Each has its own recipe in the Decorative category of the Farmer's Workbench.

| Block | Recipe | Essence for each charge |
| --- | --- | --- |
| Cursed Contaminator | 8 Cobblestone, 1 Copper Ingot, 10 Essence of the Void | 1 Essence of the Void |
| Holy Contaminator | 8 Cobblestone, 1 Copper Ingot, 1 Greater Essence of Life | 1 Essence of Life |

Each crafted contaminator comes with one charge and starts when there is grass or dirt in range. It converts one block at a time in the ground layer supporting the pedestal, up to three blocks away horizontally. The pedestal's own support stays intact. Press **F** to open the panel, see the number of eligible tiles and the mob list, and use **Turn ON** to spend one matching essence from the central slot. The button requires eligible ground, and the slot keeps its contents when the panel closes. The pedestal goes dark when it finishes. Harvest the converted soil with a shovel.

## Creatures

- **Cursed Soil** spawns Zombies, Skeleton Fighters, Skeleton Archers, Skeleton Mages, Ghouls, Wraiths, Bleached Hounds, Shadow Knights, Cave Spiders, Scorpions, Cobras, and Void Crawlers.
- **Holy Soil** spawns Chickens, Pigs, Sheep, Rabbits, Turkeys, Does, Armadillos, Grizzly Bears, Stags, and Black Wolves. Its bears, stags, and wolves are peaceful variants with the corresponding Hytale loot.

With NPC spawning enabled, each soil in an active chunk tries to spawn a creature every 900 ticks if the space above it is clear and dry. Spawning pauses when 12 creatures from that soil's roster are within 16 blocks. Species limits in the same radius are one Shadow Knight, two Grizzly Bears, and five Black Wolves. Cursed Soil spawns its three skeleton types during daylight, when they carry no torches.

## World generation

Both soils form surface patches on suitable dry terrain as chunks load. In an existing world, the mod checks the proposed site against the original terrain generated from the same seed and skips it if the blocks differ. The world records evaluated chunks so later visits do not recreate harvested patches. Each patch has a face-connected core and can have diagonal tips.

Zone 1 allows up to two patches of each soil per world and records those sites in the world save. In other zones, a 256 × 256 block sector can generate at most one patch. Roughly half of those sectors are eligible, depending on the world seed.
