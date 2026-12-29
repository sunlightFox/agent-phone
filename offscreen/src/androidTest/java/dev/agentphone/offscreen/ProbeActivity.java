package dev.agentphone.offscreen;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ScrollView;
import java.util.concurrent.atomic.AtomicInteger;

/** Instrumentation-only fixture with ordinary semantic controls. */
public final class ProbeActivity extends Activity {
    public static volatile ProbeActivity instance;
    public final AtomicInteger clicks = new AtomicInteger();
    public EditText input;
    public TextView result;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); instance = this;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        input = new EditText(this); input.setHint("probe input"); input.setContentDescription("probe input field");
        Button button = new Button(this); button.setText("Save probe"); button.setOnClickListener(v -> { clicks.incrementAndGet(); result.setText(input.getText()); });
        TextView list = new TextView(this); list.setText("Row one\nRow two\nRow three\nRow four\nRow five"); list.setContentDescription("probe list");
        ScrollView scroll = new ScrollView(this); scroll.setContentDescription("probe scroll list"); scroll.addView(list);
        result = new TextView(this); result.setContentDescription("saved result");
        root.addView(input, new ViewGroup.LayoutParams(-1, -2)); root.addView(button, new ViewGroup.LayoutParams(-1, -2));
        root.addView(scroll, new ViewGroup.LayoutParams(-1, 180)); root.addView(result, new ViewGroup.LayoutParams(-1, -2)); setContentView(root);
    }
    @Override protected void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }
}
