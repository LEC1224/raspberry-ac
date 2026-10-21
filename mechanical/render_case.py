"""Render exported revision-2 meshes. Run with Blender --factory-startup --background.

blender --factory-startup --background --python mechanical/render_case.py -- --output mechanical/output
Dimensions and electronics placement come from the builder's validation.json.
"""
import argparse
import json
import math
from pathlib import Path
import sys

import bpy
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
    bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
    obj.rotation_euler = (math.pi / 2, 0, 0)
    obj.data.materials.clear()
    obj.data.materials.append(mat)
    return obj


def world(xyz):
    x,y,z = xyz
    return Vector((x/1000,-z/1000,y/1000))


def cylinder(name, xy, z, diameter, height, mat):
    bpy.ops.mesh.primitive_cylinder_add(vertices=48, radius=diameter/2000,
        depth=height/1000, location=world((xy[0],xy[1],z+height/2)),
        rotation=(math.pi/2,0,0))
    obj = bpy.context.object
    obj.name = name
    obj.data.materials.append(mat)
    return obj


def light(name, location, energy, size, target):
    bpy.ops.object.light_add(type="AREA", location=location)
    obj = bpy.context.object
    obj.name = name
    obj.data.energy = energy
    obj.data.shape = "DISK"
    obj.data.size = size
    obj.rotation_euler = (target-obj.location).to_track_quat("-Z","Y").to_euler()
    return obj


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(sys.argv[sys.argv.index("--")+1:])
    output = args.output.resolve()
    meta = json.loads((output/"validation.json").read_text(encoding="utf-8"))
    if meta["revision"] != 2:
        raise RuntimeError("Build revision 2 and pass its output directory before rendering")
    width,height,depth = meta["assembled_dimensions_mm"]
    body = meta["body_depth_mm"]
    px,py,pz = meta["pi_origin_mm"]
    pt = meta["pi_pcb_top_mm"]
    ix,iy,iz = meta["ir_origin_mm"]
    it = meta["ir_pcb_top_mm"]
    bpy.ops.object.select_all(action="SELECT")
    bpy.ops.object.delete(use_global=False)
    scene = bpy.context.scene
    scene.render.engine = "CYCLES"
    scene.cycles.samples = 48
    scene.cycles.use_denoising = True
    scene.render.resolution_x = scene.render.resolution_y = 1000
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.film_transparent = True
    scene.world.color = (0.35,0.35,0.35)
    scene.view_settings.view_transform = "AgX"
    shell = material("Light grey PETG",(0.64,0.68,0.69),0.48)
    cover = material("Off-white PETG",(0.85,0.86,0.82),0.50)
    metal = material("Connector metal",(0.52,0.57,0.60),0.30,0.7)
    pcb = material("Pi PCB",(0.035,0.30,0.15),0.72)
    black = material("IR PCB and connectors",(0.012,0.018,0.021),0.62)
    ivory = material("JST connector",(0.84,0.83,0.70),0.7)
    optics = material("IR emitters",(0.65,0.82,0.86),0.21,0.15)
    paint = material("Painted wall",(0.87,0.87,0.83),0.88)
    base = stl(output/"base.stl","Printed base",shell)
    lid = stl(output/"lid.stl","Printed cover with IR bosses",cover)
    for vertex in lid.data.vertices:
        vertex.co.y = height/1000-vertex.co.y
        vertex.co.z = depth/1000-vertex.co.z
    lid.data.update()
    pi = stl(output/"pi-reference.stl","Pi and connector reference",pcb)
    ir = stl(output/"ir-reference.stl","Lid-mounted IR reference",black)
    for obj in [pi,ir]:
        obj.data.materials.clear()
        for mat in [pcb,metal,black,ivory,optics,cover]:
            obj.data.materials.append(mat)
    for face in pi.data.polygons:
        x,y,z = face.center*1000
        index = 0 if pz-0.01 <= z <= pt+0.01 else 1
        if z < pz-0.01 or (x < px+59 and y > py+48 and z > pt+0.01):
            index = 2
        if px+49 < x < px+58 and y < py+11 and z > pt+0.01:
            index = 2
        if px+36 < x < px+54 and py+19 < y < py+38 and z > pt+0.01:
            index = 2
        for sx,sy in meta["pi_hole_centres_mm"]:
            if abs(x-sx)<3 and abs(y-sy)<3 and pt<z<pt+2:
                index = 5
        face.material_index = index
    for face in ir.data.polygons:
        x,y,z = face.center*1000
        index = 2
        if z < iz-0.01:
            index = 1
        elif z > it+0.01:
            if ix-8.32 <= x <= ix-0.8 and iy-14.9 <= y <= iy-2.88:
                index = 3
            elif (ix-26.4 <= x <= ix-20.5 and iy-10.1 <= y <= iy-7.6):
                index = 4
        face.material_index = index
    screws = [cylinder("M3 cover screw",p,depth,5.5,1.5,black)
              for p in meta["lid_hole_centres_mm"]]
    wires = []
    # Flexible wire curves are illustrative. CAD checks use the measured height.
    for i,(gp,col) in enumerate(zip(meta["gpio_pin_centres_mm"],
                      [(0.06,0.46,0.23),(0.82,0.70,0.08),(0.03,0.04,0.05),(0.82,0.80,0.74)])):
        end_x = ix-[6.35,8.89,11.43,13.97][i]
        curve = bpy.data.curves.new("Illustrative jumper","CURVE")
        curve.dimensions = "3D"
        curve.bevel_depth = 0.0005
        curve.bevel_resolution = 3
        spline = curve.splines.new("BEZIER")
        points = [(gp[0],gp[1],pt+12.5),(gp[0]+2,gp[1]+3,pt+17),
                  (gp[0]+7,65+i*0.55,pt+17.2),(end_x-3,66+i*0.4,it+2.1),
                  (end_x,iy+9.46,it+2.05)]
        spline.bezier_points.add(len(points)-1)
        for point,xyz in zip(spline.bezier_points,points):
            point.co = world(xyz)
            point.handle_left_type = point.handle_right_type = "AUTO"
        obj = bpy.data.objects.new("Illustrative jumper {}".format(i+1),curve)
        scene.collection.objects.link(obj)
        obj.data.materials.append(material("Lead {}".format(i+1),col,0.7))
        wires.append(obj)
    target = world((width/2,height/2,14))
    bpy.ops.mesh.primitive_plane_add(size=1.5,location=(width/2000,0.0008,height/2000),
                                    rotation=(math.pi/2,0,0))
    wall = bpy.context.object
    wall.name = "Wall"
    wall.data.materials.append(paint)
    light("Key",(-0.14,-0.24,0.30),7,0.22,target)
    light("Fill",(0.28,-0.06,0.16),3.5,0.20,target)
    light("Top",(0.08,0.07,0.28),4.5,0.15,target)
    backlight = light("Inside lid fill",(0.10,0.16,0.22),5,0.20,target)
    backlight.hide_render = True
    bpy.ops.object.camera_add(location=(0.18,-0.25,0.18))
    camera = bpy.context.object
    camera.rotation_euler = (target-camera.location).to_track_quat("-Z","Y").to_euler()
    camera.data.type = "ORTHO"
    camera.data.ortho_scale = 0.135
    camera.data.clip_start = 0.001
    scene.camera = camera

    def render(name):
        scene.render.filepath = str(output/name)
        bpy.ops.render.render(write_still=True)

    render("assembled-render.png")
    lid.hide_render = ir.hide_render = True
    for obj in screws+wires:
        obj.hide_render = True
    render("interior-render.png")
    base.hide_render = pi.hide_render = wall.hide_render = True
    lid.hide_render = ir.hide_render = False
    backlight.hide_render = False
    camera.location = (0.17,0.20,0.16)
    target = world((width/2,height/2,body-3))
    camera.rotation_euler = (target-camera.location).to_track_quat("-Z","Y").to_euler()
    camera.data.ortho_scale = 0.126
    render("lid-interior-render.png")
    # Save an assembled, editable scene for later inspection.
    camera.location = (0.18,-0.25,0.18)
    target = world((width/2,height/2,14))
    camera.rotation_euler = (target-camera.location).to_track_quat("-Z","Y").to_euler()
    camera.data.ortho_scale = 0.135
    base.hide_render = pi.hide_render = wall.hide_render = False
    backlight.hide_render = True
    for obj in screws+wires:
        obj.hide_render = False
    bpy.ops.wm.save_as_mainfile(filepath=str(output/"case-preview.blend"))


if __name__ == "__main__":
    main()
