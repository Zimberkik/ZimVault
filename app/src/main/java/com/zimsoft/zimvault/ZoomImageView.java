package com.zimsoft.zimvault;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

import androidx.appcompat.widget.AppCompatImageView;

/**
 * Свой зум: щипок двумя пальцами, перетаскивание, двойной тап.
 *
 * Плавность держится на трёх вещах:
 * 1) состояние (масштаб + сдвиг) хранится отдельно, матрица собирается заново —
 *    никакого накопления ошибки и рывков от повторных postScale;
 * 2) за краем картинка упирается мягко (пружинка), а не встаёт колом;
 * 3) после пальца она доезжает по инерции и плавно возвращается в границы,
 *    а двойной тап — анимация, а не прыжок.
 */
public class ZoomImageView extends AppCompatImageView {

    /** Тапы по картинке: один — шторка, два — тоже шторка (зум двумя пальцами). */
    public interface TapListener {
        void onSingleTap();

        void onDoubleTap();
    }

    private static final float MAX_ZOOM = 8f;    // предел увеличения от «во весь экран»
    private static final float MIN_ZOOM = 0.8f;  // насколько можно отщипнуть меньше экрана
    private static final float ELASTIC = 0.34f;  // упругость за краем
    private static final int TAP_MS = 240;       // анимация двойного тапа
    private static final int SETTLE_MS = 220;    // возврат в границы

    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private final OverScroller scroller;
    private final DecelerateInterpolator ease = new DecelerateInterpolator(1.6f);

    private TapListener tapListener;

    private float baseScale = 1f;   // «во весь экран»
    private float scale = 1f;       // текущий масштаб картинки в пикселях экрана
    private float tx, ty;           // сдвиг картинки, пиксели экрана
    private int iw, ih;             // размер картинки

    private float lastX, lastY;
    private boolean dragging;
    private boolean pinching;
    private ValueAnimator anim;

    public ZoomImageView(Context c) {
        this(c, null);
    }

    public ZoomImageView(Context c, AttributeSet a) {
        super(c, a);
        setScaleType(ScaleType.MATRIX);
        scroller = new OverScroller(c);

        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                stopAnim();
                scroller.forceFinished(true);
                pinching = true;
                disallowParent(true);
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float f = d.getScaleFactor();
                if (!Float.isFinite(f) || f <= 0f) return true;
                float min = baseScale * MIN_ZOOM;
                float max = baseScale * MAX_ZOOM;
                if (scale * f < min) f = min / scale;
                else if (scale * f > max) f = max / scale;
                zoomBy(f, d.getFocusX(), d.getFocusY());
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector d) {
                pinching = false;
                settle();
            }
        });

        tapDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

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
                float k = target / scale;
                float ntx = e.getX() - (e.getX() - tx) * k;
                float nty = e.getY() - (e.getY() - ty) * k;
                float[] lim = limits(target);
                ntx = Math.min(lim[1], Math.max(lim[0], ntx));
                nty = Math.min(lim[3], Math.max(lim[2], nty));
                animateTo(target, ntx, nty, TAP_MS);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                // на «во весь экран» не мешаем листать фото, инерция — только в зуме
                if (scale <= baseScale * 1.01f) return false;
                fling(vx, vy);
                return true;
            }
        });
    }

    public void setTapListener(TapListener l) {
        tapListener = l;
    }

    /** Картинка сейчас крупнее экрана — значит палец наш, а не листалки. */
    public boolean isZoomed() {
        return scale > baseScale * 1.01f;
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

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        scroller.forceFinished(true);
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------ геометрия

    private void fit() {
        Drawable d = getDrawable();
        if (d == null || getWidth() == 0 || getHeight() == 0) return;
        int w = d.getIntrinsicWidth();
        int h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) return;

        stopAnim();
        scroller.forceFinished(true);

        iw = w;
        ih = h;
        baseScale = Math.min((float) getWidth() / w, (float) getHeight() / h);
        scale = baseScale;
        tx = (getWidth() - w * baseScale) / 2f;
        ty = (getHeight() - h * baseScale) / 2f;
        applyMatrix();
    }

    private void applyMatrix() {
        matrix.setScale(scale, scale);
        matrix.postTranslate(tx, ty);
        setImageMatrix(matrix);
    }

    /** Допустимый сдвиг при данном масштабе: {minX, maxX, minY, maxY}. */
    private float[] limits(float s) {
        float w = iw * s;
        float h = ih * s;
        float minX, maxX, minY, maxY;
        if (w <= getWidth()) {
            minX = maxX = (getWidth() - w) / 2f;
        } else {
            minX = getWidth() - w;
            maxX = 0f;
        }
        if (h <= getHeight()) {
            minY = maxY = (getHeight() - h) / 2f;
        } else {
            minY = getHeight() - h;
            maxY = 0f;
        }
        return new float[]{minX, maxX, minY, maxY};
    }

    /** Мягкий упор: за границей картинка идёт с сопротивлением, а не встаёт. */
    private static float resist(float v, float min, float max, float span) {
        if (v < min) {
            float d = min - v;
            return min - d * ELASTIC / (1f + d / span);
        }
        if (v > max) {
            float d = v - max;
            return max + d * ELASTIC / (1f + d / span);
        }
        return v;
    }

    private void elasticBounds() {
        float[] lim = limits(scale);
        float spanX = Math.max(1f, getWidth());
        float spanY = Math.max(1f, getHeight());
        if (lim[0] == lim[1]) {
            // картинка уже экрана — держим по центру
            tx = lim[0];
        } else {
            tx = resist(tx, lim[0], lim[1], spanX);
        }
        if (lim[2] == lim[3]) {
            ty = lim[2];
        } else {
            ty = resist(ty, lim[2], lim[3], spanY);
        }
    }

    /** Масштаб вокруг точки под пальцами: она остаётся на месте. */
    private void zoomBy(float f, float fx, float fy) {
        if (f == 1f) return;
        tx = fx - (fx - tx) * f;
        ty = fy - (fy - ty) * f;
        scale = scale * f;
        elasticBounds();
        applyMatrix();
    }

    // ------------------------------------------------------------ возврат в границы

    /** Плавно доводит масштаб и сдвиг до допустимых значений. */
    private void settle() {
        if (iw <= 0) return;
        float ts = Math.max(baseScale, Math.min(baseScale * MAX_ZOOM, scale));
        float[] lim = limits(ts);
        float nx = Math.min(lim[1], Math.max(lim[0], tx));
        float ny = Math.min(lim[3], Math.max(lim[2], ty));

        boolean need = Math.abs(ts - scale) > 0.001f
                || Math.abs(nx - tx) > 0.5f
                || Math.abs(ny - ty) > 0.5f;
        if (need) animateTo(ts, nx, ny, SETTLE_MS);
    }

    private void animateTo(final float ts, final float nx, final float ny, int ms) {
        stopAnim();
        final float s0 = scale;
        final float x0 = tx;
        final float y0 = ty;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(ms);
        a.setInterpolator(ease);
        a.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            scale = s0 + (ts - s0) * t;
            tx = x0 + (nx - x0) * t;
            ty = y0 + (ny - y0) * t;
            applyMatrix();
        });
        anim = a;
        a.start();
    }

    private void stopAnim() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }

    // ------------------------------------------------------------ инерция

    private void fling(float vx, float vy) {
        if (iw <= 0) return;
        float[] lim = limits(scale);
        int overX = Math.round(getWidth() / 6f);
        int overY = Math.round(getHeight() / 6f);
        scroller.forceFinished(true);
        scroller.fling(
                Math.round(tx), Math.round(ty),
                Math.round(vx), Math.round(vy),
                Math.round(lim[0]), Math.round(lim[1]),
                Math.round(lim[2]), Math.round(lim[3]),
                overX, overY);
        postInvalidateOnAnimation();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.getCurrX();
            ty = scroller.getCurrY();
            applyMatrix();
            postInvalidateOnAnimation();
        }
    }

    // ------------------------------------------------------------ тач

    private void disallowParent(boolean on) {
        ViewParent p = getParent();
        if (p != null) p.requestDisallowInterceptTouchEvent(on);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopAnim();
                scroller.forceFinished(true);
                lastX = e.getX();
                lastY = e.getY();
                dragging = true;
                // в зуме жест наш: иначе листалка страниц рвёт перетаскивание
                if (isZoomed()) disallowParent(true);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                disallowParent(true);
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && !pinching) {
                    float dx = e.getX() - lastX;
                    float dy = e.getY() - lastY;
                    if (dx != 0f || dy != 0f) {
                        tx += dx;
                        ty += dy;
                        elasticBounds();
                        applyMatrix();
                    }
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
                if (!pinching) settle();
                break;
            default:
                break;
        }
        scaleDetector.onTouchEvent(e);
        tapDetector.onTouchEvent(e);
        return true;
    }
}
