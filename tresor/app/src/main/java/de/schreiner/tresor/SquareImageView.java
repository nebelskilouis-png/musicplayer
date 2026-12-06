package de.schreiner.tresor;

import android.content.Context;
import android.widget.ImageView;

/** Quadratische Vorschau. */
public class SquareImageView extends ImageView {
    public SquareImageView(Context c) {
        super(c);
        setScaleType(ScaleType.CENTER_CROP);
    }

    @Override
    protected void onMeasure(int w, int h) {
        super.onMeasure(w, w);
    }
}
