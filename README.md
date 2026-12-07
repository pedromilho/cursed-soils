# Cursed Soils

Cursed Soils adds two creature-spawning blocks to **Hytale 0.7.7**. Cursed Soil is violet and attracts monsters. Holy Soil is gold and attracts peaceful animals. You can collect both soils from natural patches or make more with craftable contaminators.

[Latest release](https://github.com/pedromilho/cursed-soils/releases/latest)

## Soils

| Block | Creatures | Natural patch size | Item ID |
| --- | --- | --- | --- |
| Cursed Soil | Hostile creatures | 10–25 blocks | `CursedSoils_Cursed` |
| Holy Soil | Peaceful animals | 10–20 blocks | `CursedSoils_Holy` |

Break either soil to collect the block. Natural, converted, and player-placed soil follow the same spawning rules.

Each soil emits light in its own color. The light gets stronger when blocks of the same type share a face. A translucent curtain follows exposed outer edges and fades upward, giving a connected patch a continuous border. The surface keeps a steady brightness in shade.

Natural patches and contaminators clear grass tufts, bushes, flowers, and other low vegetation rooted on the blocks they convert. Contaminators leave the plants' normal drops.

## Creatures

- **Cursed Soil** spawns Zombies, Skeleton Fighters, Skeleton Archers, Skeleton Mages, Ghouls, Wraiths, Bleached Hounds, Shadow Knights, Cave Spiders, Scorpions, Cobras, and Void Crawlers.
- **Holy Soil** spawns Chickens, Pigs, Sheep, Rabbits, Turkeys, Does, Armadillos, Grizzly Bears, Stags, and Black Wolves. Its bears, stags, and wolves are peaceful variants with the corresponding Hytale loot.

### Spawn rules

Each soil in an active chunk tries to spawn a creature every 900 ticks. The space above the block must be clear and dry, and the creature needs room to fit. When several nearby tiles of the same type are ready, a short cooldown spaces out successful spawns.

Spawning pauses when 12 living creatures from that soil's roster are within 16 blocks of the spawn point. The following species have their own limits in that same radius.

| Soil | Creature | Local limit |
| --- | --- | ---: |
| Cursed | Shadow Knight | 1 |
| Holy | Grizzly Bear | 2 |
| Holy | Black Wolf | 5 |

Nearby wild grizzly bears and black wolves also count toward their species limits. The Cursed Soil's Skeleton Fighter, Skeleton Archer, and Skeleton Mage are eligible during daylight, when they carry no torches.

## Soil contaminators

Both contaminators are crafted in the **Decorative** category of the **Farmer's Workbench**. The Cursed Contaminator holds an Essence of the Void, and the Holy Contaminator holds an Essence of Life tinted gold.

| Block | Crafting ingredients | Essence for each recharge |
| --- | --- | --- |
| Cursed Contaminator | 8 Cobblestone, 1 Copper Ingot, 10 Essence of the Void | 1 Essence of the Void |
| Holy Contaminator | 8 Cobblestone, 1 Copper Ingot, 1 Greater Essence of Life | 1 Essence of Life |

### Charging and using the panel

Each crafted contaminator comes with one charge. Once placed, it starts on its own when grass or dirt is in range. On unsuitable ground it holds the charge until eligible terrain becomes available.

Press **F** to open the panel. It shows the matching essence, how many blocks are eligible for conversion, and which creatures the resulting soil can spawn. Drag a stack of matching essence into the central slot. With at least one eligible tile in range, **Turn ON** spends one essence to start the conversion. The remaining essence stays in the slot when the panel closes.

### Conversion area

The pedestal converts grass and dirt in a **three-block horizontal radius**, on the ground layer immediately beneath it. Its own support stays intact, leaving up to **28 tiles** per charge. Conversion starts with the closest eligible tiles and advances one block every 20 ticks. The pedestal glows during conversion and goes dark when it finishes.

## World generation

Both soils form surface patches on suitable dry terrain as chunks load. Each patch has a core of blocks connected side by side and can have diagonal tips.

### New and existing worlds

Patches can appear in newly generated chunks and in chunks from an existing save. For an already generated chunk, the mod checks the proposed site against the original terrain generated from the same seed. A patch can form there while the checked area still matches the original terrain. The world records evaluated chunks so harvested patches stay harvested on later visits.

### Patch frequency

- **Zone 1** allows up to two patches of each soil per world. The world save records those sites.
- **Other zones** can generate up to one patch per 256 × 256 block sector. The world seed determines which sectors are eligible, with about half passing that check before terrain suitability is considered.
