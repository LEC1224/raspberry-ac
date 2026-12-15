"""Blender 4.2 background render of the exported meshes. One Blender unit = 1 mm."""
import argparse
import hashlib
import json
from math import pi
from pathlib import Path
import sys

import bpy
from mathutils import Vector

HERE = Path(__file__).resolve().parent
PRINT = HERE / "output"
V = json.loads((PRINT / "validation.json").read_text(encoding="utf-8"))
m = V["dimensions"]
W, H, D = m["size"]
scene = bpy.context.scene
groups = {}
group = "case"


def finish(obj, label, mat, radius=0):
    obj.name = label
    obj.data.materials.append(mat)
    if radius:
        bevel = obj.modifiers.new("Edge highlights", "BEVEL")
        bevel.segments = 3
        bevel.width = radius
        bevel.limit_method = "ANGLE"
        bevel.angle_limit = .5
        bevel.harden_normals = True
        obj.modifiers.new("Normals", "WEIGHTED_NORMAL")
    groups.setdefault(group, []).append(obj)
    return obj


def world(p):
    x, y, z = p
    return Vector((x, -z, y))


def material(name, color, roughness=.5, metallic=0):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    shader = mat.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Base Color"].default_value = (*color, 1)
    shader.inputs["Roughness"].default_value = roughness
    shader.inputs["Metallic"].default_value = metallic
    return mat


def printed(name, mat):
    path = PRINT / (name + ".stl")
    if hashlib.sha256(path.read_bytes()).hexdigest() != V["print_files"][path.name]["sha256"]:
        raise ValueError(f"Stale {name} mesh")
    bpy.ops.wm.stl_import(filepath=str(path))
    obj = bpy.context.object
    for v in obj.data.vertices:
        x, y, z = v.co
        if name == "lid":
            x, y, z = x, H - y, D - z
        elif name == "ir_slide":
            x, y, z = W - z, y + m["slide_y"], x + m["slide_z"]
        v.co = world((x, y, z))
    obj.data.update()
    return finish(obj, name, mat, .13)


def box(origin, dims, mat, radius=.12):
    center = Vector(origin) + Vector(dims) * .5
    bpy.ops.mesh.primitive_cube_add(size=1, location=world(center))
    obj = bpy.context.object
    obj.dimensions = (dims[0], dims[2], dims[1])
    bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
    return finish(obj, mat.name, mat, min(radius, min(dims) * .46))


def disc(origin, diameter, length, mat, side=False, sides=32, radius=.05):
    axis = Vector((1, 0, 0)) if side else Vector((0, 0, 1))
    bpy.ops.mesh.primitive_cylinder_add(vertices=sides, radius=diameter / 2, depth=length,
        location=world(Vector(origin) + axis * (length / 2)),
        rotation=(0, pi / 2, 0) if side else (pi / 2, 0, 0))
    return finish(bpy.context.object, mat.name, mat, min(radius, length * .35))


def cable(points, mat, r=.53):
    curve = bpy.data.curves.new("Cable", "CURVE")
    curve.dimensions = "3D"
    curve.bevel_depth = r
    curve.bevel_resolution = 4
    spline = curve.splines.new("BEZIER")
    spline.bezier_points.add(len(points) - 1)
    for point, p in zip(spline.bezier_points, points):
        point.co = world(p)
        point.handle_left_type = point.handle_right_type = "AUTO"
    obj = bpy.data.objects.new("Cable", curve)
    scene.collection.objects.link(obj)
    finish(obj, mat.name, mat)


def light(name, offset, power, size, tint):
    target = world((W / 2, H / 2, D / 2))
    bpy.ops.object.light_add(type="AREA", location=target + world(offset))
    obj = bpy.context.object
    obj.name = name
    obj.data.shape = "DISK"
    obj.data.energy = power * 1e6
    obj.data.color = tint
    obj.data.size = size
    obj.rotation_euler = (target - obj.location).to_track_quat("-Z", "Y").to_euler()
    return obj


def esp32():
    x, y, z = m["esp_min"]
    l, w, t = m["pcb"]
    top = m["esp_top"]
    cy = y + w / 2
    box((x, y, z), (l, w, t), pcb, .7)
    for a in (x + 2.2, x + l - 2.2):
        for b in (y + 2.1, y + w - 2.1):
            disc((a, b, top), 3.4, .08, steel)
            disc((a, b, top + .08), 2.8, .03, black)
    for b in (cy - 12.7, cy + 12.7):
        box((W / 2 - 19, b - 1.24, z - 2.5), (38, 2.48, 2.5), black)
        for i in range(-7, 8):
            a = W / 2 + i * 2.54
            disc((a, b, top), 1.8, .09, brass)
            disc((a, b, top + .09), 1.37, .82, steel, radius=.34)
            box((a - .29, b - .29, z - 8.6), (.58, .58, 9.9), brass)
    # Radio module and castellations
    ex = x + l - 25.6
    box((ex, cy - 9, top), (25.55, 18, 1), mask)
    for i in range(14):
        for b in (cy - 9.35, cy + 8.58):
            box((ex + i * 1.35, b, top), (.73, .8, .86), steel, .1)
    box((ex + .48, cy - 8.1, top + 1), (18.35, 16.2, 2.35), shield, .46)
    for i in range(6):
        box((ex + 20, cy - 7.7 + 2.85 * i, top + 1), (4.6, .33, .05), trace)
        if i < 5:
            box((ex + (20 if i % 2 else 24.27), cy - 7.7 + 2.85 * i, top + 1), (.33, 2.88, .05), trace)

    box((x - 1.5, cy - 4.6, top), (8, 9.2, 3.35), steel, .62)
    box((x - 1.53, cy - 4, top + .4), (.06, 8, 2.5), black)
    for b in (y + 5.9, y + w - 5.9):
        box((x + 1, b - 1.65, top), (4.5, 3.3, 1.7), steel, .24)
        disc((x + 3.25, b, top + 1.67), 2.4, 1.24, black)
    box((x + 10, cy - 2.5, top), (9.5, 5, 1.7), black)
    for b in (cy - 3.42, cy + 2.5):
        for i in range(8):
            box((x + 10.1 + i * 1.27, b, top), (.52, .94, .72), steel)
    for b in (cy - 8.5, cy + 6):
        for i in range(6):
            a = x + 7.7 + i * 2.8
            box((a, b, top), (1.32, 2.14, .8), steel)
            box((a, b + .24, top + .08), (1.4, 1.66, .8), black if i % 2 else brass)
    box((x + 21.3, cy - 2, top), (1.6, 3.4, .78), ivory)
    box((x + 21.5, cy - 1.2, top + .78), (1.2, 1.8, .45), red)
    # Left cable is removable and is omitted in the interior view.
    global group
    group = "cord"
    box((-13.7, cy - 6, top - 2), (19.8, 12, 7.2), graphite, 1.65)
    disc((-18.5, cy, top + 1.6), 5, 5.1, black, True, radius=.5)
    cable([(-18, cy, top + 1.6), (-26, cy, top + 1.6), (-39, 38, top),
           (-53, 24, top - 3), (-67, 8, top - 7), (-100, 2, top - 13)], black, 1.75)


def transceiver():
    a, b, c = m["ir_face_x"], m["ir_center_y"], m["ir_origin_z"]
    printed("ir_slide", teal)
    box((a - 1.6, b - 8.89, c), (1.6, 17.78, 25.4), mask, .64)
    box((a, b - 6, c + .81), (5.6, 12, 7.5), ivory, .43)
    box((a, b - 2, c + 12.232), (2.6, 4, 5), black, .37)
    disc((a + 2.4, b, c + 14.732), 3.74, 1.1, glass, True, radius=.46)
    box((a, b - 1.35, c + 20.48), (.56, 2.7, 2.72), ivory)
    disc((a + .52, b, c + 21.844), 2.18, .68, lens, True, radius=.32)
    box((a, b - 1.19, c + 23.55), (1.75, 2.38, 1.8), ivory)
    disc((a + .8, b, c + 25.25), 1.7, 1.08, lens, radius=.34)
    for u, v in m["ir_screw_xy"]:
        y = b + 8.89 - v
        disc((a - 1.62, y, c + u), 4.7, 1.64, brass, True)
        disc((a - 3.15, y, c + u), 4, 1.55, steel, True, radius=.3)
        disc((a - 3.18, y, c + u), 1.65, .05, black, True, 6)
    for i in range(4):
        z = c + 6.35 + i * 2.54
        box((a - 15.9, b + 5.1, z - 1.21), (14.3, 2.48, 2.46), black, .10)
        disc((a, b + 6.35, z), 1.55, .81, steel, True, radius=.3)


def sensor():
    x, y, z = m["dht_origin"]
    box((x + 10, y - 6.55, z), (26.8, 13.1, 1.6), mask)
    box((x + .55, y - 6, z + 1.6), (7, 12, 2.4), ivory, .89)
    disc((x + 2.5, y, z + 3.99), 2.9, .06, black)
    box((x + 4.8, y - 7.55, z + 1.6), (20.3, 15.1, 7.12), ivory, .44)
    box((x + 6.73, y - 6.77, z + 8.71), (14.85, 13.54, .12), graphite)
    for i in range(7):
        box((x + 5.2 + i * 2.65, y - 7.55, z + 8.4), (1.38, 15.1, 1.37), ivory)
    for i in (-7.16, -3.2, -1.05, 1.05, 3.2, 7.16):
        box((x + 5, y + i - .37, z + 8.42), (18.2, .74, 1.36), ivory)
    for i in (-2.54, 0, 2.54):
        box((x + 33.9, y + i - 1.22, z + 1.6), (15, 2.45, 3.2), black)
    # Strap across the exposed PCB neck and through the back slots
    box((31.36, y - 8.5, z + 1.6), (2.48, 17, 1), graphite)
    for side in (-1, 1):
        box((31.36, y + side * 8.18 - .44, .75), (2.48, .88, z + 1.51), graphite)
    box((30.4, y - 6.5, z + 2.3), (4.4, 4.2, 3.25), graphite, .4)
    for i in range(9):
        box((31.5, y - 1 + .82 * i, z + 2.59), (2.2, .31, .12), black)


def harness():
    a, b, c = m["ir_face_x"], m["ir_center_y"], m["ir_origin_z"]
    for i, mat in enumerate((blue, ivory, red, blue)):
        z = c + 6.35 + i * 2.54
        cable([(a - 15.6, b + 6.35, z), (39, 22.2, z), (37 + i, 26.4, z),
               (37 + i, 32, 10.1 + i), (38, 39, 9.5)], mat)
    x, y, z = m["dht_origin"]
    for i, mat in enumerate((violet, ivory, ivory)):
        yp = y + (i - 1) * 2.54
        cable([(x + 48.8, yp, z + 3.1), (53.5, yp, 9), (53.3, yp + .45, 6),
               (50 - i, yp + 2, 4.5), (46 - 2 * i, 24, 4.5 + .52 * i), (46 - 2 * i, 38, 6)], mat)


def render(out, name, center, offset, span, pixels, visible):
    for key, objects in groups.items():
        for obj in objects:
            obj.hide_render = key not in visible
    target = world(center)
    camera.location = target + world(offset)
    camera.rotation_euler = (target - camera.location).to_track_quat("-Z", "Y").to_euler()
    camera.data.ortho_scale = span
    scene.render.resolution_x = pixels[0]
    scene.render.resolution_y = pixels[1]
    scene.render.filepath = str(out / (name + ".png"))
    bpy.ops.render.render(write_still=True)


parser = argparse.ArgumentParser()
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--samples", type=int, default=16)
parser.add_argument("--scale", type=int, default=100)
args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:])
out = args.out.resolve()
out.mkdir(parents=True, exist_ok=True)
bpy.ops.object.select_all(action="SELECT")
bpy.ops.object.delete(use_global=False)
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = args.samples
scene.cycles.max_bounces = 5
scene.cycles.use_denoising = True
scene.render.resolution_percentage = args.scale
scene.render.image_settings.file_format = "PNG"
scene.render.image_settings.color_mode = "RGBA"
scene.render.film_transparent = True
scene.world.use_nodes = True
scene.world.node_tree.nodes["Background"].inputs["Color"].default_value = (.77, .83, .92, 1)
scene.world.node_tree.nodes["Background"].inputs["Strength"].default_value = .46
scene.view_settings.view_transform = "AgX"
scene.view_settings.look = "AgX - Medium High Contrast"
scene.view_settings.exposure = -1.96

body = material("Mist grey PETG", (.60, .655, .665), .49)
lid = material("Porcelain PETG", (.84, .83, .78), .48)
teal = material("Teal PETG", (.025, .24, .24), .47)
ivory = material("Warm white plastic", (.91, .88, .78))
graphite = material("Graphite", (.054, .066, .078), .48, .23)
black = material("Black", (.008, .012, .017), .48)
mask = material("Black board", (.015, .032, .037), .43)
pcb = material("ESP board", (.014, .029, .042), .47)
steel = material("Steel", (.59, .66, .72), .30, .83)
shield = material("RF shield", (.63, .66, .66), .42, .78)
brass = material("Gold", (.81, .47, .12), .33, .77)
trace = material("Radio traces", (.12, .17, .18), .42, .34)
glass = material("Receiver", (.004, .022, .023), .105, .16)
lens = material("IR lens", (.32, .72, .79), .12, .4)
red = material("Red wire", (.62, .029, .023))
blue = material("Blue wire", (.025, .16, .69))
violet = material("Violet wire", (.37, .13, .57))

printed("base", body)
group = "ir"
transceiver()
group = "boards"
sensor()
harness()
esp32()
group = "lid"
printed("lid", lid)
for x, y in m["bolts"]:
    disc((x, y, D - .33), 5.95, .3, graphite, radius=.12)
    disc((x, y, D - .04), 2.31, .03, black, sides=6)

light("Key", (-135, 205, 184), 4.9, 165, (1, .95, .87))
light("Side", (187, 111, 63), 2.1, 145, (.84, .93, 1))
light("Back", (43, 149, -172), 3.9, 134, (1, .98, .93))
light("Fill", (-45, 18, 188), .96, 142, (.91, .94, 1))
bpy.ops.object.camera_add()
camera = bpy.context.object
camera.data.type = "ORTHO"
camera.data.clip_end = 2000
scene.camera = camera
center = (W / 2, H / 2, D / 2)
render(out, "shelf", center, (201, 80, 175), 110, (1320, 1140), {"case", "lid", "boards", "ir", "cord"})
render(out, "open", center, (-68, 51, 260), 91, (950, 880), {"case", "ir", "boards"})
render(out, "slide", (W - 11.6, m["ir_center_y"], D / 2), (-148, 105, 188), 50, (700, 595), {"ir"})
render(out, "window", (W - 4.8, m["ir_center_y"], D / 2), (185, 13, 28), 36, (630, 545), {"ir"})
