package com.zimsoft.zimvault;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.VideoView;

import java.io.File;

/**
 * Видео с зумом.
 *
 * Кадр вписывается в экран целиком (как «вписать», а не «растянуть») и стоит по центру:
 * VideoView ровно того размера, что и картинка видео, поэтому ничего не обрезается
 * и не уезжает в угол.
 *
 * Два пальца — щипок (до 8x), при увеличении одним пальцем двигаем картинку.
 * Один тап — показать/скрыть контроллер, двойной — шторку (как у фото).
 *
 * В зуме жест забираем у листалки страниц (requestDisallowInterceptTouchEvent),
 * иначе ViewPager2 перехватывает палец и вместо зума листает файлы.
 */
public class ZoomVideoView extends FrameLayout {

    public interface Listener {
        void onDoubleTap();
    }

    private static final float MAX_ZOOM = 8f;
    private static final float ELASTIC = 0.34f;
    private static final int SETTLE_MS = 200;

    private final VideoView video;
    private final MediaController controller;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private final Listener listener;
    private final DecelerateInterpolator ease = new DecelerateInterpolator(1.6f);

    private float scale = 1f;
    private float tx, ty;
    private float lastX, lastY;
    private boolean dragging;

    private int vw, vh;        // размеры кадра видео
    private boolean released;
    private ValueAnimator anim;

    public ZoomVideoView(Context c, File file, Listener l) {
        super(c);
        listener = l;

        video = new VideoView(c);
        addView(video, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));

        controller = new MediaController(c);
        controller.setAnchorView(video);
        video.setMediaController(controller);

        video.setOnPreparedListener(mp -> {
            vw = mp.getVideoWidth();
            vh = mp.getVideoHeight();
            fitVideo();
        });
        video.setOnCompletionListener(mp -> {
            try {
                controller.show(0);
            } catch (Exception ignored) { }
        });

        video.setVideoPath(file.getAbsolutePath());

        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                stopAnim();
                disallowParent(true);
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float k = d.getScaleFactor();
                if (!Float.isFinite(k) || k <= 0f) return true;
                float target = Math.max(1f, Math.min(MAX_ZOOM, scale * k));
                k = target / scale;
                if (k == 1f) return true;

                // точка под пальцами остаётся на месте
                float px = d.getFocusX() - getWidth() / 2f;
                float py = d.getFocusY() - getHeight() / 2f;
                tx = px - (px - tx) * k;
                ty = py - (py - ty) * k;
                scale = target;
                clampElastic();
                apply();
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector d) {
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
                toggleController();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (listener != null) listener.onDoubleTap();
                return true;
            }
        });
    }

    /**
     * Вписать кадр в экран: VideoView получает ровно размер кадра, вписанного
     * по пропорциям, и центрируется. Без этого поверхность видео была размером
     * с само видео и прилипала к левому верхнему углу.
     */
    private void fitVideo() {
        if (vw <= 0 || vh <= 0) return;
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;

        float fit = Math.min((float) w / vw, (float) h / vh);
        int tw = Math.max(1, Math.round(vw * fit));
        int th = Math.max(1, Math.round(vh * fit));

        ViewGroup.LayoutParams lp = video.getLayoutParams();
        if (lp.width == tw && lp.height == th) return;
        lp.width = tw;
        lp.height = th;
        if (lp instanceof LayoutParams) ((LayoutParams) lp).gravity = Gravity.CENTER;
        video.setLayoutParams(lp);
        apply();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fitVideo();
    }

    private void toggleController() {
        try {
            if (controller.isShowing()) controller.hide();
            else controller.show(0);
        } catch (Exception ignored) { }
    }

    private void apply() {
        video.setScaleX(scale);
        video.setScaleY(scale);
        video.setTranslationX(tx);
        video.setTranslationY(ty);
    }

    /** Сколько можно увести кадр в сторону, чтобы не открылась дырка. */
    private float maxPanX() {
        return Math.max(0f, (video.getWidth() * scale - getWidth()) / 2f);
    }

    private float maxPanY() {
        return Math.max(0f, (video.getHeight() * scale - getHeight()) / 2f);
    }

    /** Мягкий упор: за границей кадр идёт с сопротивлением, а не встаёт колом. */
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

    private void clampElastic() {
        float mx = maxPanX();
        float my = maxPanY();
        tx = resist(tx, -mx, mx, Math.max(1f, getWidth()));
        ty = resist(ty, -my, my, Math.max(1f, getHeight()));
    }

    /** Плавно доводит масштаб и сдвиг до допустимых значений. */
    private void settle() {
        float ts = Math.max(1f, Math.min(MAX_ZOOM, scale));
        float mx = Math.max(0f, (video.getWidth() * ts - getWidth()) / 2f);
        float my = Math.max(0f, (video.getHeight() * ts - getHeight()) / 2f);
        float nx = Math.max(-mx, Math.min(mx, tx));
        float ny = Math.max(-my, Math.min(my, ty));

        boolean need = Math.abs(ts - scale) > 0.001f
                || Math.abs(nx - tx) > 0.5f
                || Math.abs(ny - ty) > 0.5f;
        if (need) animateTo(ts, nx, ny);
    }

    private void animateTo(final float ts, final float nx, final float ny) {
        stopAnim();
        final float s0 = scale;
        final float x0 = tx;
        final float y0 = ty;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(SETTLE_MS);
        a.setInterpolator(ease);
        a.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            scale = s0 + (ts - s0) * t;
            tx = x0 + (nx - x0) * t;
            ty = y0 + (ny - y0) * t;
            apply();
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

    private void disallowParent(boolean on) {
        ViewParent p = getParent();
        if (p != null) p.requestDisallowInterceptTouchEvent(on);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        // всё берём себе: контроллер показываем сами, VideoView тач не нужен
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopAnim();
                lastX = e.getX();
                lastY = e.getY();
                dragging = true;
                // уже в зуме — жест наш, листалке его не отдаём
                if (scale > 1.01f) disallowParent(true);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                // второй палец = щипок: листалка страниц не должна его перехватить
                disallowParent(true);
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && !scaleDetector.isInProgress() && scale > 1f) {
                    tx += e.getX() - lastX;
                    ty += e.getY() - lastY;
                    clampElastic();
                    apply();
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
                settle();
                break;
            default:
                break;
        }
        scaleDetector.onTouchEvent(e);
        tapDetector.onTouchEvent(e);
        return true;
    }

    /**
     * Играть или молчать. Вызывается только для страницы, которая на экране:
     * соседние страницы глушатся, иначе их звук накладывается на текущее видео.
     * Если видео ещё готовится, VideoView запомнит «играть после подготовки».
     */
    public void setPlaying(boolean on) {
        if (released) return;
        try {
            if (on) video.start();
            else video.pause();
        } catch (Exception ignored) { }
    }

    public boolean isPlaying() {
        try {
            return video.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public void pause() {
        try {
            video.pause();
        } catch (Exception ignored) { }
    }

    /** Полное освобождение: страница ушла из списка, звук больше не нужен. */
    public void release() {
        if (released) return;
        released = true;
        stopAnim();
        try {
            video.pause();
        } catch (Exception ignored) { }
        try {
            video.stopPlayback();
        } catch (Exception ignored) { }
    }

    /** Сброс зума — когда страница уходит с экрана. */
    public void resetZoom() {
        stopAnim();
        scale = 1f;
        tx = 0f;
        ty = 0f;
        apply();
    }

    public View videoView() {
        return video;
    }
}
