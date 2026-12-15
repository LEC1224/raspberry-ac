// ESP32 AC / shelf enclosure, mm. X right, Y up, Z forward.
// The main optical axis is +X. The auxiliary emitter faces +Z.
// The three case parts and both test prints are in their bed orientations.
/* [Output] */
part = "assembly"; // [assembly,exploded,base,lid,ir_slide,fit_gauge,snap_sample]
electronics = true;
/* [Measured PCB and fit] */
pcb_l = 51;
pcb_w = 29;
pcb_t = 1.6;
edge_gap = .55;
cap_gap = .40;
slide_gap = .35;
extra_depth = 0; // [0:0.5:6]
/* [Fasteners] */
m2_pilot = 1.70;
bite = .50; // [0.35:0.05:0.6]
/* [Hidden] */
$fn=40;
eps=.02;
W=66; H=64; D=34+extra_depth;
back=2.4; wall=2.2; face=2.2; lip=1.25;
B=D-face;
r=4.2;
pcx=W/2; pcy=42.2;
x0=pcx-pcb_l/2; x1=pcx+pcb_l/2;
y0=pcy-pcb_w/2; y1=pcy+pcb_w/2;
seat=B-8.3;
pt=seat+pcb_t;
pad_l=4.3; pad_w=3.8;
clip_x=[13.25,W-13.25]; clip_w=6.5;
heads=[for(x=[W/2-23.5,W/2+23.5]) [x,43]];
// Transceiver local X runs along global Z, local Y points downwards.
iry=15.8; irz=B-27.5;
panel_t=2.6; ir_gap=6.4; ir_t=1.6;
irtop=W-panel_t-ir_gap; irback=irtop-ir_t;
ir_holes=[[22.733,2.921],[22.860,15.240]];
led=irz+21.844; eye=irz+14.732;
view_angle=15;
panel_min=5.45; panel_max=26.15;
dhy=15.25; dhx=2.85; dhz=6.4;
port_lo=pt-4.9;
assert(pcb_l>=50 && pcb_l<=52 && pcb_w>=28 && pcb_w<=29.3);
assert(pcb_t>=1.2 && pcb_t<=1.8 && edge_gap>=.3 && edge_gap<=.7 && cap_gap>=.2);
assert(extra_depth>=0 && extra_depth<=6 && slide_gap>=.2 && slide_gap<=.48);
assert(irtop+5.6<=W-panel_t-.8+eps && irz+26.33<B-.6);
assert(seat-back>=21 && pt+5<=B-1.4);
assert(y0>26.9 && x0-edge_gap-1.6>wall);
assert(m2_pilot>=1.5 && m2_pilot<=2 && bite>=.35 && bite<=.60);

module block(x,y,z,l,w,h) { translate([x,y,z]) cube([l,w,h]); }
module post(x,y,z,d,h) { translate([x,y,z]) cylinder(d=d,h=h); }
module rr(w,h,rad) {
    hull() for(x=[rad,w-rad],y=[rad,h-rad]) translate([x,y]) circle(r=rad);
}
module slab(x,y,z,l,w,h,rad) { translate([x,y,z]) linear_extrude(h) rr(l,w,rad); }
module outline(i=0) { translate([i,i]) rr(W-2*i,H-2*i,r-i); }
module vslot(x,y,z,len,d,h) {
    hull() for(a=[-1,1]) post(x,y+a*(len-d)/2,z,d,h);
}
module hslot(x,y,z,len,d,h) {
    hull() for(a=[-1,1]) post(x+a*(len-d)/2,y,z,d,h);
}
module along_x(x,y,z,d,len) {
    translate([x,y,z]) rotate([0,90,0]) cylinder(d=d,h=len);
}
module ir_axes() {
    multmatrix([[0,0,1,0],[0,-1,0,iry+8.89],[1,0,0,irz],[0,0,0,1]]) children();
}
// Aligned sections form true 45-degree edge breaks, including on the bed face.
// Each section gives [height, outward offset]. Keep the corner vertices distinct.
function section(l,w,r,z,k,n) = [
    for (q=[0:3], i=[0:n])
        let(a=90*q+i*90/n)
        [(q==0||q==3?l-r:r)+(r+k)*cos(a),
         (q<2?w-r:r)+(r+k)*sin(a),z]
];
module loft(l,w,rad,levels,n=7) {
    r0=min(rad,min(l,w)/2-.01);
    p=4*(n+1); last=len(levels)-1;
    polyhedron(
        points=[for(v=levels) each section(l,w,r0,v[0],v[1],n)],
        faces=concat([[for(i=[0:p-1]) i]],
            [for(j=[0:last-1],i=[0:p-1])
                let(a=j*p+i,b=j*p+(i+1)%p) each [[a,a+p,b+p],[a,b+p,b]]],
            [[for(i=[p-1:-1:0]) last*p+i]]),convexity=6);
}
module opening(x,y,l,w,rad,h,c=.32) {
    translate([x,y,0]) loft(l,w,rad,
        [[-eps,c+eps],[c,0],[h-c,0],[h+eps,c+eps]]);
}
// Chamfer the free end and corners of standing ribs without weakening the foot.
module rib(x,y,z,l,w,h,top=true,c=.30) {
    translate([x,y,z]) loft(l,w,c+.04,top?
        [[0,0],[h-c,0],[h,-c]]:[[0,-c],[c,0],[h,0]],1);
}
module prism_x(x,len) {
    multmatrix([[0,0,1,x],[1,0,0,0],[0,1,0,0],[0,0,0,1]])
        linear_extrude(len) children();
}
module four_corners() {
    for(a=[0,1], b=[0,1])
        translate([a?x1:x0,b?y1:y0,0]) scale([a?-1:1,b?-1:1,1]) children();
}
module corner_pads(z,h,top=true) { four_corners() rib(0,0,z,pad_l,pad_w,h,top); }
module fences(z,h) {
    four_corners() {
        rib(-edge_gap-1.55,-edge_gap-1.55,z,1.55,pad_w+edge_gap+1.55,h);
        rib(-edge_gap-.05,-edge_gap-1.55,z,pad_l+edge_gap+.05,1.55,h);
    }
}
module wall_mounts() {
    for(p=heads) {
        opening(p[0]-4.6,p[1]-10.6,9.2,9.2,4.6,back);
        opening(p[0]-2.3,p[1]-8.3,4.6,10.6,2.3,back);
    }
}
// Recessed tie track keeps the back flat. The narrow roof bridges 3.6 mm.
module tie_cut() {
    for(y=[6.65,23.85]) opening(30.8,y-1.1,3.6,2.2,.25,back,.22);
    translate([30.8,5.55,0]) loft(3.6,19.4,.28,[[-eps,.32],[.3,0],[1.2,0]]);
}
module sensor_seat() {
    rib(29.5,dhy-5.0,back-eps,6.6,10,dhz-back+eps);
    for(y=[dhy-8.1-1.35,dhy+8.1])
        rib(5.3,y,back-eps,23,1.35,9.4-back+eps);
    for(y=[dhy-4.9,dhy+3.1]) rib(9.2,y,back-eps,15.2,1.8,dhz-back-.6+eps);
    // Warm air escapes upwards from the ESP bay. Leave a wiring throat at the right.
    rib(wall-eps,25.15,back-eps,34.8,1.35,B-back-2.8);
}
// Profile in (depth from right face, height). An outward chamfer and two
// inner ledges capture the flanges. The slide enters from the open front.
module track_shape(clearance=false) {
    g=clearance?slide_gap:0;
    a=panel_min-g; b=panel_max+g;
    t=clearance?-.1:0;
    d=clearance?panel_t+g:panel_t;
    offset=clearance?.12:0;
    polygon([[t,a+(clearance?-.4:.35)],[.35,a],[1-offset,a],[2.5-offset,a-1.5],[d,a-1.5],
             [d,b+1.5],[2.5-offset,b+1.5],[1-offset,b],[.35,b],[t,b+(clearance?.4:-.35)]]);
}
module track_cut() {
    translate([W,0,back]) mirror([1,0,0]) linear_extrude(B-back+eps) track_shape(true);
    block(W-5,5.85,back,5+eps,19.9,B-back+eps);
}
module shell() {
    difference() {
        rounded_shell();
        track_cut();
        // U aperture is open in the print direction. The lid closes its top.
        rotate([0,90,0]) opening(-B-2,pcy-8.8,B+2-port_lo,17.6,1.15,wall,.48);
        translate([0,H,0]) rotate([90,0,0]) for(i=[0:7])
            opening(19+4*i-1.12,7.5,2.24,B-12.5,1.12,wall);
        rotate([0,90,0]) for(y=[9.4,13.3,17.2,21.1])
            opening(4.8-B,y-1,B-15,2,1,wall);
        for(x=[7:3.6:25.1]) opening(x-1.05,dhy-5.5,2.1,11,1.05,back);
        for(x=[19:4:47]) opening(x-1,43-7.7,2,15.4,1,back);
        wall_mounts();
        tie_cut();
        catches(true);
        release_cut(10);
        translate([W,0,0]) mirror([1,0,0]) release_cut(36.5);
    }
}
module rounded_shell() {
    union() {
        difference() {
            loft(W,H,r,[[0,-.95],[.95,0],[B-.35,0],[B,-.35]],10);
            translate([wall,wall,back]) loft(W-2*wall,H-2*wall,r-wall,
                [[0,0],[B-back-.45,0],[B-back+eps,.45+eps]],10);
        }
        // Local thickening for both side tracks.
        block(W-4.7,2,back-eps,3.2,4.05,B-back+eps);
        block(W-4.7,25.65,back-eps,3.2,3.8,B-back+eps);
        corner_pads(back-eps,seat-back+eps);
        fences(back-eps,pt-back+.3+eps);
        sensor_seat();
    }
}
// Local profile axes are distance from the outer wall and depth behind the seam.
// Sloping faces on BOTH sides let a pick release the catches without access holes.
// Inset the end profiles for 0.18 mm side bevels. Keep the root fused to the lid.
function arm(c) = [[2.50+c,-eps],[2.50+c,11.56+.4*c],[wall-bite+c,12.4+.4*c],
                   [wall-bite+c,12.9-.2*c],[2.67+.65*c,15.1-c],[3.54-.4*c,15.1-c],
                   [3.9-c,14.74-.4*c],[3.9-c,.85-.4*c],[4.75-1.4*c,-eps]];
module latch(x) {
    h=clip_w/2;
    polyhedron(
        points=[for(end=[[-h,.18],[.18-h,0],[h-.18,0],[h,.18]])
                    for(p=arm(end[1])) [x+end[0],p[0],p[1]]],
        faces=concat([[for(i=[8:-1:0]) i]],
            [for(j=[0:2],i=[0:8]) let(a=9*j+i,b=9*j+(i+1)%9)
                each [[a,b,b+9],[a,b+9,a+9]]],
            [[for(i=[27:35]) i]]),convexity=6);
}
module socket(x) {
    prism_x(x-clip_w/2-.4,clip_w+.8)
        polygon([[wall+.2,11.39],[1.25,12.54],[1.25,13.83],[wall+.2,14.98]]);
}
module catches(cut=false) {
    for(x=clip_x, up=[0,1])
        translate([0,up?H:0,B]) scale([1,up?-1:1,-1])
            if(cut) socket(x); else latch(x);
}
// Two small radiused recesses let a fingernail or plastic pick lift the seam.
module release_cut(y){
    translate([0,y,B]) rotate([0,90,0])
        loft(1.45,11,.62,[[-eps,.32],[.32,0],[1.24,0],[1.6,-.36]]);
}
module locate_lid() {
    for(x=[wall+.35,W-wall-.35-lip]) {
        rib(x,30,B-2.8,lip,4,2.8+eps,false);
        rib(x,51.8,B-2.8,lip,5,2.8+eps,false);
    }
    for(y=[wall+.35,H-wall-.35-lip]) rib(22,y,B-2.8,22,lip,2.8+eps,false);
}
module lid() {
    difference() {
        union() {
            translate([0,0,B]) loft(W,H,r,[[0,-.35],[.35,0],[face-.95,0],[face,-.95]],10);
            locate_lid();
            catches();
            corner_pads(pt+cap_gap,B-pt-cap_gap+eps,false);
        }
        translate([0,0,B]) {
            for(i=[0:7]) opening(6.6+i*3.65-1.075,dhy-7.2,2.15,14.4,1.075,face);
            for(y=[43.3,47.5,51.7]) opening(W/2-16,y-1.125,32,2.25,1.125,face);
            opening(irtop-2.25,iry-6.1,7.45,12.2,3.15,face,.45);
        }
    }
}
// Test these two small pieces with the same print orientations as the case.
// Press with their outside edges flush and separate by rocking the two flanges.
module snap_sample(){
    difference(){
        union() {
            rib(0,0,0,15,9,2.2);
            translate([0,0,2]) loft(15,wall,.38,[[0,0],[15.65,0],[16,-.35]],2);
        }
        translate([0,0,18]) mirror([0,0,1]) socket(7.5);
    }
    translate([20,0,0]) {
        loft(15,9,1,[[0,-.95],[.95,0],[face-.35,0],[face,-.35]]);
        translate([0,0,face]) latch(7.5);
    }
}
module slide() {
    difference() {
        union() {
            translate([W,0,back+.3]) mirror([1,0,0])
                linear_extrude(B-back-.6) track_shape();
            ir_axes() for(p=ir_holes) translate([p[0],p[1],irtop]) {
                cylinder(d1=4.6,d2=5,h=.20);
                translate([0,0,.19]) cylinder(d=5,h=ir_gap-.19+eps);
            }
        }
        // Break the two short ends without changing the bearing ledges.
        for(front=[0,1]) translate([W,0,front?B-.3:back+.3])
            scale([1,1,front?-1:1]) rotate([-90,0,0]) linear_extrude(H)
                polygon([[-.45,.05],[.05,.05],[.05,-.45]]);
        ir_axes() {
            for(p=ir_holes) {
                post(p[0],p[1],irtop-eps,m2_pilot,ir_gap+.32);
                translate([p[0],p[1],irtop-eps])
                    cylinder(d1=m2_pilot+.44,d2=m2_pilot,h=.22);
            }
            // Join the narrow emitter throat to a wider receiver window.
            translate([0,0,W-panel_t]) {
                opening(17.65,8.89-3.25,8.4,6.5,1.8,panel_t,.38);
                opening(10.3,8.89-6.0,8.9,12,3,panel_t,.38);
            }
        }
    }
}
module lid_print() { translate([0,H,D]) rotate([180,0,0]) lid(); }
module slide_print() {
    // (X,Y,Z) -> (Z,Y,-X)
    translate([-back-.3,-panel_min+1.5,W]) rotate([0,90,0]) slide();
}
module gauge() {
    // Hold this open frame in the hand. Headers and jumpers pass through.
    difference() {
        union(){
            difference(){
                slab(x0-edge_gap-2.1,y0-edge_gap-2.1,0,pcb_l+2*edge_gap+4.2,pcb_w+2*edge_gap+4.2,4,2.1);
                block(x0-edge_gap,y0-edge_gap,-eps,pcb_l+2*edge_gap,pcb_w+2*edge_gap,4+2*eps);
                block(x0-edge_gap-2.2,pcy-8.8,-eps,4,17.6,4+2*eps);
            }
            corner_pads(0,1.35);
            four_corners() block(-edge_gap-.15,0,0,edge_gap+.3,pad_w,1.35);
            post(x1+5,pcy,0,7.5,7);
            block(x1+1.5,pcy-2,0,4.2,4,4);
        }
        post(x1+5,pcy,1,m2_pilot,6+eps);
    }
}

// Solid reference envelopes used by build.py. Contacts at seating planes
// are intentional. The board in the photo has two rows of 15 header pins.
module esp_ref() {
    slab(x0,y0,seat,pcb_l,pcb_w,pcb_t,1.4);
    block(x1-25.7,pcy-9.15,pt-eps,25.7,18.3,4.35);
    block(x0+6.6,pcy-10,pt-eps,18.9,20,3.8);
    block(x0-1.6,pcy-4.9,pt-eps,8.5,9.8,3.6);
    for(y=[y0+5.9,y1-5.9]) block(x0+.7,y-1.8,pt-eps,5,3.6,3.8);
    for(y=[pcy-12.7,pcy+12.7]){
        block(pcx-19.35,y-1.45,seat-9.2,38.7,2.9,9.2+eps);
        block(pcx-19.35,y-1.45,pt-eps,38.7,2.9,1.8);
    }
}
module wiring() {
    // Conservatively reserve both entire rows for 20.0 mm sockets and bends.
    for(y=[pcy-12.7,pcy+12.7])
        block(pcx-19.7,y-1.7,seat-20,39.4,3.4,20);
    // Area behind the four straight sockets on the IR board, including a bend.
    ir_axes() block(4.7,.8,irback-19.5,10.95,3.48,19.5);
    // The DHT connector continues toward +X. Fold the wires toward the back.
    block(dhx+48.9,dhy-4.1,3.35,3.25,8.2,7.85);
    // Turn toward the centre below the lower-right ESP corner, then up.
    block(41,dhy-3,3.35,dhx+52.15-41,10,3.2);
    block(41,dhy+4,3.35,11.5,8,3.2);
}
module usb_plug() {
    block(-13,pcy-7.9,pt+1.5-4.75,x0+13,15.8,9.5);
}
module ir_ref() {
    ir_axes() {
        difference(){
            translate([0,0,irback]) rounded_ir();
            for(p=ir_holes) post(p[0],p[1],irback-eps,2.5,ir_t+2*eps);
        }
        block(.81,2.89,irtop-eps,7.5,12,5.6+eps);
        block(12.232,6.89,irtop-eps,5,4,3.5+eps);
        block(4.8,.85,irback-14.3,10.8,3.4,14.3+eps);
        post(21.844,8.89,irtop-eps,2.3,1.2+eps);
        block(23.55,7.7,irtop-eps,1.8,2.38,1.75);
        along_x(24.13,8.89,irtop+.8,1.7,2.2);
        for(p=ir_holes) post(p[0],p[1],irback-1.55,4,1.55+eps);
    }
}
module rounded_ir(){ linear_extrude(ir_t) rr(25.4,17.78,2.54); }
module dht_ref(){
    // White body, V182 carrier, in-line three-way connector and flexible lead exit.
    block(dhx,dhy-7.55,dhz+1.6-eps,25.1,15.1,8.2);
    block(dhx+10,dhy-6.55,dhz,26.8,13.1,1.6);
    block(dhx+33.9,dhy-4.1,dhz+1.6-eps,15,8.2,3.2+eps);
    block(dhx+35.5,dhy-6,dhz-1.7,1.3,12,1.7+eps);
}
module heads_ref(){
    // Check entry and full six mm travel with shanks and heads installed.
    for(p=heads) {
        vslot(p[0],p[1]-3,2.7,14.5,8.5,3);
        vslot(p[0],p[1]-3,-1,10,4,3.7+eps);
    }
}
// Expand a finite aperture from each lens to 0.2 mm past the housing.
// The probe tests plastic clearance only, not the optical performance.
module cone(len,d){
    cylinder(h=len,d1=d,d2=d+2*len*tan(view_angle),$fn=80);
}
module rays(){
    translate([irtop+1.22,iry,led]) rotate([0,90,0]) cone(W-irtop-1.22+.2,2);
    translate([irtop+3.52,iry,eye]) rotate([0,90,0]) cone(W-irtop-3.52+.2,3);
    translate([irtop+.8,iry,irz+26.35]) cone(D-irz-26.35+.2,1.4);
}
module ring(x,y,z,d,hole,h=.14){
    difference(){ post(x,y,z,d,h); post(x,y,z-eps,hole,h+2*eps); }
}
module ir_bearings(){
    ir_axes() for(p=ir_holes) ring(p[0],p[1],irtop+.04,4.56,m2_pilot+.46);
}
module meta(){
    echo(SHELF_AC=[
        ["units","mm"],["size",[W,H,D]],["base_depth",B],["back",back],
        ["pcb",[pcb_l,pcb_w,pcb_t]],["esp_min",[x0,y0,seat]],["esp_top",pt],
        ["esp_pads",[pad_l,pad_w]],["edge_clearance",edge_gap],["cap_clearance",cap_gap],
        ["under_board",seat-back],["plug_aperture",[17.6,B-port_lo]],
        ["plug_test",[15.8,9.5]],["ir_face_x",irtop],["ir_center_y",iry],["ir_origin_z",irz],
        ["ir_screw_xy",ir_holes],["ir_panel_thickness",panel_t],
        ["probe_half_angle_degrees",view_angle],
        ["slide_y",panel_min-1.5],["slide_z",back+.3],["slide_clearance",slide_gap],
        ["dht_origin",[dhx,dhy,dhz]],["clip_centers",clip_x],["clip_width",clip_w],
        ["clip_engagement",bite],["wall",wall],["wall_heads",heads],
        ["m2_pilot",m2_pilot]
    ]);
}
module preview(open=0) {
    color("Gainsboro") shell();
    if(electronics) {
        color("#28343d") esp_ref();
        color("Ivory") dht_ref();
    }
    translate([0,0,open*.45]){
        color("#326b69") slide();
        if(electronics) color("#203336") ir_ref();
    }
    translate([0,0,open]) color("White") lid();
}
if(part=="base") shell();
else if(part=="lid") lid_print();
else if(part=="ir_slide") slide_print();
else if(part=="fit_gauge") gauge();
else if(part=="metadata") meta();
else if(part=="esp") esp_ref();
else if(part=="ir") ir_ref();
else if(part=="dht") dht_ref();
else if(part=="wire") wiring();
else if(part=="usb") usb_plug();
else if(part=="heads") heads_ref();
else if(part=="rays") rays();
else if(part=="ir_bearings") ir_bearings();
else if(part=="snap_sample") snap_sample();
else if(part=="assembly") preview();
else if(part=="exploded") preview(45);
else assert(false,"Unknown part");
