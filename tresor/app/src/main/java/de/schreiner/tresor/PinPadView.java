package de.schreiner.tresor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Zahlenfeld 3x4, komplett selbst gezeichnet (keine Einzel-Views). */
public class PinPadView extends View {

    /** Taste: "0".."9", "L" (links unten), "B" (löschen), "BL" (lange löschen) */
    public interface Listener { void onKey(String key); }

    private static final String[] KEYS = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "L", "0", "B"};

    private Listener listener;
    private Drawable leftIcon, backIcon;
    private int leftTint;
    private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint circleOn = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int pressed = -1;
    private boolean longFired;
    private final Runnable longPress = () -> {
        if (pressed == 11 && listener != null) {
            longFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            listener.onKey("BL");
        }
    };

    public PinPadView(Context c) {
        super(c);
        circle.setColor(0xFF181A20);
        circleOn.setColor(0xFF2E323C);
        txt.setColor(0xFFF2F3F7);
        txt.setTextAlign(Paint.Align.CENTER);
        txt.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        txt.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 30, getResources().getDisplayMetrics()));
        backIcon = c.getDrawable(R.drawable.ic_backspace);
        if (backIcon != null) {
            backIcon = backIcon.mutate();
            backIcon.setTint(0xFFF2F3F7);
        }
    }

    public void setListener(Listener l) { listener = l; }

    /** Symbol links unten (Häkchen oder Fingerabdruck), null = leer */
    public void setLeftIcon(int res, int tint) {
        leftTint = tint;
        leftIcon = res == 0 ? null : getContext().getDrawable(res);
        if (leftIcon != null) {
            leftIcon = leftIcon.mutate();
            leftIcon.setTint(tint);
        }
        invalidate();
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int avail = MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED
                ? getResources().getDisplayMetrics().widthPixels
                : MeasureSpec.getSize(wSpec);
        int w = Math.min(avail, dp(320));
        int h = Math.round(w * 4f / 3.3f);
        setMeasuredDimension(w, h);
    }

    private float cw() { return getWidth() / 3f; }
    private float ch() { return getHeight() / 4f; }

    private int keyAt(float x, float y) {
        if (x < 0 || y < 0 || x >= getWidth() || y >= getHeight()) return -1;
        int c = Math.min(2, (int) (x / cw()));
        int r = Math.min(3, (int) (y / ch()));
        int i = r * 3 + c;
        if (i == 9 && leftIcon == null) return -1;
        return i;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cw = cw(), ch = ch();
        float rad = Math.min(cw, ch) * 0.42f;
        int icon = dp(28);
        for (int i = 0; i < 12; i++) {
            float cx = cw * (i % 3 + 0.5f), cy = ch * (i / 3 + 0.5f);
            String k = KEYS[i];
            if ("L".equals(k) || "B".equals(k)) {
                Drawable d = "L".equals(k) ? leftIcon : backIcon;
                if (d == null) continue;
                if (pressed == i) canvas.drawCircle(cx, cy, rad, circleOn);
                d.setBounds(Math.round(cx - icon / 2f), Math.round(cy - icon / 2f),
                        Math.round(cx + icon / 2f), Math.round(cy + icon / 2f));
                d.draw(canvas);
                continue;
            }
            canvas.drawCircle(cx, cy, rad, pressed == i ? circleOn : circle);
            float base = cy - (txt.descent() + txt.ascent()) / 2f;
            canvas.drawText(k, cx, base, txt);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = keyAt(e.getX(), e.getY());
                longFired = false;
                if (pressed == 11) postDelayed(longPress, 500);
                invalidate();
                return pressed >= 0;
            case MotionEvent.ACTION_MOVE:
                if (pressed >= 0 && keyAt(e.getX(), e.getY()) != pressed) {
                    removeCallbacks(longPress);
                    pressed = -1;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (pressed >= 0 && !longFired && listener != null) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    listener.onKey(KEYS[pressed]);
                }
                pressed = -1;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                pressed = -1;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }
}
