package de.schreiner.tresor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/** Bildanzeige mit Zoom (Pinch/Doppeltipp), Verschieben und Wischen zum nächsten Bild. */
public class ZoomImageView extends ImageView {

    public interface Listener {
        void onSwipe(int dir);
        void onTap();
    }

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
                if (ns > 6f) { f = 6f / scale; ns = 6f; }
                scale = ns;
                m.postScale(f, f, d.getFocusX(), d.getFocusY());
                fix();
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
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (scale <= 1.01f && Math.abs(vx) > Math.abs(vy) && Math.abs(vx) > 600 && listener != null) {
                    listener.onSwipe(vx < 0 ? 1 : -1);
                    return true;
                }
                return false;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (scale > 1.01f) {
                    reset();
                } else {
                    scale = 2.5f;
                    m.postScale(2.5f, 2.5f, e.getX(), e.getY());
                    fix();
                }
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

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        reset();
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
        return true;
    }

    private void reset() {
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
