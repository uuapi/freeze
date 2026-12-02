package com.uuapi.freeze;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Minimal information screen. The module has no runtime settings: everything is decided by the
 * LSPosed scope, so the UI only explains what the module does and how to enable it.
 */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float density = getResources().getDisplayMetrics().density;
        int padding = (int) (20 * density);

        String version = getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE);
        String body = getString(R.string.about_text)
                + "\n\n" + version
                + "\n\n" + getString(R.string.about_module_state);

        TextView text = new TextView(this);
        text.setText(body);
        text.setTextSize(14f);
        text.setLineSpacing(4 * density, 1f);
        text.setPadding(padding, padding, padding, padding);
        text.setTextIsSelectable(true);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
    }
}
