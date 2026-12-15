package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;
import java.math.BigDecimal;
import java.util.ArrayList;

/** Shared form surfaces. All fields are local until the editor submits them. */
final class SettingsForm {
    static final int ACCENT=Ui.GREEN, INK=Ui.INK, MUTED=Ui.MUTED;
    static final int PALE=0xffe2f1e7, PAPER=Ui.PAPER, LINE=Ui.LINE;
    final Activity host;
    final ScrollView scroll;
    final LinearLayout body;
    final LinearLayout titleView;
    private final ArrayList<Group> groups=new ArrayList<>();

    SettingsForm(Activity host,String title,boolean hub) {
        this.host=host;
        scroll=new ScrollView(host);
        scroll.setBackgroundColor(PAPER);
        body=column(); body.setPadding(dp(14),dp(12),dp(14),dp(12));
        body.setFocusableInTouchMode(true); scroll.addView(body);
        titleView=column(); titleView.setPadding(dp(22),dp(18),dp(22),dp(12));
        if (!hub) {
            TextView eyebrow=text("SETTINGS",11,ACCENT,true);
            eyebrow.setLetterSpacing(.12f); titleView.addView(eyebrow);
        }
        TextView heading=text(title,hub?28:23,INK,true);
        if (Build.VERSION.SDK_INT>=28) heading.setAccessibilityHeading(true);
        titleView.addView(heading);
    }

    int dp(float n){return Math.round(n*host.getResources().getDisplayMetrics().density);}
    LinearLayout column(){LinearLayout v=new LinearLayout(host); v.setOrientation(LinearLayout.VERTICAL); return v;}
    TextView text(String label,int size,int color,boolean bold){
        TextView v=new TextView(host); v.setText(label); v.setTextSize(size); v.setTextColor(color);
        if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        v.setFontFeatureSettings("tnum"); return v;
    }
    GradientDrawable shape(int color,int radius,int stroke) {
        GradientDrawable v=new GradientDrawable(); v.setColor(color); v.setCornerRadius(dp(radius));
        if(stroke!=0) v.setStroke(dp(1),stroke); return v;
    }
    RippleDrawable ripple(int color,int radius,int stroke) {
        return new RippleDrawable(ColorStateList.valueOf(0x20116c52),shape(color,radius,stroke),null);
    }
    TextView hint(LinearLayout parent,String value){
        TextView v=text(value,13,MUTED,false); v.setPadding(dp(2),dp(8),dp(2),dp(4));
        parent.addView(v); return v;
    }
    LinearLayout card(LinearLayout parent){
        LinearLayout v=column(); v.setBackground(shape(Color.WHITE,16,LINE));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=dp(8);
        parent.addView(v,lp); return v;
    }

    private final class Group {
        final LinearLayout content,header; final ImageView arrow; final String title; final ImageButton info;
        Group(String title,String help){
            this.title=title;
            LinearLayout card=card(body);
            header=new LinearLayout(host); header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(14),dp(2),dp(10),dp(2)); header.setMinimumHeight(dp(54));
            header.setBackground(ripple(Color.TRANSPARENT,16,0)); header.setFocusable(true);
            header.setContentDescription(title);
            TextView heading=text(title,17,INK,true); heading.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
            arrow=new ImageView(host); arrow.setImageDrawable(Ui.icon(host,"chevron",MUTED,18));
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            header.addView(arrow,new LinearLayout.LayoutParams(dp(24),dp(24)));
            LinearLayout top=new LinearLayout(host); top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(header,new LinearLayout.LayoutParams(0,-2,1));
            info=help==null?null:Ui.info(host,title,help);
            if(info!=null)top.addView(info,new LinearLayout.LayoutParams(dp(48),dp(48)));
            card.addView(top); content=column(); content.setPadding(dp(14),0,dp(14),dp(14));
            card.addView(content);
            header.setOnClickListener(v -> expand(content.getVisibility()!=View.VISIBLE));
        }
        void expand(boolean open){
            content.setVisibility(open?View.VISIBLE:View.GONE);
            if(info!=null)info.setVisibility(open?View.VISIBLE:View.GONE);
            arrow.setRotation(open?90:0);
            if(Build.VERSION.SDK_INT>=30)header.setStateDescription(open?"Expanded":"Collapsed");
            else header.setContentDescription(title+(open?", expanded":", collapsed"));
        }
    }

    LinearLayout group(String title,String help,boolean open){
        Group g=new Group(title,help); groups.add(g); g.expand(open); return g.content;
    }

    void reveal(View field){
        for(ViewParent p=field.getParent();p!=null;p=p.getParent())
            for(Group g:groups) if(p==g.content) g.expand(true);
        field.requestFocus();
    }

    /** For short editors without advanced sections. */
    LinearLayout flatSection(String heading,String help){
        LinearLayout card=card(body); card.setPadding(dp(14),dp(4),dp(14),dp(14));
        LinearLayout top=new LinearLayout(host); top.setGravity(Gravity.CENTER_VERTICAL); top.setMinimumHeight(dp(46));
        TextView title=text(heading,16,INK,true);
        if(Build.VERSION.SDK_INT>=28)title.setAccessibilityHeading(true);
        top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        if(help!=null)top.addView(Ui.info(host,heading,help),new LinearLayout.LayoutParams(dp(48),dp(48)));
        card.addView(top); return card;
    }

    Switch toggle(LinearLayout parent,String title,boolean checked) {
        Switch v=new Switch(host); v.setText(title); v.setTextColor(INK); v.setTextSize(15);
        v.setMinimumHeight(dp(48)); v.setSwitchPadding(dp(10)); v.setChecked(checked);
        v.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
            new int[]{0xffa5d9c0,0xffc4cec6}));
        v.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
            new int[]{ACCENT,0xff66766e})); parent.addView(v); return v;
    }

    EditText number(LinearLayout parent,String title,double value,String unit){
        TextView label=text(title,14,INK,true); label.setPadding(dp(2),dp(10),dp(2),dp(5)); parent.addView(label);
        LinearLayout row=new LinearLayout(host); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12),0,dp(12),0); row.setBackground(shape(PAPER,10,LINE));
        EditText input=new EditText(host); input.setSingleLine(true); input.setSelectAllOnFocus(true);
        input.setTextSize(19); input.setTextColor(INK); input.setFontFeatureSettings("tnum"); input.setMinimumHeight(dp(48));
        input.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setText(Double.isFinite(value)?BigDecimal.valueOf(value).stripTrailingZeros().toPlainString():"");
        input.setBackgroundColor(Color.TRANSPARENT); input.setPadding(0,dp(6),dp(4),dp(6));
        input.setContentDescription(title+", "+unit);
        input.setOnFocusChangeListener((v,on)->row.setBackground(shape(PAPER,10,on?ACCENT:LINE)));
        row.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        TextView units=text(unit,13,MUTED,false); units.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(units); parent.addView(row); return input;
    }

    void prepare(AlertDialog dialog){
        Window win=dialog.getWindow();
        if(win!=null){
            win.setBackgroundDrawable(shape(Color.WHITE,22,0));
            win.setLayout(Math.min(dp(560),host.getResources().getDisplayMetrics().widthPixels-dp(20)),-2);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        styleAction(dialog.getButton(AlertDialog.BUTTON_POSITIVE),true); styleAction(dialog.getButton(AlertDialog.BUTTON_NEGATIVE),false);
    }
    void styleAction(Button b,boolean primary){
        if(b==null)return;
        int[][] states={new int[]{-android.R.attr.state_enabled},new int[]{}};
        b.setAllCaps(false); b.setTextSize(15); b.setMinHeight(dp(48)); b.setPadding(dp(18),dp(6),dp(18),dp(6));
        b.setTextColor(new ColorStateList(states,new int[]{MUTED,primary?Color.WHITE:ACCENT}));
        StateListDrawable fill=new StateListDrawable(); fill.addState(states[0],shape(LINE,12,0));
        fill.addState(states[1],shape(primary?ACCENT:Color.TRANSPARENT,12,0));
        b.setBackgroundTintList(null); b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary?0x33ffffff:0x16116c52),fill,null));
    }
    void status(TextView view,boolean online,boolean saving){
        String message=saving?"Saving…":online?"":"Save unavailable until the controller is ready.";
        if(!message.contentEquals(view.getText()))view.setText(message);
        view.setVisibility(online && !saving?View.GONE:View.VISIBLE);
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }
}
