package io.github.najeegilani.voicetyping;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Setup in three steps, a field to try it in, and the one setting. */
public class MainActivity extends Activity {
    private final Step[] steps = new Step[3];
    private Engine engine;
    private TextView status;
    private boolean asked;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(28), dp(20), dp(28));

        page.addView(text(getString(R.string.app_name), 28, R.color.text));
        TextView intro = text(getString(R.string.intro), 16, R.color.text_dim);
        intro.setPadding(0, dp(6), 0, dp(16));
        page.addView(intro);

        steps[0] = new Step(page, R.string.step_mic, R.string.step_mic_button, new View.OnClickListener() {
            @Override public void onClick(View v) { askMic(); }
        });
        steps[1] = new Step(page, R.string.step_enable, R.string.step_enable_button, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)); }
        });
        steps[2] = new Step(page, R.string.step_choose, R.string.step_choose_button, new View.OnClickListener() {
            @Override public void onClick(View v) { getSystemService(InputMethodManager.class).showInputMethodPicker(); }
        });

        EditText field = new EditText(this);
        field.setHint(R.string.try_here);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setMinLines(3);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setTextSize(18);
        field.setTextColor(getColor(R.color.text));
        field.setHintTextColor(getColor(R.color.text_dim));
        field.setBackgroundResource(R.drawable.card);
        field.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams f = wide();
        f.topMargin = dp(12);
        page.addView(field, f);

        final Prefs prefs = new Prefs(this);
        Switch auto = new Switch(this);
        auto.setText(R.string.auto_start);
        auto.setTextSize(16);
        auto.setTextColor(getColor(R.color.text));
        auto.setChecked(prefs.autoStart());
        auto.setMinHeight(dp(56));
        auto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { prefs.autoStart(on); }
        });
        LinearLayout.LayoutParams a = wide();
        a.topMargin = dp(12);
        page.addView(auto, a);

        status = text(getString(R.string.preparing), 14, R.color.text_dim);
        page.addView(status);
        TextView about = text(getString(R.string.about), 13, R.color.text_dim);
        about.setPadding(0, dp(16), 0, 0);
        page.addView(about);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(page);
        setContentView(scroll);

        engine = new Engine(this);
        engine.prepare(new Engine.Done() {
            @Override public void onDone(String error) { status.setText(error != null ? error : getString(R.string.ready)); }
        });
    }

    @Override protected void onDestroy() {
        engine.destroy();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    /** The keyboard picker is a dialog of the system: closing it gives the focus back without onResume. */
    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) refresh();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        refresh();
    }

    private void refresh() {
        boolean enabled = false;
        for (InputMethodInfo i : getSystemService(InputMethodManager.class).getEnabledInputMethodList())
            enabled |= i.getPackageName().equals(getPackageName());
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        ComponentName chosen = id == null ? null : ComponentName.unflattenFromString(id);
        steps[0].done(micAllowed());
        steps[1].done(enabled);
        steps[2].done(chosen != null && chosen.getPackageName().equals(getPackageName()));
        steps[2].button.setEnabled(enabled);
    }

    private boolean micAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void askMic() {
        // after a second "no" Android stops asking: then only the app's settings page can allow it
        if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        asked = true;
        requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
    }

    /** One line of the setup: what to do, and its button until it is done. */
    private final class Step {
        final Button button;
        final TextView mark;

        Step(LinearLayout page, int title, int action, View.OnClickListener click) {
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.card);
            row.setPadding(dp(16), dp(8), dp(12), dp(8));
            row.setMinimumHeight(dp(64));
            row.addView(text(getString(title), 16, R.color.text), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            button = new Button(MainActivity.this);
            button.setText(action);
            button.setAllCaps(false);
            button.setTextColor(getColor(R.color.on_accent));
            button.setBackgroundResource(R.drawable.button);
            button.setStateListAnimator(null);
            button.setPadding(dp(16), 0, dp(16), 0);
            button.setOnClickListener(click);
            LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
            b.leftMargin = dp(12);
            row.addView(button, b);
            mark = text(getString(R.string.done), 15, R.color.accent);
            mark.setPadding(dp(12), 0, dp(4), 0);
            row.addView(mark);
            LinearLayout.LayoutParams p = wide();
            p.topMargin = dp(8);
            page.addView(row, p);
        }

        void done(boolean yes) {
            button.setVisibility(yes ? View.GONE : View.VISIBLE);
            mark.setVisibility(yes ? View.VISIBLE : View.GONE);
        }
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(getColor(color));
        return t;
    }

    private static LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
