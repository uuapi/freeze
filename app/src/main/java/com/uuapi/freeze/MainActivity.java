package com.uuapi.freeze;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Information screen plus the module's runtime switches.
 *
 * <p>Which apps are affected is decided entirely by the LSPosed scope, so the only settings here are
 * the per-layer switches. They are written to a {@link SharedPreferences} file that
 * {@link FreezeProvider} serves to the hooked processes, which pick them up within a few seconds -
 * no force stop and no reinstall.
 *
 * <p>The status list is written by the provider on behalf of the hooked apps, so the user can
 * confirm a layer is active without running {@code adb logcat}.
 */
public class MainActivity extends Activity {

    /** Switch key to label resource, in display order. */
    private static final Map<String, Integer> SWITCH_LABELS = new LinkedHashMap<>();

    static {
        SWITCH_LABELS.put(ModuleConfig.REQUEST_REWRITE, R.string.switch_request_rewrite);
        SWITCH_LABELS.put(ModuleConfig.REQUEST_BODY_REWRITE, R.string.switch_request_body_rewrite);
        SWITCH_LABELS.put(ModuleConfig.RESPONSE_CLAMP, R.string.switch_response_clamp);
        SWITCH_LABELS.put(ModuleConfig.JSON_CLAMP, R.string.switch_json_clamp);
        SWITCH_LABELS.put(ModuleConfig.BLOCK_STORE_JUMPS, R.string.switch_block_store_jumps);
        SWITCH_LABELS.put(ModuleConfig.BLOCK_UPDATE_DIALOGS, R.string.switch_block_update_dialogs);
        SWITCH_LABELS.put(
                ModuleConfig.REPORT_SPOOFED_VERSION_NAME, R.string.switch_report_version_name);
    }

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

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(padding, padding, padding, padding);
        column.addView(about);

        TextView switchesTitle = new TextView(this);
        switchesTitle.setText(R.string.switches_title);
        switchesTitle.setTextSize(15f);
        switchesTitle.setPadding(0, padding, 0, (int) (4 * density));
        column.addView(switchesTitle);
        for (Map.Entry<String, Integer> entry : SWITCH_LABELS.entrySet()) {
            column.addView(createSwitch(entry.getKey(), entry.getValue()));
        }

        column.addView(createSectionTitle(R.string.rules_title, padding, density));

        TextView rulesHint = new TextView(this);
        rulesHint.setText(R.string.rules_hint);
        rulesHint.setTextSize(11f);
        rulesHint.setTextIsSelectable(true);
        column.addView(rulesHint);

        EditText rules = new EditText(this);
        rules.setText(switches().getString(ModuleConfig.RULES_KEY, ""));
        rules.setTextSize(12f);
        rules.setMinLines(2);
        rules.setGravity(Gravity.TOP | Gravity.START);
        column.addView(rules);

        Button saveRules = new Button(this);
        saveRules.setText(R.string.rules_save);
        saveRules.setOnClickListener(view -> switches()
                .edit()
                .putString(ModuleConfig.RULES_KEY, rules.getText().toString())
                .apply());
        column.addView(saveRules);

        Button clear = new Button(this);
        clear.setText(R.string.clear_status);
        clear.setOnClickListener(view -> {
            clearStatus();
            renderStatus();
        });
        column.addView(clear);

        statusView = new TextView(this);
        statusView.setTextSize(12f);
        statusView.setLineSpacing(3 * density, 1f);
        statusView.setTextIsSelectable(true);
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

    private TextView createSectionTitle(int labelResource, int padding, float density) {
        TextView title = new TextView(this);
        title.setText(labelResource);
        title.setTextSize(15f);
        title.setPadding(0, padding, 0, (int) (4 * density));
        return title;
    }

    private CheckBox createSwitch(String key, int labelResource) {
        CheckBox box = new CheckBox(this);
        box.setText(labelResource);
        box.setTextSize(13f);
        box.setChecked(ModuleConfig.parse(switches().getString(key, null), true));
        box.setOnCheckedChangeListener((button, checked) ->
                switches().edit().putString(key, ModuleConfig.format(checked)).apply());
        return box;
    }

    private SharedPreferences switches() {
        return getSharedPreferences(FreezeProvider.SWITCHES, MODE_PRIVATE);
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

        // Most recently active package first, so the app the user just used is at the top. The
        // layer-state entries live in the same file and must not be mistaken for packages.
        List<String> packages = new ArrayList<>();
        for (String key : all.keySet()) {
            if (!key.startsWith(FreezeProvider.LAYERS_PREFIX)) {
                packages.add(key);
            }
        }
        packages.sort((left, right) -> Long.compare(
                StatusLog.lastTimestamp(stored(all, right)),
                StatusLog.lastTimestamp(stored(all, left))));

        DateFormat format = DateFormat.getTimeInstance(DateFormat.SHORT);
        StringBuilder builder = new StringBuilder(getString(R.string.status_title)).append("\n\n");
        for (String packageName : packages) {
            List<StatusLog.Entry> entries = StatusLog.parse(stored(all, packageName));
            String layers = stored(all, FreezeProvider.LAYERS_PREFIX + packageName);
            if (entries.isEmpty() && layers.isEmpty()) {
                continue;
            }
            builder.append(packageName).append('\n');
            appendLayerSummary(builder, packageName, layers);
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

    /**
     * The one line that answers "can this app be frozen at all?": how many layers came up, how often
     * they fired, and which ones are missing. Without it the user has to read logcat and match the
     * lines against the troubleshooting table.
     */
    private void appendLayerSummary(StringBuilder builder, String packageName, String layers) {
        if (layers.isEmpty()) {
            return;
        }
        int ready = LayerStatus.readyCount(layers);
        int hits = LayerStatus.hitCount(layers);
        builder.append("  ")
                .append(getString(R.string.status_layers, ready, LayerStatus.totalLayers()))
                .append(" · ")
                .append(getString(R.string.status_layer_hits, hits));
        List<String> missing = LayerStatus.missing(layers);
        if (!missing.isEmpty()) {
            // The keys are the same words the README uses, which keeps the two in sync by design.
            builder.append(" · ").append(String.join(", ", missing));
        }
        builder.append('\n');

        // A measurement is not an answer: when nothing about requests or responses can be rewritten,
        // say so instead of leaving the user to interpret "missing: request, body, response, http".
        if (Diagnosis.onlyDialogLeft(layers)) {
            builder.append("  ").append(getString(R.string.diagnosis_dialog_only)).append('\n');
        } else if (Diagnosis.networkBlind(layers)) {
            builder.append("  ").append(getString(R.string.diagnosis_network_blind)).append('\n');
        }
    }
}
