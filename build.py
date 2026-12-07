import argparse
from copy import deepcopy
import json
import math
from io import BytesIO
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

from PIL import Image, ImageColor, ImageDraw, ImageEnhance


ROOT = Path(__file__).resolve().parent
SOURCE = ROOT / "src" / "main"
OUTPUT = ROOT / "build" / "CursedSoils.jar"
CONTAMINATOR_CATEGORY_ICON = "Icons/CraftingCategories/CursedSoils/Contaminators.png"

SOILS = {
    "Cursed": {
        "grass": "Deep",
        "surface_brightness": 0.85,
        "edge_light": "#a363cb",
        "foliage": [(10, "#130b1d"), (78, "#261035"), (99, "#592575"), (112, "#863aa7"), (132, "#c175cb")],
        "earth": [(10, "#100e18"), (63, "#1e172a"), (87, "#352541"), (105, "#4b3358"), (127, "#6b4974")],
    },
    "Holy": {
        "grass": "Sunny",
        "surface_brightness": 0.77,
        "edge_light": "#dbaa66",
        "foliage": [(20, "#4b3827"), (85, "#8b693f"), (111, "#bc904d"), (130, "#e7c579"), (152, "#fff4cc")],
        "earth": [(10, "#241d1a"), (62, "#5f4933"), (88, "#8f714e"), (104, "#ab8c63"), (127, "#d3b485")],
    },
}


def color_ramp(stops):
    ramp = []
    for (start, first), (end, last) in zip(stops, stops[1:]):
        left, right = ImageColor.getrgb(first), ImageColor.getrgb(last)
        if not ramp:
            ramp.extend([left] * start)
        for shade in range(start, end):
            fraction = (shade - start) / (end - start)
            ramp.append(tuple(round(a + (b - a) * fraction) for a, b in zip(left, right)))
    ramp.extend([ImageColor.getrgb(stops[-1][1])] * (256 - len(ramp)))
    return ramp


def recolor(assets, path, foliage, earth, *, brightness=1.0):
    with Image.open(BytesIO(assets.read("Common/" + path))) as original:
        image = original.convert("RGBA")

    pixels = []
    for red, green, blue, alpha in image.get_flattened_data():
        shade = round((25 * red + 65 * green + 10 * blue) / 100)
        ramp = foliage if green > red else earth
        pixels.append((*ramp[shade], alpha) if alpha else (0, 0, 0, 0))
    image.putdata(pixels)
    if brightness != 1.0:
        image = ImageEnhance.Brightness(image).enhance(brightness)

    output = BytesIO()
    image.save(output, format="PNG")
    return output.getvalue()


def build_textures(assets, jar):
    for name, soil in SOILS.items():
        foliage, earth = color_ramp(soil["foliage"]), color_ramp(soil["earth"])
        grass = "Soil_Grass_" + soil["grass"]
        faces = {
            "Top": grass,
            "Side": grass + "_Side",
            "Bottom": "Soil_Dirt",
            "Transition": "Transition_Soil_Dirt",
        }
        for face, source in faces.items():
            texture = recolor(assets, f"BlockTextures/{source}.png", foliage, earth,
                              brightness=soil["surface_brightness"])
            jar.writestr(f"Common/BlockTextures/CursedSoils/{name}_{face}.png", texture)
        icon = recolor(assets, f"Icons/ItemsGenerated/{grass}.png", foliage, earth)
        jar.writestr(f"Common/Icons/ItemsGenerated/CursedSoils/{name}.png", icon)

    build_contaminator_textures(assets, jar)
    build_contaminator_model(assets, jar)


def build_contaminator_textures(assets, jar):
    metal = color_ramp([(0, "#171a25"), (85, "#252b3c"), (150, "#3b465c"), (255, "#606c83")])
    base = recolor(assets, "BlockTextures/Rock_Stone.png", metal, metal)
    violet, gold = "#c67df1", "#ffd889"
    colors = {
        "": (violet, gold),
        "_Cursed": (violet, violet),
        "_Holy": (gold, gold),
    }
    for state, (left, right) in colors.items():
        for face in ("Top", "Side"):
            with Image.open(BytesIO(base)) as stone:
                image = stone.copy()
            draw = ImageDraw.Draw(image)
            draw.rectangle((1, 1, 30, 30), outline="#141620", width=2)
            draw.line((3, 3, 28, 3, 28, 5), fill="#7b8494")
            draw.line((3, 4, 3, 28, 27, 28), fill="#4f5a71")
            if face == "Top":
                draw.rectangle((6, 6, 25, 25), outline="#121319", width=2)
                draw.line((7, 7, 24, 7, 24, 24), fill="#53637c")
                draw.polygon([(15, 8), (23, 15), (15, 23), (8, 15)], fill="#161824")
                draw.polygon([(15, 10), (15, 21), (10, 15)], fill=left)
                draw.polygon([(16, 10), (21, 15), (16, 21)], fill=right)
                draw.rectangle((15, 14, 16, 16), fill="#ffeedc")
                for point in ((7, 7), (24, 7), (7, 24), (24, 24)):
                    draw.point(point, fill="#b68b67")
            else:
                draw.rectangle((6, 11, 25, 20), fill="#171923", outline="#4c5369")
                draw.line((8, 15, 15, 15), fill=left, width=2)
                draw.line((16, 15, 23, 15), fill=right, width=2)
                draw.rectangle((9, 8, 10, 9), fill="#a58467")
                draw.rectangle((21, 22, 22, 23), fill="#a58467")
            output = BytesIO()
            image.save(output, format="PNG")
            jar.writestr(f"Common/BlockTextures/CursedSoils/Contaminator{state}_{face}.png", output.getvalue())
            if face == "Top" and not state:
                icon = Image.new("RGBA", (64, 64))
                icon.paste(image.resize((54, 54), Image.Resampling.NEAREST), (5, 5))
                output = BytesIO()
                icon.save(output, format="PNG")
                jar.writestr(f"Common/Icons/ItemsGenerated/CursedSoils/Contaminator{state}.png", output.getvalue())


def build_contaminator_model(assets, jar):
    parts = [
        ("StoneBase", (0, 2, 0), (28, 4, 28), 0),
        ("LowerBand", (0, 5, 0), (30, 2, 30), 32),
        ("Pedestal", (0, 8, 0), (22, 4, 22), 0),
        ("Mount", (0, 11, 0), (20, 2, 20), 64),
    ]
    for i, (x, z) in enumerate(((-11, -11), (-11, 11), (11, -11), (11, 11)), start=1):
        parts.append((f"Support{i}", (x, 10, z), (3, 10, 3), 64))
        parts.append((f"Cap{i}", (x, 15, z), (4, 2, 4), 32))

    identity = {"x": 0, "y": 0, "z": 0, "w": 1}
    axes = ("x", "y", "z")
    faces = ("front", "back", "right", "left", "top", "bottom")
    pedestal = []
    for i, (name, position, size, tile) in enumerate(parts, start=1):
        pedestal.append({
            "id": str(i),
            "name": name,
            "position": dict(zip(axes, position)),
            "orientation": identity,
            "shape": {
                "type": "box",
                "offset": dict.fromkeys(axes, 0),
                "stretch": dict.fromkeys(axes, 1),
                "settings": {"isPiece": False, "size": dict(zip(axes, size))},
                "textureLayout": {
                    face: {
                        "offset": {"x": tile, "y": 0},
                        "mirror": {"x": False, "y": False},
                        "angle": 0,
                    }
                    for face in faces
                },
                "unwrapMode": "custom",
                "visible": True,
                "doubleSided": False,
                "shadingMode": "standard",
            },
        })

    essence_items = {}
    for name, essence in (("Cursed", "Void"), ("Holy", "Life")):
        essence_items[name] = json.loads(assets.read(f"Server/Item/Items/Ingredient/Ingredient_{essence}_Essence.json"))
    essence_model = json.loads(assets.read("Common/" + essence_items["Cursed"]["Model"]))
    # Mount the native visible shapes directly on the pedestal in place of the item's hand pivot.
    essence_shapes = essence_model["nodes"][0]["children"][0]["children"]
    atlas_origin = (96, 32)
    for active in (False, True):
        shapes = deepcopy(essence_shapes)
        for i, node in enumerate(shapes, start=len(pedestal) + 1):
            node["id"] = str(i)
            node["position"]["y"] += 22
            shape = node["shape"]
            # Stretch the geometry without changing the face sizes used by the native UVs.
            shape["stretch"] = dict.fromkeys(axes, 0.72)
            if not active:
                shape["shadingMode"] = "standard"
            for uv in shape["textureLayout"].values():
                uv["offset"]["x"] += atlas_origin[0]
                uv["offset"]["y"] += atlas_origin[1]
        state = "_Active" if active else ""
        jar.writestr(f"Common/Blocks/CursedSoils/Contaminator_Model{state}.blockymodel",
                     json.dumps({"nodes": pedestal + shapes, "format": "prop", "lod": essence_model["lod"]}))
        hand_pivot = deepcopy(essence_model["nodes"][0])
        grip = hand_pivot["children"][0]
        grip["id"] = str(len(pedestal) + len(shapes) + 1)
        # Local +Y extends away from the palm in the single-handed Item pose.
        grip["position"]["y"] = 11
        grip["children"] = pedestal + shapes
        jar.writestr(f"Common/Items/CursedSoils/Contaminator_Held{state}.blockymodel",
                     json.dumps({"nodes": [hand_pivot], "lod": essence_model["lod"]}))

    minerals = (
        [(0, "#161820"), (96, "#34394a"), (164, "#555b6c"), (255, "#777e8d")],
        [(0, "#2d1922"), (96, "#67404a"), (164, "#a37157"), (255, "#dfaa75")],
        [(0, "#301b1b"), (96, "#814a36"), (164, "#bf8254"), (255, "#edbd80")],
    )
    foundation = Image.new("RGBA", (128, 64), "#171a25")
    for i, ramp in enumerate(minerals):
        colors = color_ramp(ramp)
        with Image.open(BytesIO(recolor(assets, "BlockTextures/Rock_Stone.png", colors, colors))) as tile:
            foundation.paste(tile, (i * 32, 0))

    gold = color_ramp([(0, "#26180f"), (82, "#674018"), (145, "#b8792e"), (205, "#ffce65"), (255, "#fff7d6")])
    for name, item in essence_items.items():
        texture = recolor(assets, item["Texture"], gold, gold) if name == "Holy" else assets.read("Common/" + item["Texture"])
        with Image.open(BytesIO(texture)) as source:
            essence_texture = source.convert("RGBA")
        for active in (False, True):
            atlas = foundation.copy()
            texture = essence_texture if active else ImageEnhance.Brightness(essence_texture).enhance(0.65)
            atlas.paste(texture, atlas_origin)
            data = BytesIO()
            atlas.save(data, format="PNG")
            state = "_Active" if active else ""
            jar.writestr(f"Common/Blocks/CursedSoils/Contaminator_{name}_Model{state}.png", data.getvalue())
            held_atlas = Image.new("RGBA", (128, 128))
            held_atlas.paste(atlas, (0, 0))
            data = BytesIO()
            held_atlas.save(data, format="PNG")
            jar.writestr(f"Common/Items/CursedSoils/Contaminator_{name}_Held{state}.png", data.getvalue())

        icon = Image.new("RGBA", (64, 64))
        draw = ImageDraw.Draw(icon)
        draw.polygon([(6, 42), (31, 31), (56, 42), (56, 49), (31, 60), (6, 49)], fill="#252635")
        draw.polygon([(31, 53), (56, 42), (56, 49), (31, 60)], fill="#42475a")
        draw.polygon([(6, 42), (31, 31), (56, 42), (31, 53)], fill="#586075")
        draw.line((6, 45, 31, 56, 56, 45), fill="#b98059", width=2)
        draw.polygon([(15, 39), (31, 32), (47, 39), (31, 46)], fill="#9f684a")
        for x, y in ((15, 40), (46, 40)):
            draw.line((x, y, x, y - 9), fill="#c28962", width=3)
        pixels = recolor(assets, item["Icon"], gold, gold) if name == "Holy" else assets.read("Common/" + item["Icon"])
        with Image.open(BytesIO(pixels)) as source:
            essence_icon = source.convert("RGBA")
        essence_icon = essence_icon.crop(essence_icon.getbbox())
        icon.alpha_composite(essence_icon, ((64 - essence_icon.width) // 2, 6))
        data = BytesIO()
        icon.save(data, format="PNG")
        thumbnail = data.getvalue()
        jar.writestr(f"Common/Icons/ItemsGenerated/CursedSoils/Contaminator_{name}.png", thumbnail)
        if name == "Cursed":
            jar.writestr("Common/" + CONTAMINATOR_CATEGORY_ICON, thumbnail)


def write_edge_texture(jar, path, color):
    # Model units are 32 per block. Fill one 32 x 36 UV rectangle.
    width, height = 32, 36
    curtain = Image.new("RGBA", (width, 64))
    tint = ImageColor.getrgb(color)
    pixels = []
    for row in range(height):
        elevation = 1 - row / (height - 1)
        # A thin bright base gives way to a translucent veil toward the top.
        glow = 0.34 * (1 - elevation) ** 2.2 + 0.10 * math.exp(-elevation / 0.042)
        for column in range(width):
            angle = math.tau * column / (width - 1)
            ripple = (math.sin(5 * angle) + 0.45 * math.sin(11 * angle + 2 * elevation)) / 1.45
            alpha = round(255 * glow * (0.9 + 0.1 * ripple))
            pixels.append((*tint, alpha))
    gradient = Image.new("RGBA", (width, height))
    gradient.putdata(pixels)
    curtain.paste(gradient, (0, 0))
    output = BytesIO()
    curtain.save(output, format="PNG")
    jar.writestr("Common/" + path, output.getvalue())


def write_edge_models(jar):
    # Match SoilVisuals.FACE_NEIGHBORS. Each bit represents one horizontal face.
    faces = ((15.95, 0, "+X"), (-15.95, 0, "-X"), (0, 15.95, "+Z"), (0, -15.95, "-Z"))
    for mask in range(1, 16):
        nodes = []
        for face, (x, z, normal) in enumerate(faces):
            if not mask & (1 << face):
                continue
            nodes.append({
                "id": str(face + 1),
                "name": "Edge_" + normal,
                "position": {"x": x, "y": 50, "z": z},
                "orientation": {"x": 0, "y": 0, "z": 0, "w": 1},
                "shape": {
                    "type": "quad",
                    "offset": {"x": 0, "y": 0, "z": 0},
                    "stretch": {"x": 1, "y": 1, "z": 1},
                    "settings": {"isPiece": False, "size": {"x": 32, "y": 36}, "normal": normal},
                    "textureLayout": {
                        "front": {
                            "offset": {"x": 0, "y": 0},
                            "mirror": {"x": False, "y": False},
                            "angle": 0,
                            "transparent": True,
                        }
                    },
                    "unwrapMode": "custom",
                    "visible": True,
                    "doubleSided": True,
                    "shadingMode": "fullbright",
                },
            })
        jar.writestr(f"Common/Blocks/CursedSoils/EdgeCurtain_{mask}.blockymodel",
                     json.dumps({"nodes": nodes, "format": "prop", "lod": "auto"}))


def write_soil_item(file, jar, resource_path, name):
    item = json.loads(file.read_text(encoding="utf-8"))
    states = item["BlockType"]["State"]["Definitions"]
    texture = f"Blocks/CursedSoils/{name}_EdgeLight.png"
    write_edge_texture(jar, texture, SOILS[name]["edge_light"])

    for mask in range(1, 16):
        states[f"Edges{mask}"] = {
            "DrawType": "CubeWithModel",
            "CustomModel": f"Blocks/CursedSoils/EdgeCurtain_{mask}.blockymodel",
            "CustomModelTexture": [{"Texture": texture, "Weight": 1}],
            "RequiresAlphaBlending": True,
            **(states["Grouped"] if mask != 15 else {}),
        }
    states["GroupedEdges15"] = {**states["Edges15"], **states["Grouped"]}
    jar.writestr(resource_path, json.dumps(item, ensure_ascii=False, indent=2))


def write_farming_bench(assets, jar):
    path = "Server/Item/Items/Bench/Bench_Farming.json"
    item = json.loads(assets.read(path))
    item["BlockType"]["Bench"]["Categories"].append({
        "Id": "CursedSoils_Contaminators",
        "Icon": CONTAMINATOR_CATEGORY_ICON,
        "Name": "server.cursedsoils.bench.contaminators",
    })
    jar.writestr(path, json.dumps(item, indent=2))


def write_contaminator_items(file, jar, resource_path):
    empty = json.loads(file.read_text(encoding="utf-8"))
    recipe = empty.pop("Recipe")
    charged_id = file.stem + "_Charged"
    block = empty["BlockType"]
    active = block["State"]["Definitions"]["Active"]
    ready = {key: deepcopy(value) for key, value in block.items() if key != "State"}
    ready["TickProcedure"] = {**active["TickProcedure"], "InitialCharge": True}
    ready["Gathering"]["Breaking"]["ItemId"] = charged_id
    charged = {
        **empty,
        "TranslationProperties": {
            "Name": f"server.items.{charged_id}.name",
            "Description": f"server.items.{charged_id}.description",
        },
        "Model": empty["Model"].removesuffix(".blockymodel") + "_Active.blockymodel",
        "Texture": empty["Texture"].removesuffix(".png") + "_Active.png",
        "Recipe": recipe,
        "BlockType": ready,
    }
    empty["Variant"] = True
    jar.writestr(resource_path, json.dumps(empty, indent=2))
    jar.writestr(resource_path.removesuffix(".json") + "_Charged.json", json.dumps(charged, indent=2))


def main():
    parser = argparse.ArgumentParser(description="Compile Cursed Soils using a local Hytale installation.")
    parser.add_argument("game_dir", type=Path, help="Game package directory containing Assets.zip and Server/")
    args = parser.parse_args()
    assets_path = args.game_dir / "Assets.zip"
    server_path = args.game_dir / "Server" / "HytaleServer.jar"
    for path in (assets_path, server_path):
        if not path.is_file():
            parser.error(f"Arquivo não encontrado: {path}")

    soil_items = {f"Server/Item/Items/CursedSoils/CursedSoils_{name}.json": name for name in SOILS}
    contaminator_items = {f"Server/Item/Items/CursedSoils/CursedSoils_Contaminator_{name}.json" for name in SOILS}
    OUTPUT.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUTPUT.parent) as temp:
        staging = Path(temp)
        classes = staging / "classes"
        classes.mkdir()
        sources = sorted((SOURCE / "java").rglob("*.java"))
        subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-cp", str(server_path),
                        "-d", str(classes), *map(str, sources)], check=True)
        jar_path = staging / OUTPUT.name
        with ZipFile(jar_path, "w") as jar, ZipFile(assets_path) as assets:
            for directory in (classes, SOURCE / "resources"):
                for file in sorted(directory.rglob("*")):
                    if file.is_file():
                        resource_path = file.relative_to(directory).as_posix()
                        name = soil_items.get(resource_path)
                        if name is not None:
                            write_soil_item(file, jar, resource_path, name)
                        elif resource_path in contaminator_items:
                            write_contaminator_items(file, jar, resource_path)
                        else:
                            jar.write(file, resource_path)
            build_textures(assets, jar)
            write_edge_models(jar)
            write_farming_bench(assets, jar)
        jar_path.replace(OUTPUT)
    print(OUTPUT)


if __name__ == "__main__":
    main()
