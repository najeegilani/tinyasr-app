package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The panel: languages on top, the microphone in the middle, a row of editing keys below. */
final class KeyboardView extends LinearLayout {
    enum State { IDLE, LISTENING, FINISHING }

    interface Actions {
        void onMic();
        void onLang(Lang lang);
        void onType(String text);
        void onBackspace();
        void onEnter();
        void onKeyboard();
        void onSettings();
    }

    private final Actions actions;
    private final TextView[] langs = new TextView[Lang.values().length];
    private final TextView hint, comma, stop, question;
    private final ImageButton enter;
    private final MicButton mic;
    private Lang lang = Lang.EN;

    KeyboardView(Context c, final Actions actions) {
        super(c);
        this.actions = actions;
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR); // keys keep their places in both languages
        setBackgroundColor(c.getColor(R.color.panel));
        setPadding(dp(6), dp(6), dp(6), dp(8));

        LinearLayout top = row();
        top.addView(icon(R.drawable.ic_settings, R.string.settings, false, new OnClickListener() {
            @Override public void onClick(View v) { actions.onSettings(); }
        }), new LayoutParams(dp(48), dp(44)));
        top.addView(new View(c), new LayoutParams(0, 1, 1));
        LinearLayout choice = row();
        choice.setBackgroundResource(R.drawable.segment_track);
        choice.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (final Lang l : Lang.values()) {
            TextView t = new TextView(c);
            t.setText(l.label);
            t.setTextSize(15);
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);
            t.setBackgroundResource(R.drawable.segment);
            t.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) {
                    tick(v);
                    actions.onLang(l);
                }
            });
            choice.addView(t, new LayoutParams(dp(96), ViewGroup.LayoutParams.MATCH_PARENT));
            langs[l.ordinal()] = t;
        }
        top.addView(choice, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        top.addView(new View(c), new LayoutParams(0, 1, 1));
        top.addView(icon(R.drawable.ic_keyboard, R.string.other_keyboard, false, new OnClickListener() {
            @Override public void onClick(View v) { actions.onKeyboard(); }
        }), new LayoutParams(dp(48), dp(44)));
        addView(top, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        mic = new MicButton(c);
        mic.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                actions.onMic();
            }
        });
        LayoutParams m = new LayoutParams(dp(128), dp(112));
        m.gravity = Gravity.CENTER_HORIZONTAL;
        addView(mic, m);

        hint = new TextView(c);
        hint.setTextSize(14);
        hint.setGravity(Gravity.CENTER);
        hint.setTextColor(c.getColor(R.color.text_dim));
        hint.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setPadding(dp(12), 0, dp(12), dp(8));
        addView(hint, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout keys = row();
        key(keys, comma = textKey(null), 1);
        key(keys, stop = textKey(null), 1);
        key(keys, question = textKey(null), 1);
        TextView space = textKey(" ");
        space.setText(R.string.space);
        space.setTextSize(14);
        key(keys, space, 2.6f);
        ImageButton back = icon(R.drawable.ic_backspace, R.string.backspace, true, null);
        back.setOnTouchListener(new Repeat());
        back.setOnClickListener(new OnClickListener() { // accessibility services click without a touch
            @Override public void onClick(View v) { actions.onBackspace(); }
        });
        key(keys, back, 1.3f);
        enter = icon(R.drawable.ic_enter, R.string.enter, true, new OnClickListener() {
            @Override public void onClick(View v) { actions.onEnter(); }
        });
        key(keys, enter, 1.3f);
        addView(keys, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        lang(Lang.EN);
        state(State.IDLE);
    }

    void lang(Lang l) {
        lang = l;
        for (Lang x : Lang.values()) {
            TextView t = langs[x.ordinal()];
            t.setSelected(x == l);
            t.setTextColor(getContext().getColor(x == l ? R.color.on_accent : R.color.text));
        }
        comma.setText(l.comma);
        stop.setText(l.stop);
        question.setText(l.question);
        hint.setText(l == Lang.UR ? R.string.hint_idle_ur : R.string.hint_idle_en);
    }

    void state(State s) {
        mic.state(s);
        boolean ur = lang == Lang.UR;
        switch (s) {
            case LISTENING: hint.setText(ur ? R.string.hint_listening_ur : R.string.hint_listening_en); break;
            case FINISHING: hint.setText(ur ? R.string.hint_finishing_ur : R.string.hint_finishing_en); break;
            default: hint.setText(ur ? R.string.hint_idle_ur : R.string.hint_idle_en);
        }
    }

    void message(String text) { hint.setText(text); }

    void level(float l) { mic.level(l); }

    /** Whether Enter runs the field's action (search, send) rather than starting a line. */
    void enter(boolean action) { enter.setImageResource(action ? R.drawable.ic_go : R.drawable.ic_enter); }

    // ---- building blocks ----

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private void key(LinearLayout row, View v, float weight) {
        LayoutParams p = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        p.setMargins(dp(3), dp(2), dp(3), dp(2));
        row.addView(v, p);
    }

    /** A key that types value, or its own label when value is null. */
    private TextView textKey(final String value) {
        final TextView t = new TextView(getContext());
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setTextColor(getContext().getColor(R.color.text));
        t.setBackgroundResource(R.drawable.key);
        t.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                actions.onType(value != null ? value : t.getText().toString());
            }
        });
        return t;
    }

    private ImageButton icon(int image, int label, boolean asKey, final OnClickListener click) {
        ImageButton b = new ImageButton(getContext());
        b.setImageResource(image);
        b.setImageTintList(getContext().getColorStateList(R.color.text));
        b.setContentDescription(getContext().getString(label));
        b.setBackgroundResource(asKey ? R.drawable.key : R.drawable.flat);
        if (click != null) b.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                click.onClick(v);
            }
        });
        return b;
    }

    private static void tick(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** Backspace: once on touch, then repeating while held. */
    private final class Repeat implements OnTouchListener, Runnable {
        private View key;

        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    key = v;
                    v.setPressed(true);
                    tick(v);
                    actions.onBackspace();
                    v.postDelayed(this, 400);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    v.removeCallbacks(this);
                    return true;
                default:
                    return true;
            }
        }

        @Override public void run() {
            if (!key.isPressed() || !key.isAttachedToWindow()) return;
            actions.onBackspace();
            key.postDelayed(this, 50);
        }
    }
}
