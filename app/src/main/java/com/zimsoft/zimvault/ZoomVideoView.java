package com.zimsoft.zimvault;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.View.OnTouchListener;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;

/**
 * Видео (и аудио) с зумом и своей нижней панелью.
 *
 * Кадр вписывается в экран целиком (как «вписать», а не «растянуть») и стоит по центру:
 * VideoView ровно того размера, что и картинка видео, поэтому ничего не обрезается
 * и не уезжает в угол.
 *
 * Таймлайн — не системный MediaController, а своя панель ВНУТРИ этого вида.
 * Это важно: MediaController живёт отдельным окном и остаётся висеть на экране,
 * даже когда страница с видео уже уехала, — из-за этого таймлайн «не скрывался»
 * и продолжал идти поверх фото. Своя панель уезжает вместе со страницей.
 *
 * Два пальца — щипок (до 8x), при увеличении одним пальцем двигаем картинку.
 * Один тап — показать/скрыть панель, двойной — шторку (как у фото).
 *
 * В зуме жест забираем у листалки страниц (requestDisallowInterceptTouchEvent),
 * иначе ViewPager2 перехватывает палец и вместо зума листает файлы.
 */
public class ZoomVideoView extends FrameLayout {

    public interface Listener {
        /** Двойной тап — прячем/показываем верхнюю шторку. */
        void onDoubleTap();

        /** Откуда продолжать: сохранённая в этой сессии позиция файла, мс. */
        int progressOf(File f);

        /** Запомнить позицию файла в этой сессии. */
        void onProgress(File f, int ms);
    }

    private static final float MAX_ZOOM = 8f;
    private static final float ELASTIC = 0.34f;
    private static final int SETTLE_MS = 200;
    /** Сколько панель висит без касаний, мс. */
    private static final int PANEL_HIDE_MS = 3200;
    /** Позиция ближе к концу считается «досмотрено» — в следующий раз с начала. */
    private static final int END_GAP_MS = 700;

    private final File playFile;   // что реально играем (расшифрованная копия)
    private final File keyFile;    // по чему помним позицию (имя + размер в сейфе)
    private final Listener listener;
    private final VideoView video;

    private final LinearLayout panel;
    private final ImageButton btnPlay;
    private final SeekBar seek;
    private final TextView time;
    private final TextView label;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!panelShown()) return;
            updatePanel();
            if (isPlaying()) handler.postDelayed(this, 500);
        }
    };
    private final Runnable hideTask = new Runnable() {
        @Override
        public void run() {
            hidePanel();
        }
    };
    /** Панель и таймлайн не отдаём листалке: иначе свайп по ползунку листает файлы. */
    private final OnTouchListener holdPager = new OnTouchListener() {
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                disallowParent(true);
                handler.removeCallbacks(hideTask);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                disallowParent(false);
                scheduleHide();
            }
            return false;
        }
    };

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private final DecelerateInterpolator ease = new DecelerateInterpolator(1.6f);

    private float scale = 1f;
    private float tx, ty;
    private float lastX, lastY;
    private boolean dragging;

    private int vw, vh;              // размеры кадра видео (0 — звук без картинки)
    private boolean prepared;
    private int durationMs;
    private int startMs;             // откуда продолжать в этот раз
    private boolean wantPlay;        // играть ли, когда файл доготовится
    private boolean released;
    private ValueAnimator anim;

    public ZoomVideoView(Context c, File play, File key, Listener l) {
        super(c);
        this.playFile = play;
        this.keyFile = key;
        this.listener = l;
        this.startMs = l == null ? 0 : l.progressOf(key);

        video = new VideoView(c);
        addView(video, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));

        label = new TextView(c);
        label.setTextColor(Color.WHITE);
        label.setTextSize(16f);
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(32), 0, dp(32), 0);
        label.setText(Names.display(key));
        label.setVisibility(GONE);
        addView(label, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setBackgroundResource(R.drawable.bg_player);
        panel.setPadding(dp(4), dp(4), dp(14), dp(4));
        panel.setAlpha(0f);
        panel.setVisibility(GONE);

        btnPlay = new ImageButton(c);
        btnPlay.setImageResource(R.drawable.ic_play);
        btnPlay.setColorFilter(Color.WHITE);
        btnPlay.setBackground(null);
        btnPlay.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnPlay.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnPlay.setOnClickListener(v -> togglePlay());
        btnPlay.setOnTouchListener(holdPager);
        panel.addView(btnPlay, new LinearLayout.LayoutParams(dp(42), dp(42)));

        seek = new SeekBar(c);
        seek.setMax(1000);
        seek.setProgressDrawable(getResources().getDrawable(R.drawable.bg_seekbar, c.getTheme()));
        seek.setThumb(getResources().getDrawable(R.drawable.thumb_dot, c.getTheme()));
        seek.setSplitTrack(false);
        seek.setPadding(0, dp(8), 0, dp(8));
        seek.setMinimumHeight(dp(20));
        seek.setOnTouchListener(holdPager);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                int to = durationMs > 0 ? (int) ((long) durationMs * progress / 1000L) : 0;
                try {
                    video.seekTo(to);
                } catch (Exception ignored) { }
                time.setText(clock(to) + " / " + clock(durationMs));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                handler.removeCallbacks(tick);
                handler.removeCallbacks(hideTask);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                scheduleHide();
                handler.removeCallbacks(tick);
                handler.post(tick);
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        slp.leftMargin = dp(2);
        slp.rightMargin = dp(10);
        panel.addView(seek, slp);

        time = new TextView(c);
        time.setTextColor(Color.WHITE);
        time.setTextSize(12f);
        time.setText("0:00 / 0:00");
        panel.addView(time, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams plp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(50), Gravity.BOTTOM);
        plp.leftMargin = dp(10);
        plp.rightMargin = dp(10);
        plp.bottomMargin = dp(22);
        addView(panel, plp);

        video.setOnPreparedListener(mp -> {
            prepared = true;
            vw = mp.getVideoWidth();
            vh = mp.getVideoHeight();
            durationMs = Math.max(0, mp.getDuration());
            fitVideo();
            // у звука картинки нет — показываем название, чтобы экран не был пустым
            if (vw <= 0 || vh <= 0) label.setVisibility(VISIBLE);
            if (startMs > 0 && durationMs > 0 && startMs < durationMs - END_GAP_MS) {
                try {
                    video.seekTo(startMs);
                } catch (Exception ignored) { }
            }
            try {
                if (wantPlay) video.start();
                else video.pause();
            } catch (Exception ignored) { }
            updatePanel();
        });
        video.setOnCompletionListener(mp -> {
            wantPlay = false;
            if (listener != null) listener.onProgress(keyFile, 0);
            updatePanel();
            showPanel();
        });

        video.setVideoPath(playFile.getAbsolutePath());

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
                togglePanel();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (listener != null) listener.onDoubleTap();
                return true;
            }
        });
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String clock(int ms) {
        if (ms < 0) ms = 0;
        int total = ms / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.US, "%d:%02d", m, s);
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

    // ---------------------------------------------------------------- панель

    private boolean panelShown() {
        return panel.getVisibility() == VISIBLE && panel.getAlpha() > 0.5f;
    }

    private void togglePanel() {
        if (panelShown()) hidePanel();
        else showPanel();
    }

    private void showPanel() {
        handler.removeCallbacks(hideTask);
        panel.animate().cancel();
        panel.setVisibility(VISIBLE);
        panel.animate().alpha(1f).setDuration(150).start();
        updatePanel();
        handler.removeCallbacks(tick);
        handler.post(tick);
        scheduleHide();
    }

    private void hidePanel() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(hideTask);
        panel.animate().cancel();
        panel.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            if (panel.getAlpha() < 0.5f) panel.setVisibility(GONE);
        }).start();
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideTask);
        if (wantPlay) handler.postDelayed(hideTask, PANEL_HIDE_MS);
    }

    private void updatePanel() {
        int pos = 0;
        int dur = durationMs;
        try {
            pos = video.getCurrentPosition();
            if (dur <= 0) dur = video.getDuration();
        } catch (Exception ignored) { }
        durationMs = Math.max(0, dur);
        if (durationMs > 0) {
            seek.setProgress((int) Math.min(1000L, (long) pos * 1000L / durationMs));
        } else {
            seek.setProgress(0);
        }
        time.setText(clock(pos) + " / " + clock(durationMs));
        btnPlay.setImageResource(isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);
    }

    private void togglePlay() {
        if (isPlaying()) {
            wantPlay = false;
            saveProgress();
            try {
                video.pause();
            } catch (Exception ignored) { }
            updatePanel();
            scheduleHide();
        } else {
            wantPlay = true;
            try {
                if (durationMs > 0 && video.getCurrentPosition() >= durationMs - END_GAP_MS) video.seekTo(0);
                video.start();
            } catch (Exception ignored) { }
            updatePanel();
            handler.removeCallbacks(tick);
            handler.post(tick);
            scheduleHide();
        }
    }

    /** Прячем панель снаружи (страница уехала, приложение ушло в фон). */
    public void hideControls() {
        hidePanel();
    }

    // ---------------------------------------------------------------- зум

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

    // ---------------------------------------------------------------- тач

    /** Панель трогаем как обычные кнопки, всё остальное — зум и тапы. */
    private boolean inPanel(MotionEvent e) {
        return panelShown() && e.getY() >= panel.getTop() && e.getY() <= panel.getBottom();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (inPanel(e)) return false;
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (inPanel(e)) {
            // попали в подложку панели, а не в ползунок — просто продлеваем показ
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) scheduleHide();
            return true;
        }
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

    // ---------------------------------------------------------------- играем

    /**
     * Играть или молчать. Вызывается только для страницы, которая на экране:
     * соседние страницы глушатся, иначе их звук накладывается на текущее видео.
     * Если файл ещё готовится, VideoView запомнит «играть после подготовки».
     */
    public void setPlaying(boolean on) {
        if (released) return;
        wantPlay = on;
        try {
            if (on) {
                if (prepared && durationMs > 0 && video.getCurrentPosition() >= durationMs - END_GAP_MS) {
                    video.seekTo(0);
                }
                video.start();
            } else {
                saveProgress();
                video.pause();
                hidePanel();
            }
        } catch (Exception ignored) { }
    }

    public boolean isPlaying() {
        try {
            return video.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    /** Позиция для сохранения в сессии: у самого конца — считаем, что досмотрено. */
    private void saveProgress() {
        if (listener == null) return;
        int p;
        try {
            p = video.getCurrentPosition();
        } catch (Exception e) {
            return;
        }
        if (durationMs > 0 && p >= durationMs - END_GAP_MS) p = 0;
        listener.onProgress(keyFile, Math.max(0, p));
    }

    public void pause() {
        wantPlay = false;
        saveProgress();
        try {
            video.pause();
        } catch (Exception ignored) { }
        hidePanel();
    }

    /** Полное освобождение: страница ушла из списка, звук больше не нужен. */
    public void release() {
        if (released) return;
        released = true;
        saveProgress();
        stopAnim();
        handler.removeCallbacksAndMessages(null);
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

    @Override
    protected void onDetachedFromWindow() {
        // страница уехала: звук и панель гасим сразу, не надеясь на листалку
        pause();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) pause();
    }
}
