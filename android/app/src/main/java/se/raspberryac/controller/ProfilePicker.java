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
    private float downX, downY;

    ProfilePicker(Context context, Consumer<String> select) {
        super(context);
        this.select = select;
        int pad = Ui.dp(context, 3);
        setPadding(pad,pad,pad,pad);
        setBackground(Ui.shape(context, 0xffe6eee7, 16));
        away = choice(PresenceProfiles.AWAY);
        home = choice(PresenceProfiles.HOME);
    }

    private Button choice(String name) {
        Button b = new Button(getContext());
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
            b.setBackground(Ui.shape(getContext(), active ? Ui.GREEN : Color.TRANSPARENT, 13));
            b.setTextColor(active ? Color.WHITE : Ui.INK);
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
