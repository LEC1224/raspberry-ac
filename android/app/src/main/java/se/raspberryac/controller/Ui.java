package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.View;
import android.widget.ImageButton;

/** Scalable, tintable line icons and consistent touch targets without a font or SDK dependency. */
final class Ui {
    static final int INK = 0xff142f2a, PINE = 0xff123b35, GREEN = 0xff116c52,
        MINT = 0xffa7f3cf, MUTED = 0xff50675e, PAPER = 0xfff2f5f0, LINE = 0xffdce5dd;
    private Ui() { }
    static int dp(Context c, float n) { return Math.round(n * c.getResources().getDisplayMetrics().density); }
    static GradientDrawable shape(Context c, int color, float radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(c, radius)); return d;
    }
    static ImageButton iconButton(Context c, String name, String label, View.OnClickListener action) {
        ImageButton b = new ImageButton(c);
        b.setImageDrawable(icon(c, name, GREEN, 22)); b.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x26116c52), shape(c, 0x00ffffff, 24), null));
        b.setPadding(0,0,0,0); b.setMinimumWidth(dp(c,48)); b.setMinimumHeight(dp(c,48));
        b.setContentDescription(label); b.setTooltipText(label); b.setOnClickListener(action); return b;
    }
    static ImageButton info(Activity a, String title, String message) {
        return iconButton(a, "info", "About " + title, v -> new AlertDialog.Builder(a).setTitle(title)
            .setMessage(message).setPositiveButton("Close", null).show());
    }
    static Drawable icon(Context c, String name, int color, int sizeDp) {
        return new Glyph(dp(c,sizeDp), name, color);
    }
    private static final class Glyph extends Drawable {
        final int size; final String name; final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        Glyph(int size, String name, int color) {
            this.size=size; this.name=name; p.setColor(color); p.setStrokeWidth(1.8f);
            p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeCap(Paint.Cap.ROUND);
            setBounds(0,0,size,size);
        }
        void line(Canvas c,float... xy) {
            path.reset(); path.moveTo(xy[0],xy[1]);
            for (int i=2;i<xy.length;i+=2) path.lineTo(xy[i],xy[i+1]); c.drawPath(path,p);
        }
        @Override public void draw(Canvas c) {
            Rect r=getBounds(); int saved=c.save(); c.translate(r.left,r.top); c.scale(r.width()/24f,r.height()/24f);
            p.setStyle(Paint.Style.STROKE);
            switch(name) {
                case "power": c.drawArc(3,3,21,21,-52,284,false,p); line(c,12,2,12,11); break;
                case "minus": line(c,4,12,20,12); break;
                case "plus": line(c,4,12,20,12); line(c,12,4,12,20); break;
                case "pause": line(c,8,5,8,19); line(c,16,5,16,19); break;
                case "play": line(c,6,4,20,12,6,20,6,4); break;
                case "brand":
                    p.setStrokeWidth(2.2f);
                    for(int i=0;i<3;i++) {
                        float x=5+i*6; path.reset(); path.moveTo(x,19-i);
                        path.cubicTo(x-4,14-i,x+5,12-i,x+1,6-i); c.drawPath(path,p);
                    } break;
                case "energy": line(c,14,2,4.5f,13.1f,10.7f,13.1f,9.6f,22,20.2f,10,13.3f,10,14,2); break;
                case "stats":
                    c.drawRoundRect(3,12,7,20,1.3f,1.3f,p); c.drawRoundRect(10,4,14,20,1.3f,1.3f,p);
                    c.drawRoundRect(17,8,21,20,1.3f,1.3f,p); break;
                case "remote": c.drawRoundRect(6,2,18,22,3.5f,3.5f,p); c.drawRoundRect(9,5.5f,15,10,1,1,p);
                    c.drawCircle(12,15.5f,1.6f,p); break;
                case "system":
                    c.drawRoundRect(5.5f,5.5f,18.5f,18.5f,2.8f,2.8f,p); c.drawRoundRect(9,9,15,15,1.2f,1.2f,p);
                    for(int i=9;i<=15;i+=6){line(c,i,2.5f,i,5);line(c,i,19,i,21.5f);line(c,2.5f,i,5,i);line(c,19,i,21.5f,i);} break;
                case "settings":
                    path.reset();
                    for (int i=0;i<8;i++) for (int j=0;j<4;j++) {
                        double a=Math.toRadians(i*45 + new float[]{-17,-11,11,17}[j]);
                        float rad=(j==1 || j==2)?9.5f:7.4f;
                        float x=12+rad*(float)Math.cos(a),y=12+rad*(float)Math.sin(a);
                        if(i+j==0)path.moveTo(x,y);else path.lineTo(x,y);
                    }
                    path.close(); c.drawPath(path,p); c.drawCircle(12,12,3.1f,p); break;
                case "info":
                    c.drawCircle(12,12,8.6f,p); line(c,12,11,12,16); p.setStyle(Paint.Style.FILL); c.drawCircle(12,8,1.1f,p); break;
                case "home":
                    line(c,2,11,12,3,22,11); line(c,5,9,5,21,10,21,10,15,14,15,14,21,19,21,19,9); break;
                case "away":
                    line(c,10,4,4,4,4,20,10,20); line(c,9,12,21,12); line(c,16,7,21,12,16,17); break;
                case "chevron": line(c,9,6,15,12,9,18); break;
                case "network": c.drawArc(0,3,24,25,220,100,false,p); c.drawArc(4,8,20,24,220,100,false,p);
                    c.drawArc(8,13,16,21,220,100,false,p); p.setStyle(Paint.Style.FILL); c.drawCircle(12,18,1.4f,p); break;
                case "comfort": case "climate":
                    path.reset(); path.moveTo(9.3f,13); path.lineTo(9.3f,5); path.cubicTo(9.3f,1,14.7f,1,14.7f,5);
                    path.lineTo(14.7f,13); path.cubicTo(20,16.5f,16.6f,22,12,22); path.cubicTo(7.4f,22,4,16.5f,9.3f,13);
                    c.drawPath(path,p); line(c,12,8.5f,12,17); c.drawCircle(12,17,1.5f,p); break;
                case "heat": c.drawCircle(12,12,4,p); for(int i=0;i<8;i++){line(c,12,2,12,4.3f);c.rotate(45,12,12);}break;
                case "cool":
                    for(int i=0;i<6;i++){line(c,12,12,12,2.5f);line(c,9.5f,4.2f,12,6.7f,14.5f,4.2f);c.rotate(60,12,12);}break;
                case "dry":
                    path.reset();path.moveTo(12,2);path.cubicTo(10,6,5,10.5f,5,14.5f);path.cubicTo(5,23,19,23,19,14.5f);path.cubicTo(19,10.5f,14,6,12,2);c.drawPath(path,p);break;
                case "fan":
                    c.drawCircle(12,12,2,p); for(int i=0;i<3;i++){path.reset();path.moveTo(10,11);
                        path.cubicTo(1,3,14,-2,13,9.8f);c.drawPath(path,p);c.rotate(120,12,12);}break;
                case "auto": line(c,4,10,7,6,17,6,20,10);line(c,20,5.5f,20,10,15.5f,10);
                    line(c,20,14,17,18,7,18,4,14);line(c,4,18.5f,4,14,8.5f,14);break;
                default: c.drawCircle(12,12,7,p);
            }
            c.restoreToCount(saved);
        }
        @Override public int getIntrinsicWidth(){return size;}
        @Override public int getIntrinsicHeight(){return size;}
        @Override public void setAlpha(int alpha){p.setAlpha(alpha);invalidateSelf();}
        @Override public void setColorFilter(ColorFilter cf){p.setColorFilter(cf);invalidateSelf();}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
