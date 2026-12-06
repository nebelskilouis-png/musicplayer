package de.schreiner.tresor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;

/** 3x3-Entsperrmuster. */
public class PatternView extends View {

    public interface Listener { void onPattern(String pattern); }

    private Listener listener;
    private final ArrayList<Integer> sel = new ArrayList<>();
    private float fx, fy;
    private boolean drawing;
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotOn = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);

    public PatternView(Context c) {
        super(c);
        float d = getResources().getDisplayMetrics().density;
        dot.setColor(0xFF3A3E48);
        dotOn.setColor(0xFF8AB4F8);
        line.setColor(0x998AB4F8);
        line.setStrokeWidth(6 * d);
        line.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setListener(Listener l) { listener = l; }

    @Override
    protected void onMeasure(int w, int h) {
        int size = Math.min(MeasureSpec.getSize(w), (int) (300 * getResources().getDisplayMetrics().density));
        setMeasuredDimension(size, size);
    }

    private float cell() { return getWidth() / 3f; }
    private float cx(int i) { return cell() * (i % 3 + 0.5f); }
    private float cy(int i) { return cell() * (i / 3 + 0.5f); }

    private void hit(float x, float y) {
        float r = cell() * 0.32f;
        for (int i = 0; i < 9; i++) {
            if (sel.contains(i)) continue;
            float dx = x - cx(i), dy = y - cy(i);
            if (dx * dx + dy * dy <= r * r) {
                if (!sel.isEmpty()) {
                    int l = sel.get(sel.size() - 1);
                    int lr = l / 3, lc = l % 3, ir = i / 3, ic = i % 3;
                    if ((lr + ir) % 2 == 0 && (lc + ic) % 2 == 0) {
                        int mid = ((lr + ir) / 2) * 3 + (lc + ic) / 2;
                        if (mid != l && mid != i && !sel.contains(mid)) sel.add(mid);
                    }
                }
                sel.add(i);
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        fx = e.getX();
        fy = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                sel.clear();
                drawing = true;
                hit(fx, fy);
                break;
            case MotionEvent.ACTION_MOVE:
                hit(fx, fy);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                drawing = false;
                if (!sel.isEmpty() && listener != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i : sel) {
                        if (sb.length() > 0) sb.append('-');
                        sb.append(i);
                    }
                    listener.onPattern(sb.toString());
                }
                postDelayed(() -> { if (!drawing) { sel.clear(); invalidate(); } }, 350);
                break;
        }
        invalidate();
        return true;
    }

    @Override
    protected void onDraw(Canvas c) {
        for (int k = 1; k < sel.size(); k++) {
            int a = sel.get(k - 1), b = sel.get(k);
            c.drawLine(cx(a), cy(a), cx(b), cy(b), line);
        }
        if (drawing && !sel.isEmpty()) {
            int l = sel.get(sel.size() - 1);
            c.drawLine(cx(l), cy(l), fx, fy, line);
        }
        float r = cell() * 0.09f;
        for (int i = 0; i < 9; i++) {
            boolean on = sel.contains(i);
            c.drawCircle(cx(i), cy(i), on ? r * 1.5f : r, on ? dotOn : dot);
        }
    }
}
