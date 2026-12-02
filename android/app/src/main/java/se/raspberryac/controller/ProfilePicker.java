package se.raspberryac.controller;

import android.content.Context;
import android.graphics.Color;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.LinearLayout;
import java.util.function.Consumer;

/** Both choices remain selectable before the first profile command. */
final class ProfilePicker extends LinearLayout {
    private final Button away, home;
    private final Consumer<String> select;
    private final boolean dark;
    private final boolean showIcons;
    private float downX, downY;

    ProfilePicker(Context context, Consumer<String> select) {
        this(context,select,false);
    }
    ProfilePicker(Context context, Consumer<String> select, boolean dark) {
        super(context);
        this.dark=dark;
        android.content.res.Configuration config=context.getResources().getConfiguration();
        showIcons=!dark || (config.screenWidthDp>=360 && config.fontScale<=1.15f);
        this.select = select;
        int pad = Ui.dp(context, 3);
        setPadding(pad,pad,pad,pad);
        setBackground(Ui.shape(context, dark ? 0xff102f28 : 0xffe6eee7, 16));
        away = choice(PresenceProfiles.AWAY);
        android.view.View divider=new android.view.View(context);
        divider.setBackgroundColor(dark?0xff33554a:0xffcbd9ce);
        setGravity(android.view.Gravity.CENTER_VERTICAL);
        addView(divider,new LayoutParams(Ui.dp(context,1),Ui.dp(context,20)));
        home = choice(PresenceProfiles.HOME);
    }

    private Button choice(String name) {
        Button b = new Button(getContext());
        b.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        b.setCompoundDrawablePadding(Ui.dp(getContext(),6));
        b.addOnLayoutChangeListener((v,l,t,r,bottom,ol,ot,or,ob) -> {
            int content=(showIcons?Ui.dp(getContext(),23):0)+(int)Math.ceil(b.getPaint().measureText(name));
            int inset=Math.max(Ui.dp(getContext(),4),(r-l-content)/2);
            if(b.getPaddingLeft()!=inset) b.setPadding(inset,0,0,0);
        });
        b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(Ui.dp(getContext(),8),0,Ui.dp(getContext(),8),0);
        b.setAllCaps(false); b.setText(name); b.setStateListAnimator(null);
        b.setOnClickListener(v -> select.accept(name));
        addView(b, new LayoutParams(0, Ui.dp(getContext(), 48), 1));
        return b;
    }

    void bind(String name, boolean ready) {
        setEnabled(ready); setAlpha(ready ? 1f : .52f);
        for (Button b : new Button[]{away, home}) {
            boolean active = name.contentEquals(b.getText());
            b.setSelected(active); b.setEnabled(ready);
            int fill=active?(dark?Ui.MINT:Ui.GREEN):Color.TRANSPARENT;
            int color=active?(dark?Ui.PINE:Color.WHITE):(dark?0xffd8e6dc:Ui.INK);
            b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x408abba0),Ui.shape(getContext(),fill,13),null));
            b.setTextColor(color);
            if(showIcons) b.setCompoundDrawables(Ui.icon(getContext(), b==home?"home":"away",color,17),null,null,null);

        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX(); downY = event.getY();
        } else if (isEnabled() && event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dx = Math.abs(event.getX() - downX);
            if (dx > ViewConfiguration.get(getContext()).getScaledTouchSlop() && dx > Math.abs(event.getY()-downY))
                return true;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            Button target = event.getX() < getWidth()/2f ? away : home;
            target.performClick();
        }
        return true;
    }
}
