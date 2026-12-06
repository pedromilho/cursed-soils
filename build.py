import argparse
import json
import math
from io import BytesIO
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

from PIL import Image, ImageColor


ROOT = Path(__file__).resolve().parent
SOURCE = ROOT / "src" / "main"
OUTPUT = ROOT / "build" / "CursedSoils.jar"

SOILS = {
    "Cursed": {
        "grass": "Deep",
        "edge_light": "#c67df1",
        "foliage": [(10, "#130b1d"), (78, "#261035"), (99, "#592575"), (112, "#863aa7"), (132, "#c175cb")],
        "earth": [(10, "#100e18"), (63, "#1e172a"), (87, "#352541"), (105, "#4b3358"), (127, "#6b4974")],
    },
    "Holy": {
        "grass": "Sunny",
        "edge_light": "#ffd889",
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


def recolor(assets, path, foliage, earth):
    with Image.open(BytesIO(assets.read("Common/" + path))) as original:
        image = original.convert("RGBA")

    pixels = []
    for red, green, blue, alpha in image.get_flattened_data():
        shade = round((25 * red + 65 * green + 10 * blue) / 100)
        ramp = foliage if green > red else earth
        pixels.append((*ramp[shade], alpha) if alpha else (0, 0, 0, 0))
    image.putdata(pixels)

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
            texture = recolor(assets, f"BlockTextures/{source}.png", foliage, earth)
            jar.writestr(f"Common/BlockTextures/CursedSoils/{name}_{face}.png", texture)
        icon = recolor(assets, f"Icons/ItemsGenerated/{grass}.png", foliage, earth)
        jar.writestr(f"Common/Icons/ItemsGenerated/CursedSoils/{name}.png", icon)


def write_edge_texture(jar, path, color):
    # Model units are 32 per block. Fill one 32 x 36 UV rectangle.
    width, height = 32, 36
    curtain = Image.new("RGBA", (width, 64))
    tint = ImageColor.getrgb(color)
    pixels = []
    for row in range(height):
        elevation = 1 - row / (height - 1)
        # A thin bright base gives way to a translucent veil toward the top.
        glow = 0.57 * (1 - elevation) ** 2.2 + 0.21 * math.exp(-elevation / 0.042)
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
                        else:
                            jar.write(file, resource_path)
            build_textures(assets, jar)
            write_edge_models(jar)
        jar_path.replace(OUTPUT)
    print(OUTPUT)


if __name__ == "__main__":
    main()
