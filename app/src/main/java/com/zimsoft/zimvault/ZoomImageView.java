package com.zimsoft.zimvault;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import androidx.appcompat.widget.AppCompatImageView;

/**
 * Свой зум: щипок двумя пальцами, перетаскивание, двойной тап.
 */
public class ZoomImageView extends AppCompatImageView {

    /** Тапы по картинке: один — шторка, два — тоже шторка (зум двумя пальцами). */
    public interface TapListener {
        void onSingleTap();

        void onDoubleTap();
    }

    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private TapListener tapListener;

    private float baseScale = 1f;
    private float scale = 1f;
    private float lastX, lastY;
    private boolean dragging;

    public ZoomImageView(Context c) {
        this(c, null);
    }

    public ZoomImageView(Context c, AttributeSet a) {
        super(c, a);
        setScaleType(ScaleType.MATRIX);

        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float f = d.getScaleFactor();
                float target = scale * f;
                float max = baseScale * 8f;
                if (target < baseScale) {
                    f = baseScale / scale;
                    target = baseScale;
                }
                if (target > max) {
                    f = max / scale;
                    target = max;
                }
                scale = target;
                matrix.postScale(f, f, d.getFocusX(), d.getFocusY());
                clamp();
                setImageMatrix(matrix);
                return true;
            }
        });

        tapDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (tapListener != null) {
                    tapListener.onSingleTap();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (tapListener != null) {
                    tapListener.onDoubleTap();
                    return true;
                }
                float target = scale > baseScale * 1.5f ? baseScale : baseScale * 3f;
                float f = target / scale;
                scale = target;
                matrix.postScale(f, f, e.getX(), e.getY());
                clamp();
                setImageMatrix(matrix);
                return true;
            }
        });
    }

    public void setTapListener(TapListener l) {
        tapListener = l;
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        post(this::fit);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
    }

    private void fit() {
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0 || getHeight() == 0) return;
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) return;

        baseScale = Math.min((float) getWidth() / iw, (float) getHeight() / ih);
        scale = baseScale;
        matrix.reset();
        matrix.postScale(baseScale, baseScale);
        matrix.postTranslate((getWidth() - iw * baseScale) / 2f, (getHeight() - ih * baseScale) / 2f);
        setImageMatrix(matrix);
    }

    private void clamp() {
        Drawable d = getDrawable();
        if (d == null) return;
        float[] v = new float[9];
        matrix.getValues(v);
        float tx = v[Matrix.MTRANS_X];
        float ty = v[Matrix.MTRANS_Y];
        float sc = v[Matrix.MSCALE_X];

        float w = d.getIntrinsicWidth() * sc;
        float h = d.getIntrinsicHeight() * sc;

        float minX, maxX, minY, maxY;
        if (w <= getWidth()) {
            float cx = (getWidth() - w) / 2f;
            minX = cx;
            maxX = cx;
        } else {
            minX = getWidth() - w;
            maxX = 0;
        }
        if (h <= getHeight()) {
            float cy = (getHeight() - h) / 2f;
            minY = cy;
            maxY = cy;
        } else {
            minY = getHeight() - h;
            maxY = 0;
        }

        float ntx = Math.min(maxX, Math.max(minX, tx));
        float nty = Math.min(maxY, Math.max(minY, ty));
        matrix.postTranslate(ntx - tx, nty - ty);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaleDetector.onTouchEvent(e);
        tapDetector.onTouchEvent(e);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX();
                lastY = e.getY();
                dragging = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && !scaleDetector.isInProgress()) {
                    float dx = e.getX() - lastX;
                    float dy = e.getY() - lastY;
                    matrix.postTranslate(dx, dy);
                    clamp();
                    setImageMatrix(matrix);
                }
                lastX = e.getX();
                lastY = e.getY();
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = e.getActionIndex();
                int other = idx == 0 ? 1 : 0;
                if (other < e.getPointerCount()) {
                    lastX = e.getX(other);
                    lastY = e.getY(other);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                break;
            default:
                break;
        }
        return true;
    }
}
