package io.github.najeegilani.voicetyping;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Setup in two steps, a field to try it in, and the one setting. */
public class MainActivity extends Activity {
    private final Step[] steps = new Step[2];
    private Engine engine;
    private TextView status, why;
    private LinearLayout restricted;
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
        steps[1] = new Step(page, R.string.step_bubble, R.string.step_bubble_button, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
        });
        why = text(getString(R.string.why), 14, R.color.text_dim);
        why.setPadding(dp(4), dp(8), dp(4), 0);
        page.addView(why);
        // Android 13 and later lock this setting for apps that do not come from a store
        restricted = new LinearLayout(this);
        restricted.setOrientation(LinearLayout.VERTICAL);
        restricted.setPadding(dp(4), dp(10), dp(4), 0);
        restricted.addView(text(getString(R.string.restricted), 14, R.color.text));
        TextView info = text(getString(R.string.app_info), 15, R.color.accent);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setMinHeight(dp(48));
        info.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openAppInfo(); }
        });
        restricted.addView(info);
        page.addView(restricted);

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

        TextView how = text(getText(R.string.how), 16, R.color.text);
        how.setLineSpacing(dp(4), 1);
        how.setPadding(dp(4), dp(16), dp(4), dp(4));
        page.addView(how);

        final Prefs prefs = new Prefs(this);
        Switch show = new Switch(this);
        show.setText(R.string.show_bubble);
        show.setTextSize(16);
        show.setTextColor(getColor(R.color.text));
        show.setChecked(prefs.bubble());
        show.setMinHeight(dp(56));
        show.setPadding(dp(4), 0, dp(4), 0);
        show.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) { prefs.bubble(on); }
        });
        page.addView(show, wide());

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

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        refresh();
    }

    private void refresh() {
        boolean on = false;
        for (AccessibilityServiceInfo i : getSystemService(AccessibilityManager.class).getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK))
            on |= i.getResolveInfo() != null && i.getResolveInfo().serviceInfo.packageName.equals(getPackageName());
        steps[0].done(micAllowed());
        steps[1].done(on);
        why.setVisibility(on ? View.GONE : View.VISIBLE);
        restricted.setVisibility(on || Build.VERSION.SDK_INT < 33 ? View.GONE : View.VISIBLE);
    }

    private void openAppInfo() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
    }

    private boolean micAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void askMic() {
        // after a second "no" Android stops asking: then only the app's settings page can allow it
        if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            openAppInfo();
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

    private TextView text(CharSequence s, float size, int color) {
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
