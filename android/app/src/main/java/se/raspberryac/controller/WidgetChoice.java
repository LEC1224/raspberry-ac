package se.raspberryac.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import se.raspberryac.controller.WidgetModel.Key;

/** The exported launcher configuration activity can only choose a label/action, never send it. */
public final class WidgetChoice extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        setResult(RESULT_CANCELED);
        int id = getIntent().getIntExtra(AcWidgets.ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (!AcWidgets.owns(this, id, AcWidgets.Action.class)) { finish(); return; }
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.PAPER);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int space = Ui.dp(this, 20);
        list.setPadding(space, space, space, space);
        scroll.addView(list);
        TextView heading = new TextView(this);
        heading.setText("One-tap action");
        heading.setTextSize(26); heading.setTextColor(Ui.INK); heading.setTypeface(null, Typeface.BOLD);
        list.addView(heading);
        TextView detail = new TextView(this);
        detail.setText("Choose what this button does when you tap it on the home screen.");
        detail.setTextSize(15); detail.setTextColor(Ui.MUTED);
        detail.setPadding(0, space / 2, 0, space / 2);
        list.addView(detail);
        for (Key key : Key.values()) {
            if (key.picker()) continue;
            Button item = new Button(this);
            item.setAllCaps(false); item.setText(key.description()); item.setTextSize(16);
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setTextColor(Ui.PINE);
            item.setBackground(Ui.shape(this, key == AcWidgets.chosen(this, id) ? Ui.MINT : 0xffffffff, 16));
            item.setPadding(space, 0, space, 0);
            item.setCompoundDrawables(Ui.icon(this, key.icon, Ui.GREEN, 22), null, null, null);
            item.setCompoundDrawablePadding(space);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 56));
            lp.topMargin = Ui.dp(this, 6);
            list.addView(item, lp);
            item.setOnClickListener(v -> {
                if (AcWidgets.owns(this, id, AcWidgets.Action.class)) {
                    AcWidgets.settings(this).edit().putString("key_" + id, key.name()).apply();
                    AcWidgets.redraw(this);
                    setResult(RESULT_OK, new Intent().putExtra(AcWidgets.ID, id));
                }
                finish();
            });
        }
        setContentView(scroll);
    }

    /** Non-exported. A fan or mode is sent only after an explicit selection. */
    public static final class Controls extends Activity {
        @Override public void onCreate(Bundle saved) {
            super.onCreate(saved);
            int id = getIntent().getIntExtra(AcWidgets.ID, -1);
            Key key = Key.parse(getIntent().getStringExtra(AcWidgets.KEY));
            if (key == null || !key.picker() || !AcWidgets.owns(this, id, AcWidgets.Panel.class)) { finish(); return; }
            String[] options = key == Key.MODE ? WidgetModel.MODES : WidgetModel.FANS;
            String[] names = new String[options.length];
            for (int i = 0; i < options.length; i++) names[i] = WidgetModel.title(options[i]);
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(key == Key.MODE ? "Turn on in this mode" : "Fan speed")
                .setItems(names, (dialog, index) -> {
                    sendBroadcast(AcWidgets.intent(this, id, AcWidgets.Panel.class, key)
                        .putExtra(AcWidgets.VALUE, options[index]));
                    finish();
                }).setNegativeButton("Cancel", (d, which) -> finish())
                .setOnCancelListener(d -> finish()).show();
        }
    }
}
