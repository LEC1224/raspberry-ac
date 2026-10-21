// Raspberry AC wall enclosure, revision 2. Dimensions in millimetres.
// Pi 3 B+; Adafruit 5990 mounts INSIDE the lid, components towards the room.
// Sources, measured wire height, screw lengths and print instructions: README.md.

/* [View / export] */
part = "assembly"; // [assembly,exploded,base,lid,fit_coupon,pi_screw_spacers,hardware,pi_hardware,ir_hardware,metadata,check_case,check_pi_case,check_ir_case,check_electronics,check_wall_mount,check_optical_paths,check_supports]
show_electronics = true;
explode_distance = 26;

/* [Enclosure] */
case_width = 94;
case_height = 72;
body_depth = 29;
wall = 2.4;
back_thickness = 2.4;
lid_thickness = 2.0;
corner_radius = 4.5;
lip_depth = 3;
lip_thickness = 1.2;
fit_clearance = 0.30;

/* [Printed screw pilots] */
pi_pilot = 2.15; // M2.5 x 6, OR existing M2.5 x 8 with the 2 mm spacers.
ir_pilot = 1.70; // Existing M2 x 8, inserted from the BACK of the IR board.
lid_pilot = 2.60; // Existing M3 x 10.
hole_compensation = 0.00;

/* [Board placement and measured wiring] */
pi_x = 4;
pi_y = 8;
pi_standoff_height = 4.5;
pcb_thickness = 1.6;
gpio_wire_height = 18; // USER MEASUREMENT from PCB top, including wire bend.
gpio_clearance = 2.5;
heatsink_height = 12; // Conservative keepout above PCB; not a measured sink.
ir_gap_to_lid = 6.4; // Contact at front PCB pads; JST is nominally 5.6 high.
ir_x = 66.4; // Local PCB origin AFTER rotation; board extends left and down.
ir_y = 49.78;

/* [Wall mount] */
wall_screw_shank = 4.6;
wall_screw_head = 9.0; // Entry; head <= 8.5 diameter and <= 3 high.
wall_head_standoff = 2.7; // Wall to underside of head; back is 2.4 thick.
wall_head_height = 3.0;
keyhole_travel = 6;
wall_screw_left_x = 18;
wall_screw_right_x = 65;
keyhole_entry_y = 43;
wall_lock_x = 47;
wall_lock_y = 7;

/* [Hidden] */
$fn = 64;
eps = 0.02;
pi_z = back_thickness + pi_standoff_height;
pi_top = pi_z + pcb_thickness;
ir_top = body_depth - ir_gap_to_lid;
ir_bottom = ir_top - pcb_thickness;
pi_holes = [[3.5,3.5],[61.5,3.5],[3.5,52.5],[61.5,52.5]];
// Real Eagle hole coordinates: preserve the 0.127 mm X offset.
ir_holes = [[22.733,2.921],[22.860,15.240]];
lid_holes = [[4.2,4.2],[case_width-4.2,4.2],
             [4.2,case_height-4.2],[case_width-4.2,case_height-4.2]];
lid_boss_diameter = 6.4;
ir_boss_diameter = 5.0;
gpio_pins = [[7.0,50.5],[12.08,53.04],[24.78,53.04],[19.70,53.04]];
function ir_xy(p) = [ir_x-p[0],ir_y-p[1]];
ir_led = ir_xy([21.844,8.890]);
ir_receiver = ir_xy([14.732,8.890]);

assert(case_width >= 94 && case_height >= 72,
       "This board placement requires at least 94 x 72 mm.");
assert(body_depth >= pi_top + gpio_wire_height + gpio_clearance,
       "Lid is too low for the measured GPIO wire height and clearance.");
assert(pi_standoff_height >= 4.5, "Preserve microSD and wall-head clearance.");
assert(ir_gap_to_lid >= 6.4, "Preserve JST clearance and M2 screw engagement.");
assert(ir_top + 5.6 <= body_depth-0.8+eps, "JST too close to lid.");
assert(ir_bottom - 1.2 >= pi_top + 6, "IR screw heads too close to Pi parts.");
assert(pi_z-1 > wall_head_standoff+wall_head_height,
       "Wall heads touch the Pi underside allowance.");
assert(heatsink_height <= body_depth-5.6-pi_top-1.0,
       "Heatsink obstructs the side-emitter centre line.");

module rounded_rectangle(w,h,r) {
    hull() for (x=[r,w-r], y=[r,h-r]) translate([x,y]) circle(r=r);
}
module rounded_prism(w,h,z,r) {
    linear_extrude(height=z) rounded_rectangle(w,h,r);
}
module inset_outline(inset) {
    translate([inset,inset])
        rounded_rectangle(case_width-2*inset,case_height-2*inset,
                          max(corner_radius-inset,0.6));
}
module cylinder_at(p,z,h,d) {
    translate([p[0],p[1],z]) cylinder(h=h,d=d);
}
module ir_transform() { translate([ir_x,ir_y,0]) rotate([0,0,180]) children(); }

module wall_keyhole(x) {
    cylinder_at([x,keyhole_entry_y],-eps,back_thickness+2*eps,
                wall_screw_head+hole_compensation);
    hull() for (y=[keyhole_entry_y,keyhole_entry_y+keyhole_travel])
        cylinder_at([x,y],-eps,back_thickness+2*eps,
                    wall_screw_shank+hole_compensation);
}
module side_optical_cut() {
    // Side emitter points left, above the heatsink; front emitter is primary.
    translate([-eps,ir_led[1]-8.5,body_depth-8.5])
        cube([wall+lip_thickness+fit_clearance+2*eps,17,7]);
}
module port_cuts() {
    // Stop before the Pi mounting posts; the connector faces are at pi_y-1.8.
    translate([pi_x+10.6-7.5,-eps,pi_z-1]) cube([15,pi_y-1.5,11]);
    translate([pi_x+32-11,-eps,pi_z-1]) cube([22,pi_y-1.5,12]);
    translate([pi_x+53.5-6,-eps,pi_z-1]) cube([12,pi_y-1.5,13]);
    for (span=[[pi_y+2,pi_y+20.5],
               [pi_y+21.2,pi_y+37.7],
               [pi_y+39,pi_y+55.6]])
        translate([case_width-wall-eps,span[0],pi_z-0.2])
            cube([wall+2*eps,span[1]-span[0],18.6]);
    translate([-eps,pi_y+28-10,pi_z-3.5]) cube([wall+2*eps,20,7.5]);
    side_optical_cut();
}
module vent_cuts() {
    for (x=[15:8:79]) {
        translate([x-1.6,case_height-wall-eps,13]) cube([3.2,wall+2*eps,10]);
        translate([x-1.6,-eps,21]) cube([3.2,wall+2*eps,5]);
    }
    for (y=[55,62])
        translate([-eps,y-1.6,13]) cube([wall+2*eps,3.2,10]);
}
module tie_loop(x) {
    // Optional cable-tie anchor in the spare strip beyond the GPIO edge.
    difference() {
        translate([x-3,65.2,back_thickness-eps]) cube([6,3.4,4.5+eps]);
        translate([x-1.4,65,back_thickness+1.1]) cube([2.8,3.8,1.8]);
    }
}
module base() {
    difference() {
        union() {
            difference() {
                rounded_prism(case_width,case_height,body_depth,corner_radius);
                translate([0,0,back_thickness]) linear_extrude(body_depth)
                    inset_outline(wall);
            }
            for (p=pi_holes)
                cylinder_at([pi_x+p[0],pi_y+p[1]],back_thickness-eps,
                            pi_standoff_height+eps,5.8);
            for (p=lid_holes)
                cylinder_at(p,back_thickness-eps,body_depth-back_thickness+eps,
                            lid_boss_diameter);
            for (x=[35,72]) tie_loop(x);
        }
        port_cuts();
        vent_cuts();
        for (p=pi_holes)
            cylinder_at([pi_x+p[0],pi_y+p[1]],2.0,pi_z-2.0+eps,
                        pi_pilot+hole_compensation);
        for (p=lid_holes)
            cylinder_at(p,body_depth-8.2,8.2+eps,lid_pilot+hole_compensation);
        wall_keyhole(wall_screw_left_x);
        wall_keyhole(wall_screw_right_x);
        cylinder_at([wall_lock_x,wall_lock_y],-eps,back_thickness+2*eps,
                    wall_screw_shank+hole_compensation);
    }
}

module front_optical_window() {
    // Narrow part clears screw bosses; wide part opens the receiver view.
    translate([ir_led[0]-4,ir_led[1]-3.3,body_depth-eps])
        rounded_prism(8.8,6.6,lid_thickness+2*eps,1.4);
    translate([ir_receiver[0]-3.8,ir_receiver[1]-6.7,body_depth-eps])
        rounded_prism(8.8,13.4,lid_thickness+2*eps,1.4);
}
module lid_assembled() {
    difference() {
        union() {
            translate([0,0,body_depth])
                rounded_prism(case_width,case_height,lid_thickness,corner_radius);
            translate([0,0,body_depth-lip_depth]) linear_extrude(lip_depth+eps)
                difference() {
                    inset_outline(wall+fit_clearance);
                    inset_outline(wall+fit_clearance+lip_thickness);
                }
            for (p=ir_holes)
                cylinder_at(ir_xy(p),ir_top,ir_gap_to_lid+eps,ir_boss_diameter);
        }
        front_optical_window();
        side_optical_cut();
        for (p=ir_holes)
            cylinder_at(ir_xy(p),ir_top-eps,ir_gap_to_lid+0.2+eps,
                        ir_pilot+hole_compensation);
        for (p=lid_holes) {
            cylinder_at(p,body_depth-eps,lid_thickness+2*eps,
                        3.4+hole_compensation);
            cylinder_at(p,body_depth-lip_depth-eps,lip_depth+eps,
                        lid_boss_diameter+2*fit_clearance);
        }
        for (y=[13,20,27,55,62]) translate([16,y,body_depth-eps])
            rounded_prism(62,2.4,lid_thickness+2*eps,1.2);
        for (y=[34,41,48]) for (span=[[16,19],[62,16]])
            translate([span[0],y,body_depth-eps])
                rounded_prism(span[1],2.4,lid_thickness+2*eps,1.2);
    }
}
module lid_print() {
    translate([0,case_height,body_depth+lid_thickness])
        rotate([180,0,0]) lid_assembled();
}
module pi_screw_spacers() {
    // Four individual 2 mm spacers, ABOVE the PCB for existing M2.5 x 8 screws.
    for (x=[0,9,18,27]) translate([x+2.9,2.9,0]) difference() {
        cylinder(h=2,d=5.8);
        translate([0,0,-eps]) cylinder(h=2+2*eps,d=2.9+hole_compensation);
    }
}
module fit_coupon() {
    difference() {
        union() {
            rounded_prism(64,27,2,3);
            for (p=ir_holes) cylinder_at([p[0]+2,p[1]+2],2-eps,6.4+eps,5);
            for (x=[38,48,58]) cylinder_at([x,13.5],2-eps,7+eps,7);
        }
        for (p=ir_holes) cylinder_at([p[0]+2,p[1]+2],1.8,6.7,
                                    ir_pilot+hole_compensation);
        for (i=[0:2]) cylinder_at([38+10*i,13.5],2.4,6.7,
                                [ir_pilot,pi_pilot,lid_pilot][i]+hole_compensation);
    }
}

module pi_reference() {
    color([0.06,0.36,0.18]) difference() {
        translate([pi_x,pi_y,pi_z]) rounded_prism(85,56,pcb_thickness,3);
        for (p=pi_holes) cylinder_at([pi_x+p[0],pi_y+p[1]],pi_z-eps,
                                    pcb_thickness+2*eps,2.75);
    }
    color([0.65,0.67,0.70]) {
        for (y=[29,47]) translate([pi_x+69,pi_y+y-7.3,pi_top]) cube([18,14.6,16]);
        translate([pi_x+65,pi_y+3,pi_top]) cube([22,17,13.5]);
        translate([pi_x+10.6-4,pi_y-1.8,pi_top]) cube([8,5.5,5.5]);
        translate([pi_x+32-7.5,pi_y-1.8,pi_top]) cube([15,11,6.5]);
        // Photo-informed 20 x 21 x 12 keepout, not a precision heatsink model.
        translate([pi_x+15,pi_y+19,pi_top]) cube([20,21,heatsink_height]);
    }
    color([0.08,0.09,0.10]) {
        translate([pi_x+53.5-3.5,pi_y-1.8,pi_top]) cube([7,12,6]);
        translate([pi_x+7,pi_y+49.2,pi_top]) cube([51,5.1,8.5]);
        translate([pi_x-1,pi_y+21,pi_z-2.8]) cube([15,14,2.8]);
        translate([pi_x+37,pi_y+20,pi_top]) cube([16,17,6]);
        for (p=gpio_pins)
            cylinder_at([pi_x+p[0],pi_y+p[1]],pi_top+2.5,10,2.5);
    }
    // 1 mm underside allowance, leaving the intentional Pi support-pad contacts.
    color([0.10,0.22,0.14]) difference() {
        translate([pi_x,pi_y,pi_z-1]) rounded_prism(85,56,1,3);
        for (p=pi_holes) cylinder_at([pi_x+p[0],pi_y+p[1]],pi_z-1-eps,
                                    1+2*eps,6.0);
    }
    color([0.65,0.67,0.70]) for (p=pi_holes)
        cylinder_at([pi_x+p[0],pi_y+p[1]],pi_top,3.2,5.8);
}
module ir_reference() {
    ir_transform() {
        color([0.04,0.05,0.06]) difference() {
            translate([0,0,ir_bottom]) rounded_prism(25.4,17.78,pcb_thickness,2.54);
            for (p=ir_holes) cylinder_at(p,ir_bottom-eps,pcb_thickness+2*eps,2.5);
        }
        color([0.9,0.88,0.78]) translate([0.81,2.89,ir_top]) cube([7.5,12,5.6]);
        color([0.04,0.05,0.06]) {
            translate([14.732-2.5,8.89-2,ir_top]) cube([5,4,3.5]);
            // Existing right-angle header + horizontal Dupont sockets in photos.
            for (x=[6.35,8.89,11.43,13.97])
                translate([x-1.25,2.54-12,ir_top+0.8]) cube([2.5,12,2.5]);
            // Solder ends below the right-angle header on the PCB back.
            translate([4.8,0.5,ir_bottom-1.5]) cube([10.8,4,1.5]);
        }
        color([0.7,0.9,0.92]) {
            cylinder_at([21.844,8.89],ir_top,1.2,2.3);
            translate([24.13,8.89,ir_top+0.8])
                rotate([0,90,0]) cylinder(h=2.2,d=1.7);
        }
        color([0.65,0.67,0.70]) for (p=ir_holes)
            cylinder_at(p,ir_bottom-1.2,1.2,4.0);
    }
}
module gpio_bend_keepout() {
    for (p=gpio_pins) translate([pi_x+p[0]-1.5,pi_y+p[1]-1.5,pi_top+12.5])
        cube([3,7,gpio_wire_height-12.5]);
}
module hardware_reference() { pi_reference(); ir_reference(); }
module wall_head_reference() {
    for (p=[[wall_screw_left_x,keyhole_entry_y+keyhole_travel],
            [wall_screw_right_x,keyhole_entry_y+keyhole_travel],
            [wall_lock_x,wall_lock_y]]) {
        cylinder_at(p,wall_head_standoff,wall_head_height,8.5);
        cylinder_at(p,-eps,wall_head_standoff+eps,4.0);
    }
}
module optical_paths() {
    cylinder_at(ir_led,ir_top+1.2+eps,body_depth+lid_thickness-ir_top,1);
    cylinder_at(ir_receiver,ir_top+3.5+eps,body_depth+lid_thickness-ir_top,2.5);
    translate([-1,ir_led[1],ir_top+0.8])
        rotate([0,90,0]) cylinder(h=ir_x-26.33+1-eps,d=1);
}
module support_ring(p,z,d,pilot) {
    difference() {
        cylinder_at(p,z,0.10,d-eps);
        cylinder_at(p,z-eps,0.10+2*eps,pilot+hole_compensation+eps);
    }
}
module missing_support_material() {
    difference() {
        union() { for (p=pi_holes)
            support_ring([pi_x+p[0],pi_y+p[1]],pi_z-0.12,5.8,pi_pilot); }
        base();
    }
    difference() {
        union() { for (p=ir_holes)
            support_ring(ir_xy(p),ir_top+eps,ir_boss_diameter,ir_pilot); }
        lid_assembled();
    }
}
module assembly(explode=0) {
    color([0.75,0.78,0.80]) base();
    if (show_electronics) pi_reference();
    translate([0,0,explode]) {
        color([0.92,0.92,0.88]) lid_assembled();
        if (show_electronics) ir_reference();
    }
}
module metadata() {
    echo(CAD_METADATA=[
        ["revision",2], ["units","mm"],
        ["assembled_dimensions_mm",[case_width,case_height,body_depth+lid_thickness]],
        ["body_depth_mm",body_depth], ["lid_thickness_mm",lid_thickness],
        ["wall_mm",wall], ["back_mm",back_thickness],
        ["pi_origin_mm",[pi_x,pi_y,pi_z]], ["pi_pcb_top_mm",pi_top],
        ["pi_hole_centres_mm",[for(p=pi_holes) [pi_x+p[0],pi_y+p[1]]]],
        ["pi_hole_pitch_mm",[58,49]], ["pi_spacer_height_mm",2],
        ["ir_origin_mm",[ir_x,ir_y,ir_bottom]], ["ir_rotation_deg",180],
        ["ir_pcb_top_mm",ir_top], ["ir_gap_to_lid_mm",ir_gap_to_lid],
        ["ir_hole_centres_relative_to_pcb_mm",ir_holes],
        ["ir_hole_centres_mm",[for(p=ir_holes) ir_xy(p)]],
        ["ir_front_led_mm",[ir_led[0],ir_led[1],ir_top+1.2]],
        ["ir_receiver_mm",[ir_receiver[0],ir_receiver[1],ir_top+3.5]],
        ["gpio_pin_centres_mm",[for(p=gpio_pins) [pi_x+p[0],pi_y+p[1]]]],
        ["gpio_wire_height_measured_mm",gpio_wire_height],
        ["gpio_lid_clearance_mm",body_depth-pi_top-gpio_wire_height],
        ["heatsink_keepout_mm",[pi_x+15,pi_y+19,pi_top,20,21,heatsink_height]],
        ["lid_hole_centres_mm",lid_holes],
        ["wall_screw_centres_mm",[[wall_screw_left_x,keyhole_entry_y+keyhole_travel],
                                  [wall_screw_right_x,keyhole_entry_y+keyhole_travel]]],
        ["wall_lock_centre_mm",[wall_lock_x,wall_lock_y]],
        ["wall_keyhole_travel_mm",keyhole_travel],
        ["wall_head_standoff_mm",wall_head_standoff],
        ["wall_head_max_height_mm",wall_head_height]
    ]);
}

if (part=="metadata") metadata();
else if (part=="base") base();
else if (part=="lid") lid_print();
else if (part=="fit_coupon") fit_coupon();
else if (part=="pi_screw_spacers") pi_screw_spacers();
else if (part=="hardware") hardware_reference();
else if (part=="pi_hardware") pi_reference();
else if (part=="ir_hardware") ir_reference();
else if (part=="check_case") intersection() {
    intersection() {
        base();
        translate([-1,-1,-1]) cube([case_width+2,case_height+2,body_depth+1-eps]);
    }
    lid_assembled();
}
else if (part=="check_pi_case") intersection() {
    union() { base(); lid_assembled(); }
    union() { translate([0,0,eps]) pi_reference(); gpio_bend_keepout(); }
}
else if (part=="check_ir_case") intersection() {
    union() { base(); lid_assembled(); }
    translate([0,0,-eps]) ir_reference();
}
else if (part=="check_electronics") intersection() {
    union() { pi_reference(); gpio_bend_keepout(); }
    ir_reference();
}
else if (part=="check_wall_mount") intersection() {
    union() { base(); lid_assembled(); pi_reference(); ir_reference(); }
    wall_head_reference();
}
else if (part=="check_optical_paths") intersection() {
    union() { base(); lid_assembled(); pi_reference(); }
    optical_paths();
}
else if (part=="check_supports") missing_support_material();
else if (part=="exploded") assembly(explode_distance);
else assembly();
