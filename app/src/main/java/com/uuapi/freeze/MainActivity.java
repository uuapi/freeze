package com.uuapi.freeze;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Minimal information screen. The module has no settings: everything is decided by the LSPosed
 * scope, so the UI only explains what the module does and how to enable it.
 */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float density = getResources().getDisplayMetrics().density;
        int padding = (int) (20 * density);

        TextView text = new TextView(this);
        text.setText(R.string.about_text);
        text.setTextSize(14f);
        text.setLineSpacing(4 * density, 1f);
        text.setPadding(padding, padding, padding, padding);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
    }
}
