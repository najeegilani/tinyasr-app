package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.View;

/** The round microphone button; while listening, a halo follows the loudness of the voice. */
final class MicButton extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable mic, stop;
    private KeyboardView.State state = KeyboardView.State.IDLE;
    private float level, shown;

    MicButton(Context c) {
        super(c);
        mic = c.getDrawable(R.drawable.ic_mic);
        stop = c.getDrawable(R.drawable.ic_stop);
        setClickable(true);
        setFocusable(true);
    }

    void state(KeyboardView.State s) {
        state = s;
        level = 0;
        if (s != KeyboardView.State.LISTENING) shown = 0;
        setContentDescription(getContext().getString(s == KeyboardView.State.LISTENING ? R.string.stop : R.string.speak));
        setEnabled(s != KeyboardView.State.FINISHING);
        invalidate();
    }

    void level(float l) {
        level = l;
        invalidate();
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, d = getResources().getDisplayMetrics().density;
        float r = 36 * d, room = Math.min(cx, cy) - r;
        boolean on = state == KeyboardView.State.LISTENING;
        int color = getContext().getColor(on ? R.color.live : R.color.accent);
        if (on) {
            shown += (level - shown) * 0.35f;
            paint.setColor(color);
            paint.setAlpha(56);
            canvas.drawCircle(cx, cy, r + 4 * d + (room - 4 * d) * shown, paint);
            if (Math.abs(level - shown) > 0.01f) postInvalidateOnAnimation();
        }
        paint.setColor(color);
        paint.setAlpha(state == KeyboardView.State.FINISHING ? 110 : isPressed() ? 200 : 255);
        canvas.drawCircle(cx, cy, r, paint);
        Drawable icon = on ? stop : mic;
        int h = Math.round(16 * d);
        icon.setTint(getContext().getColor(R.color.on_accent));
        icon.setBounds(Math.round(cx) - h, Math.round(cy) - h, Math.round(cx) + h, Math.round(cy) + h);
        icon.draw(canvas);
    }
}
