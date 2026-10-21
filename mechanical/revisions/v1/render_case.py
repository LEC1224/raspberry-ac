"""Render the actual exported case meshes using Blender's background Python.

blender --factory-startup --background --python mechanical/render_case.py -- --output mechanical/output
The intermediate transparent renders can also be used independently.
"""

import argparse
import json
import math
from pathlib import Path
import sys

import bpy
from bpy_extras.object_utils import world_to_camera_view
from mathutils import Vector


def material(name, color, roughness=0.55, metallic=0):
    mat = bpy.data.materials.new(name)
    mat.diffuse_color = (*color, 1)
    mat.use_nodes = True
    shader = mat.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Base Color"].default_value = (*color, 1)
    shader.inputs["Roughness"].default_value = roughness
    shader.inputs["Metallic"].default_value = metallic
    return mat


def stl(path, name, mat):
    bpy.ops.wm.stl_import(filepath=str(path), global_scale=0.001)
    obj = bpy.context.object
    obj.name = name
    # STL import leaves its scale on the object; all following coordinates use metres.
    bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
    obj.rotation_euler = (math.pi / 2, 0, 0)
    obj.data.materials.clear()
    obj.data.materials.append(mat)
    return obj


def cylinder(name, xy, z, diameter, height, mat):
    # Model millimetres converted to world metres; Y model is vertical on wall.
    bpy.ops.mesh.primitive_cylinder_add(
        vertices=48, radius=diameter / 2000, depth=height / 1000,
        location=(xy[0] / 1000, -(z + height/2) / 1000, xy[1] / 1000),
        rotation=(math.pi / 2, 0, 0),
    )
    obj = bpy.context.object
    obj.name = name
    obj.data.materials.append(mat)
    return obj


def light(name, location, energy, size):
    bpy.ops.object.light_add(type="AREA", location=location)
    obj = bpy.context.object
    obj.name = name
    obj.data.energy = energy
    obj.data.shape = "DISK"
    obj.data.size = size
    obj.rotation_euler = (Vector((0.052, -0.02, 0.054))-obj.location).to_track_quat("-Z", "Y").to_euler()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(sys.argv[sys.argv.index("--")+1:])
    output = args.output.resolve()
    bpy.ops.object.select_all(action="SELECT")
    bpy.ops.object.delete(use_global=False)
    scene = bpy.context.scene
    scene.render.engine = "CYCLES"
    scene.cycles.samples = 48
    scene.cycles.use_denoising = True
    scene.render.resolution_x = 1000
    scene.render.resolution_y = 1000
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.film_transparent = True
    scene.world.color = (0.35, 0.35, 0.35)
    scene.view_settings.view_transform = "AgX"

    shell_mat = material("Light grey PETG", (0.62, 0.66, 0.68), 0.48)
    cover_mat = material("Off-white PETG", (0.86, 0.87, 0.82), 0.50)
    metal_mat = material("Connector metal", (0.56, 0.60, 0.63), 0.30, 0.7)
    board_mat = material("Pi PCB", (0.035, 0.30, 0.15), 0.72)
    black_mat = material("IR PCB and connectors", (0.012, 0.018, 0.021), 0.62)
    white_mat = material("JST connector", (0.84, 0.83, 0.70), 0.7)
    optical_mat = material("IR emitters", (0.65, 0.82, 0.86), 0.21, 0.15)
    wall_mat = material("Painted wall", (0.87, 0.87, 0.83), 0.88)

    base = stl(output / "base.stl", "Printed base", shell_mat)
    lid = stl(output / "lid.stl", "Printed front cover", cover_mat)
    # The lid STL is in print orientation. Return its vertices to assembly space.
    for vertex in lid.data.vertices:
        vertex.co.y = 0.108 - vertex.co.y
        vertex.co.z = 0.0424 - vertex.co.z
    lid.data.update()
    electronics = stl(output / "hardware-reference.stl", "Electronics reference", board_mat)
    mats = [board_mat, metal_mat, black_mat, white_mat, optical_mat]
    electronics.data.materials.clear()
    for mat in mats:
        electronics.data.materials.append(mat)
    # Assign component appearance by the same spatial envelopes used in SCAD.
    for face in electronics.data.polygons:
        centre = face.center * 1000
        x, y, z = centre
        if y > 78:
            index = 2
            if z > 32.59:
                if x < 81:
                    index = 3
                elif x > 91 and 85 < y < 91:
                    index = 4
        else:
            index = 0 if 9.79 <= z <= 11.41 else 1
            if z > 11.41 and ((x < 67 and y > 60) or (35 < x < 51 and 31 < y < 47) or (57 < x < 66 and y < 25)):
                index = 2
        face.material_index = index

    cover_screws = [cylinder("M3 cover screw", p, 42.4, 5.5, 1.4, black_mat)
                    for p in [(5.5,6),(98.5,6),(5.5,102),(98.5,102)]]
    for p in [(11.5,15.5),(69.5,15.5),(11.5,64.5),(69.5,64.5)]:
        cylinder("M2.5 Pi screw", p, 11.4, 4.3, 1.1, metal_mat)
    for p in [(94.733,81.921),(94.86,94.24)]:
        cylinder("M2 transceiver screw", p, 32.6, 3.5, 1, metal_mat)
    for y in [92.462,93.986]:
        cylinder("IR status LED", (84.954,y), 32.6, 0.9, 0.55,
                 material("LED yellow {:.3f}".format(y), (0.9,0.49,0.03), 0.4))
    # One lead bundle illustrates the GPIO-to-transceiver route without altering CAD.
    for i, colour in enumerate([(0.6,0.05,0.03),(0.04,0.04,0.04),(0.78,0.72,0.25),(0.12,0.3,0.6)]):
        curve = bpy.data.curves.new("Jumper lead", "CURVE")
        curve.dimensions = "3D"
        curve.bevel_depth = 0.0005
        curve.bevel_resolution = 3
        spline = curve.splines.new("BEZIER")
        spline.bezier_points.add(3)
        points = [(22+i*2,63,28),(28+i*2,73,35),(57+i*2,76,28),(78+i*2.54,81.54,30)]
        for point, xyz in zip(spline.bezier_points, points):
            x,y,z = xyz
            point.co = (x/1000,-z/1000,y/1000)
            point.handle_left_type = point.handle_right_type = "AUTO"
        obj = bpy.data.objects.new("Illustrative lead",curve)
        scene.collection.objects.link(obj)
        obj.data.materials.append(material("Lead colour {}".format(i),colour,0.7))

    # Background wall; the shell's flat rear is exactly at its room-facing plane.
    bpy.ops.mesh.primitive_plane_add(size=1.5, location=(0.052,0.0008,0.054),
                                    rotation=(math.pi/2,0,0))
    bpy.context.object.name = "Wall"
    bpy.context.object.data.materials.append(wall_mat)
    light("Large soft key", (-0.14,-0.24,0.30), 7, 0.22)
    light("Fill", (0.28,-0.06,0.16), 3.5, 0.20)
    light("Top reflection", (0.08,0.07,0.28), 4.5, 0.15)
    bpy.ops.object.camera_add(location=(0.225,-0.31,0.205))
    camera = bpy.context.object
    target = Vector((0.052,-0.022,0.054))
    camera.rotation_euler = (target-camera.location).to_track_quat("-Z","Y").to_euler()
    camera.data.type = "ORTHO"
    camera.data.ortho_scale = 0.167
    camera.data.clip_start = 0.001
    scene.camera = camera
    scene.render.filepath = str(output / "assembled-render.png")
    bpy.ops.render.render(write_still=True)

    lid.hide_render = True
    for obj in cover_screws:
        obj.hide_render = True
    scene.render.filepath = str(output / "interior-render.png")
    bpy.ops.render.render(write_still=True)

    anchors = {}
    for name, xyz in {"ir":(87.5,-35,88),"pi":(38,-14,37),"wallholes":(41.5,-3,95)}.items():
        point = world_to_camera_view(scene,camera,Vector(xyz)/1000)
        anchors[name] = [float(point.x*1000),float((1-point.y)*1000)]
    (output / "render-anchors.json").write_text(json.dumps(anchors,indent=2)+"\n")
    lid.hide_render = False
    for obj in cover_screws:
        obj.hide_render = False
    bpy.ops.wm.save_as_mainfile(filepath=str(output / "case-preview.blend"))


if __name__ == "__main__":
    main()
