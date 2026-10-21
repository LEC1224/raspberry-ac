// Raspberry AC wall enclosure, revision 1. All dimensions in millimetres.
// Raspberry Pi 3 B+ and Adafruit 5990. See README.md for source dimensions.
// The electronics shown in assembly views are reference envelopes, not parts.

/* [View / export] */
part = "assembly"; // [assembly,exploded,base,lid,fit_coupon,hardware,check_case,check_hardware]
show_electronics = true;
explode_distance = 26;

/* [Enclosure] */
case_width = 104;
case_height = 108;
body_depth = 40;
wall = 2.4;
back_thickness = 2.8;
lid_thickness = 2.4;
corner_radius = 5;
lip_depth = 3;
lip_thickness = 1.2;
fit_clearance = 0.30; // Per side, between locating lip and body.

/* [Printed screw pilots] */
pi_pilot = 2.15; // M2.5 x 8 machine screw; tap or form thread gently.
ir_pilot = 1.70; // M2 x 8; the Adafruit board has 2.5 mm drilled holes.
lid_pilot = 2.60; // M3 x 10 machine screw.
hole_compensation = 0.00; // Add to printed hole diameters if your printer needs it.

/* [Board placement] */
pi_x = 8;
pi_y = 12;
pi_standoff_height = 7;
ir_x = 72;
ir_y = 79;
ir_board_underside = 31;
pcb_thickness = 1.6;

/* [Wall mount] */
wall_screw_shank = 4.6; // For approximately 4 mm wall screws.
wall_screw_head = 9.0; // Pan/button head no wider than 8.5 mm.
keyhole_travel = 6;
wall_screw_left_x = 18;
wall_screw_right_x = 65;
keyhole_entry_y = 92;
wall_lock_x = 52;
wall_lock_y = 6; // Optional third screw to stop the case being lifted off.

/* [Hidden] */
$fn = 64;
eps = 0.02;
pi_z = back_thickness + pi_standoff_height;
pi_holes = [[3.5,3.5],[61.5,3.5],[3.5,52.5],[61.5,52.5]];
// Taken directly from Adafruit's Eagle file, including the 0.127 mm X offset.
ir_holes = [[22.733,2.921],[22.860,15.240]];
lid_holes = [[5.5,6],[case_width-5.5,6],
             [5.5,case_height-6],[case_width-5.5,case_height-6]];
lid_boss_diameter = 8;
ir_led = [ir_x+21.844,ir_y+8.890];
ir_receiver = [ir_x+14.732,ir_y+8.890];

assert(case_width >= 104 && case_height >= 108,
       "This placement requires at least a 104 x 108 mm case.");
assert(ir_board_underside+pcb_thickness+5.6 < body_depth,
       "Increase body_depth: the Adafruit component envelope touches the lid.");
assert(pi_z > 8, "Keep clearance under the Pi and its microSD socket.");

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

module wall_keyhole(x) {
    cylinder_at([x,keyhole_entry_y],-eps,back_thickness+2*eps,
                wall_screw_head+hole_compensation);
    hull() for (y=[keyhole_entry_y,keyhole_entry_y+keyhole_travel])
        cylinder_at([x,y],-eps,back_thickness+2*eps,
                    wall_screw_shank+hole_compensation);
}

module port_cuts() {
    // Cutouts extend inward far enough to clear the recessed connector faces.
    // Micro USB: nominal X centre 10.6 mm from Pi PCB origin.
    translate([pi_x+10.6-9,-eps,pi_z-1.0]) cube([18,pi_y+4,12]);
    // Full-size HDMI, X centre 32 mm.
    translate([pi_x+32-12,-eps,pi_z-1.0]) cube([24,pi_y+4,13]);
    // 3.5 mm audio, X centre 53.5 mm.
    translate([pi_x+53.5-7,-eps,pi_z-1.0]) cube([14,pi_y+4,14]);
    // Ethernet and two stacked USB pairs; ribs between openings shorten bridges.
    for (span=[[pi_y+2,pi_y+19.8],
               [pi_y+21.5,pi_y+37.5],
               [pi_y+39.2,pi_y+55.5]])
        translate([case_width-wall-eps,span[0],pi_z-0.2])
            cube([wall+2*eps,span[1]-span[0],20.0]);
    // microSD slides out towards the left; leave room for a fingertip/tweezers.
    translate([-eps,pi_y+28-10,pi_z-4.6]) cube([wall+2*eps,20,7.5]);
    // A separate aperture also exposes the side-firing IR emitter.
    translate([case_width-wall-eps,ir_led[1]-5.5,
               ir_board_underside+0.8]) cube([wall+2*eps,11,6.6]);
}

module vent_cuts() {
    // Wall-mounted: Y+ is up. Air enters below and leaves through the top.
    for (x=[16:8:88]) {
        translate([x-1.6,case_height-wall-eps,15]) cube([3.2,wall+2*eps,13]);
        translate([x-1.6,-eps,25]) cube([3.2,wall+2*eps,9]);
    }
    for (y=[73,81,89])
        translate([-eps,y-1.6,16]) cube([wall+2*eps,3.2,12]);
}

module ir_supports() {
    // Tapered pillars and a low rib stiffen the tall, two-hole mount.
    for (p=ir_holes) translate([ir_x+p[0],ir_y+p[1],back_thickness-eps]) {
        cylinder(h=ir_board_underside-back_thickness+eps,d1=10,d2=5.6);
    }
    hull() for (p=ir_holes)
        cylinder_at([ir_x+p[0],ir_y+p[1]],back_thickness-eps,
                    ir_board_underside-back_thickness-4,3.0);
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
            ir_supports();
            for (p=lid_holes)
                cylinder_at(p,back_thickness-eps,body_depth-back_thickness+eps,
                            lid_boss_diameter);
        }
        port_cuts();
        vent_cuts();
        for (p=pi_holes)
            cylinder_at([pi_x+p[0],pi_y+p[1]],pi_z-6.6,6.6+eps,
                        pi_pilot+hole_compensation);
        for (p=ir_holes)
            cylinder_at([ir_x+p[0],ir_y+p[1]],ir_board_underside-6.6,6.6+eps,
                        ir_pilot+hole_compensation);
        for (p=lid_holes)
            cylinder_at(p,body_depth-8,8+eps,lid_pilot+hole_compensation);
        wall_keyhole(wall_screw_left_x);
        wall_keyhole(wall_screw_right_x);
        cylinder_at([wall_lock_x,wall_lock_y],-eps,back_thickness+2*eps,
                    wall_screw_shank+hole_compensation);
    }
}

module front_optical_window() {
    // Broad open aperture: do not put ordinary printed plastic over the optics.
    translate([ir_x+10,ir_y+2,body_depth-eps])
        rounded_prism(18,14,lid_thickness+2*eps,2.5);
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
        }
        front_optical_window();
        for (p=lid_holes) {
            cylinder_at(p,body_depth-eps,lid_thickness+2*eps,
                        3.4+hole_compensation);
            // Cut the lip away from the base's corner bosses.
            cylinder_at(p,body_depth-lip_depth-eps,lip_depth+eps,
                        lid_boss_diameter+2*fit_clearance);
        }
        // Vent field over the Pi, kept clear of the IR bay and corner screws.
        for (y=[27:7:69]) translate([20,y,body_depth-eps])
            rounded_prism(60,2.8,lid_thickness+2*eps,1.4);
    }
}

module lid_print() {
    // Outer face on the bed; locating lip grows upwards, so it needs no support.
    translate([0,case_height,body_depth+lid_thickness])
        rotate([180,0,0]) lid_assembled();
}

module fit_coupon() {
    // Low-cost trial of all three pilots and the actual Adafruit hole pattern.
    difference() {
        union() {
            rounded_prism(64,25,2.4,3);
            for (p=ir_holes) cylinder_at([p[0]+2,p[1]+2],2.4-eps,7+eps,5.6);
            for (x=[38,48,58]) cylinder_at([x,12.5],2.4-eps,8+eps,7);
        }
        for (p=ir_holes) cylinder_at([p[0]+2,p[1]+2],2.4+0.4,7.1,
                                    ir_pilot+hole_compensation);
        for (i=[0:2]) cylinder_at([38+10*i,12.5],2.4+0.4,8.1,
                                [ir_pilot,pi_pilot,lid_pilot][i]+hole_compensation);
    }
}

module pi_reference() {
    color([0.12,0.40,0.25]) difference() {
        translate([pi_x,pi_y,pi_z]) rounded_prism(85,56,pcb_thickness,3);
        for (p=pi_holes) cylinder_at([pi_x+p[0],pi_y+p[1]],pi_z-eps,
                                    pcb_thickness+2*eps,2.75);
    }
    color([0.65,0.67,0.70]) {
        for (y=[29,47]) translate([pi_x+69,pi_y+y-7.3,pi_z+pcb_thickness])
            cube([18,14.6,16]);
        translate([pi_x+65,pi_y+3,pi_z+pcb_thickness]) cube([22,17,13.5]);
        translate([pi_x+10.6-4,pi_y-1.8,pi_z+pcb_thickness]) cube([8,5.5,5.5]);
        translate([pi_x+32-7.5,pi_y-1.8,pi_z+pcb_thickness]) cube([15,11,6.5]);
    }
    color([0.10,0.10,0.12]) {
        translate([pi_x+53.5-3.5,pi_y-1.8,pi_z+pcb_thickness]) cube([7,12,6]);
        translate([pi_x+7,pi_y+49.2,pi_z+pcb_thickness]) cube([51,5.1,8.5]);
        translate([pi_x-1,pi_y+21,pi_z-2.8]) cube([15,14,2.8]);
        translate([pi_x+28,pi_y+20,pi_z+pcb_thickness]) cube([14,14,2.2]);
    }
}

module ir_reference() {
    color([0.06,0.07,0.08]) difference() {
        translate([ir_x,ir_y,ir_board_underside])
            rounded_prism(25.4,17.78,pcb_thickness,2.54);
        for (p=ir_holes) cylinder_at([ir_x+p[0],ir_y+p[1]],
                                    ir_board_underside-eps,pcb_thickness+2*eps,2.5);
    }
    color([0.92,0.90,0.82])
        translate([ir_x+0.81,ir_y+2.89,ir_board_underside+pcb_thickness])
            cube([7.5,12,5.6]);
    color([0.03,0.04,0.05])
        translate([ir_receiver[0]-2.5,ir_receiver[1]-2,
                   ir_board_underside+pcb_thickness]) cube([5,4,3.5]);
    color([0.7,0.9,0.92]) {
        cylinder_at(ir_led,ir_board_underside+pcb_thickness,1.2,2.3);
        translate([ir_x+24.13,ir_y+8.89,ir_board_underside+pcb_thickness+0.8])
            rotate([0,90,0]) cylinder(h=2.2,d=1.7);
    }
}

module hardware_reference() {
    pi_reference();
    ir_reference();
}

module assembly(explode=0) {
    color([0.72,0.75,0.77]) base();
    if (show_electronics) hardware_reference();
    color([0.90,0.91,0.89]) translate([0,0,explode]) lid_assembled();
}

if (part=="base") base();
else if (part=="lid") lid_print();
else if (part=="fit_coupon") fit_coupon();
else if (part=="hardware") hardware_reference();
else if (part=="check_case") intersection() {
    // Exclude the intentional coplanar contact at the top of the body.
    intersection() {
        base();
        translate([-1,-1,-1]) cube([case_width+2,case_height+2,body_depth+1-eps]);
    }
    lid_assembled();
}
else if (part=="check_hardware") intersection() {
    union() { base(); lid_assembled(); }
    // 0.02 mm lifts the envelopes off their intended standoff contact faces.
    translate([0,0,eps]) hardware_reference();
}
else if (part=="exploded") assembly(explode_distance);
else assembly();
