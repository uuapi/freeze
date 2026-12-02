package com.uuapi.freeze;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Information screen. The module has no runtime settings: everything is decided by the LSPosed
 * scope, so the UI explains what the module does and shows what it has actually done.
 *
 * <p>The status list is written by {@link FreezeProvider} on behalf of the hooked apps, so the user
 * can confirm a layer is active without running {@code adb logcat}.
 */
public class MainActivity extends Activity {

    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float density = getResources().getDisplayMetrics().density;
        int padding = (int) (20 * density);

        TextView about = new TextView(this);
        about.setText(getString(R.string.about_text)
                + "\n\n" + getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                + "\n\n" + getString(R.string.about_module_state));
        about.setTextSize(14f);
        about.setLineSpacing(4 * density, 1f);
        about.setTextIsSelectable(true);

        Button clear = new Button(this);
        clear.setText(R.string.clear_status);
        clear.setOnClickListener(view -> {
            clearStatus();
            renderStatus();
        });

        statusView = new TextView(this);
        statusView.setTextSize(12f);
        statusView.setLineSpacing(3 * density, 1f);
        statusView.setTextIsSelectable(true);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(padding, padding, padding, padding);
        column.addView(about);
        column.addView(clear);
        column.addView(statusView);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);

        renderStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderStatus();
    }

    private void clearStatus() {
        preferences().edit().clear().apply();
    }

    private SharedPreferences preferences() {
        return getSharedPreferences(FreezeProvider.PREFERENCES, MODE_PRIVATE);
    }

    private void renderStatus() {
        if (statusView == null) {
            return;
        }
        Map<String, ?> all = preferences().getAll();
        if (all.isEmpty()) {
            statusView.setText(R.string.status_empty);
            return;
        }

        // Most recently active package first, so the app the user just used is at the top.
        List<String> packages = new ArrayList<>(all.keySet());
        packages.sort((left, right) -> Long.compare(
                StatusLog.lastTimestamp(stored(all, right)),
                StatusLog.lastTimestamp(stored(all, left))));

        DateFormat format = DateFormat.getTimeInstance(DateFormat.SHORT);
        StringBuilder builder = new StringBuilder(getString(R.string.status_title)).append("\n\n");
        for (String packageName : packages) {
            List<StatusLog.Entry> entries = StatusLog.parse(stored(all, packageName));
            if (entries.isEmpty()) {
                continue;
            }
            builder.append(packageName).append('\n');
            for (int i = entries.size() - 1; i >= 0; i--) {
                StatusLog.Entry entry = entries.get(i);
                builder.append("  ");
                if (entry.timestamp > 0) {
                    builder.append(format.format(new Date(entry.timestamp))).append("  ");
                }
                builder.append(entry.message).append('\n');
            }
            builder.append('\n');
        }
        statusView.setText(builder.toString());
    }

    private static String stored(Map<String, ?> all, String packageName) {
        Object value = all.get(packageName);
        return value instanceof String ? (String) value : "";
    }
}
