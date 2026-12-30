package io.github.najeegilani.voicetyping;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/** The round microphone; while listening a halo follows the loudness of the voice. */
final class MicButton extends View {
    /** HOLD: listening while pressed. FREE: listening until the next tap. */
    enum State { IDLE, HOLD, FREE, FINISHING }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable mic, stop;
    private State state = State.IDLE;
    private float level, shown;

    MicButton(Context c) {
        super(c);
        mic = c.getDrawable(R.drawable.ic_mic);
        stop = c.getDrawable(R.drawable.ic_stop);
        state(State.IDLE);
    }

    void state(State s) {
        state = s;
        if (!listening()) level = shown = 0;
        setContentDescription(getContext().getString(listening() ? R.string.stop : R.string.speak));
        invalidate();
    }

    void level(float l) {
        level = l;
        invalidate();
    }

    private boolean listening() { return state == State.HOLD || state == State.FREE; }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, d = getResources().getDisplayMetrics().density;
        float r = 20 * d, room = Math.min(cx, cy) - r;
        int color = getContext().getColor(listening() ? R.color.live : R.color.accent);
        paint.setStyle(Paint.Style.FILL);
        if (listening()) {
            shown += (level - shown) * 0.35f;
            paint.setColor(color);
            paint.setAlpha(80);
            canvas.drawCircle(cx, cy, r + room * (0.25f + 0.75f * shown), paint);
            if (Math.abs(level - shown) > 0.01f) postInvalidateOnAnimation();
        }
        paint.setColor(color);
        canvas.drawCircle(cx, cy, r, paint);
        if (state == State.FINISHING) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.5f * d);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float o = r + 3 * d;
            canvas.drawArc(cx - o, cy - o, cx + o, cy + o, SystemClock.uptimeMillis() * 0.36f % 360, 100, false, paint);
            postInvalidateOnAnimation();
        }
        Drawable icon = state == State.FREE ? stop : mic;
        int h = Math.round(11 * d);
        icon.setTint(getContext().getColor(R.color.on_accent));
        icon.setBounds(Math.round(cx) - h, Math.round(cy) - h, Math.round(cx) + h, Math.round(cy) + h);
        icon.draw(canvas);
    }
}
