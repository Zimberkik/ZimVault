package com.zimsoft.zimvault;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.VideoView;

import java.io.File;

/**
 * Видео с зумом.
 *
 * Два пальца — щипок (до 8x), при увеличении одним пальцем двигаем картинку.
 * Один тап — показать/скрыть контроллер, двойной — шторку (как у фото).
 */
public class ZoomVideoView extends FrameLayout {

    public interface Listener {
        void onDoubleTap();
    }

    private final VideoView video;
    private final MediaController controller;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private final Listener listener;

    private float scale = 1f;
    private float tx, ty;
    private float lastX, lastY;
    private boolean dragging;

    public ZoomVideoView(Context c, File file, Listener l) {
        super(c);
        listener = l;

        video = new VideoView(c);
        addView(video, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        controller = new MediaController(c);
        controller.setAnchorView(video);
        video.setMediaController(controller);
        video.setVideoPath(file.getAbsolutePath());
        video.setOnPreparedListener(mp -> video.start());
        video.setOnCompletionListener(mp -> controller.show(0));

        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float k = d.getScaleFactor();
                float target = Math.max(1f, Math.min(8f, scale * k));
                k = target / scale;
                if (k == 1f) return true;

                // точка под пальцами остаётся на месте
                float px = d.getFocusX() - getWidth() / 2f;
                float py = d.getFocusY() - getHeight() / 2f;
                tx = px - (px - tx) * k;
                ty = py - (py - ty) * k;
                scale = target;
                clamp();
                apply();
                return true;
            }
        });

        tapDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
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

    private void clamp() {
        float maxX = getWidth() * (scale - 1f) / 2f;
        float maxY = getHeight() * (scale - 1f) / 2f;
        tx = Math.max(-maxX, Math.min(maxX, tx));
        ty = Math.max(-maxY, Math.min(maxY, ty));
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        // всё берём себе: контроллер показываем сами, VideoView тач не нужен
        return true;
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
                if (dragging && !scaleDetector.isInProgress() && scale > 1f) {
                    tx += e.getX() - lastX;
                    ty += e.getY() - lastY;
                    clamp();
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
                break;
            default:
                break;
        }
        return true;
    }

    public void pause() {
        try {
            video.pause();
        } catch (Exception ignored) { }
    }

    public void release() {
        try {
            video.stopPlayback();
        } catch (Exception ignored) { }
    }

    /** Сброс зума — когда страница уходит с экрана. */
    public void resetZoom() {
        scale = 1f;
        tx = 0f;
        ty = 0f;
        apply();
    }

    public View videoView() {
        return video;
    }
}
