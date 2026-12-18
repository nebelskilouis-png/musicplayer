package de.schreiner.tresor;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

/** Bildanzeige mit Zoom (Pinch/Doppeltipp) und Verschieben. Wischen übernimmt der ViewPager. */
public class ZoomImageView extends ImageView {

    public interface Listener {
        void onTap();

        /** Wird einmal pro Bild aufgerufen, wenn stark gezoomt wird (für schärfere Auflösung). */
        default void onDeepZoom() { }
    }

    /** Doppeltipp-Stufen: 1. Tipp, 2. Tipp (3. Tipp = zurück) */
    public static float level1 = 2.5f, level2 = 6f;
    private boolean deepFired = false;

    private float maxScale() { return Math.max(8f, level2); }

    private final Matrix m = new Matrix();
    private float scale = 1f;
    private final ScaleGestureDetector sgd;
    private final GestureDetector gd;
    private Listener listener;

    public ZoomImageView(Context c) {
        super(c);
        setScaleType(ScaleType.MATRIX);
        sgd = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float f = d.getScaleFactor();
                float ns = scale * f;
                if (ns < 1f) { f = 1f / scale; ns = 1f; }
                if (ns > maxScale()) { f = maxScale() / scale; ns = maxScale(); }
                scale = ns;
                m.postScale(f, f, d.getFocusX(), d.getFocusY());
                fix();
                checkDeep();
                return true;
            }
        });
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) { return true; }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (scale > 1.01f) {
                    m.postTranslate(-dx, -dy);
                    fix();
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (scale < 1.01f) animateZoom(level1 / scale, e.getX(), e.getY());
                else if (scale < level2 * 0.95f) animateZoom(level2 / scale, e.getX(), e.getY());
                else animateZoom(1f / scale, getWidth() / 2f, getHeight() / 2f);
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) listener.onTap();
                return true;
            }
        });
    }

    public void setListener(Listener l) { listener = l; }

    public boolean isZoomed() { return scale > 1.01f; }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        deepFired = false;
        reset();
    }

    /** Schärferes Bild einsetzen, ohne Zoom/Position zu verlieren. */
    public void swapKeepZoom(Bitmap bm) {
        Drawable d = getDrawable();
        if (d == null || bm == null || d.getIntrinsicWidth() <= 0 || scale <= 1.01f) {
            setImageBitmap(bm);
            deepFired = true;
            return;
        }
        float r = d.getIntrinsicWidth() / (float) bm.getWidth();
        super.setImageBitmap(bm);
        m.preScale(r, r);
        setImageMatrix(m);
    }

    private void checkDeep() {
        if (!deepFired && scale > 2.0f && listener != null) {
            deepFired = true;
            listener.onDeepZoom();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        reset();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        sgd.onTouchEvent(e);
        gd.onTouchEvent(e);
        // Beim Zoomen soll der ViewPager nicht wischen
        ViewParent p = getParent();
        if (p != null && (scale > 1.01f || e.getPointerCount() > 1)) p.requestDisallowInterceptTouchEvent(true);
        return true;
    }

    private void animateZoom(float factor, float px, float py) {
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(220);
        va.setInterpolator(new DecelerateInterpolator());
        final float start = scale;
        final float end = Math.max(1f, Math.min(maxScale(), start * factor));
        final float[] last = {start};
        va.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            float cur = start + (end - start) * t;
            float f = cur / last[0];
            last[0] = cur;
            scale = cur;
            m.postScale(f, f, px, py);
            fix();
            if (t >= 1f && end <= 1.001f) reset();
            checkDeep();
        });
        va.start();
    }

    public void reset() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        if (d == null || vw == 0 || vh == 0 || d.getIntrinsicWidth() <= 0) return;
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        float s = Math.min(vw / dw, vh / dh);
        m.reset();
        m.postScale(s, s);
        m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f);
        scale = 1f;
        setImageMatrix(m);
    }

    /** Dreht die Anzeige animiert um 90° und ruft danach end auf (dort neues Bitmap setzen). */
    public void rotateAnimated(Runnable end) {
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0) { end.run(); return; }
        reset();
        float vw = getWidth(), vh = getHeight();
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        float f = Math.min(vw / dw, vh / dh);
        float f2 = Math.min(vw / dh, vh / dw);
        float s = f2 / f;
        animate().rotationBy(90f).scaleX(s).scaleY(s).setDuration(260)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    setRotation(0f);
                    setScaleX(1f);
                    setScaleY(1f);
                    end.run();
                }).start();
    }

    private void fix() {
        Drawable d = getDrawable();
        if (d == null) return;
        int vw = getWidth(), vh = getHeight();
        RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        m.mapRect(r);
        float dx = 0, dy = 0;
        if (r.width() <= vw) dx = (vw - r.width()) / 2f - r.left;
        else if (r.left > 0) dx = -r.left;
        else if (r.right < vw) dx = vw - r.right;
        if (r.height() <= vh) dy = (vh - r.height()) / 2f - r.top;
        else if (r.top > 0) dy = -r.top;
        else if (r.bottom < vh) dy = vh - r.bottom;
        m.postTranslate(dx, dy);
        setImageMatrix(m);
    }
}
