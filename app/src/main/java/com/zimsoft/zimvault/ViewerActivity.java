package com.zimsoft.zimvault;

import android.app.Dialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.bumptech.glide.Glide;
import com.zimsoft.zimvault.databinding.ActivityViewerBinding;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Полноэкранный просмотр: свайпы, зум, видео. */
public class ViewerActivity extends BaseActivity {

    public static final String EXTRA_DIR = "dir";
    public static final String EXTRA_POS = "pos";
    /** Файлы уже открытые (распакованный архив) — не расшифровывать. */
    public static final String EXTRA_PLAIN = "plain";
    private boolean plain;

    private ActivityViewerBinding b;
    private Vault vault;
    private final List<File> items = new ArrayList<>();
    private int pos;
    private PagerAdapter adapter;
    /** Страницы, которые сейчас прикреплены к листалке: только у текущей звук. */
    private final List<PagerAdapter.VH> attached = new ArrayList<>();
    private boolean appPaused;

    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        b = ActivityViewerBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        vault = new Vault(this);
        plain = getIntent().getBooleanExtra(EXTRA_PLAIN, false);
        String p = getIntent().getStringExtra(EXTRA_DIR);
        pos = getIntent().getIntExtra(EXTRA_POS, 0);
        File dir = p == null ? null : new File(p);
        if (dir == null || !dir.isDirectory()) {
            finish();
            return;
        }

        items.addAll(Vault.files(dir));
        if (plain) {
            // в архиве рядом с фото лежит всякое — листаем только медиа
            List<File> media = new ArrayList<>();
            for (File f : items) {
                if (Vault.isMedia(f) || Vault.isAudio(f)) media.add(f);
            }
            items.clear();
            items.addAll(media);
        }
        if (items.isEmpty()) {
            finish();
            return;
        }
        pos = Math.max(0, Math.min(pos, items.size() - 1));

        adapter = new PagerAdapter();
        b.pager.setAdapter(adapter);
        b.pager.setOffscreenPageLimit(1);
        b.pager.setCurrentItem(pos, false);
        b.pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                pos = position;
                updateBar();
                syncMedia();
            }
        });

        updateBar();
        b.btnBack.setOnClickListener(v -> finish());
        b.btnDelete.setOnClickListener(v -> confirmDelete());
        b.btnExport.setOnClickListener(v -> exportCurrent());
        if (plain) {
            // это файлы из архива, а не из сейфа — удалять и экспортировать тут нечего
            b.btnDelete.setVisibility(View.GONE);
            b.btnExport.setVisibility(View.GONE);
        }
    }

    private void updateBar() {
        if (items.isEmpty()) return;
        b.counter.setText((pos + 1) + " / " + items.size() + "   " + Names.display(items.get(pos)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        appPaused = false;
        syncMedia();
    }

    @Override
    protected void onPause() {
        appPaused = true;
        syncMedia();
        super.onPause();
    }

    /**
     * Звук только у страницы, которая на экране.
     * Без этого соседние видео продолжали играть свою дорожку поверх текущего файла.
     */
    private void syncMedia() {
        for (PagerAdapter.VH h : new ArrayList<>(attached)) {
            boolean cur = !appPaused && h.boundPos == pos;
            if (h.video != null) h.video.setPlaying(cur);
            if (h.audio != null) {
                try {
                    if (cur) h.audio.start();
                    else h.audio.pause();
                } catch (Exception ignored) { }
            }
        }
    }

    /** Глушим и освобождаем всё медиа из ячейки — дальше её содержимое выбрасывается. */
    private void stopMedia(PagerAdapter.VH h) {
        if (h.video != null) {
            h.video.release();
            h.video = null;
        }
        if (h.audio != null) {
            try {
                h.audio.stopPlayback();
            } catch (Exception ignored) { }
            h.audio = null;
        }
    }

    /** Шторка сверху: двойной тап по фото или видео прячет и показывает её. */
    private void toggleBar() {
        boolean visible = b.topbar.getVisibility() == View.VISIBLE && b.topbar.getAlpha() > 0.5f;
        b.topbar.animate().cancel();
        if (visible) {
            b.topbar.animate()
                    .alpha(0f)
                    .translationY(-b.topbar.getHeight())
                    .setDuration(180)
                    .withEndAction(() -> b.topbar.setVisibility(View.GONE))
                    .start();
        } else {
            b.topbar.setAlpha(0f);
            b.topbar.setTranslationY(-b.topbar.getHeight());
            b.topbar.setVisibility(View.VISIBLE);
            b.topbar.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(180)
                    .start();
        }
    }

    private void confirmDelete() {
        if (items.isEmpty()) return;
        File f = items.get(pos);
        Ui.confirm(this, "Удалить файл?",
                Names.display(f) + "\n\nФайл будет стёрт из сейфа без возможности восстановления.",
                "Удалить", () -> {
                    if (f.delete()) {
                        items.remove(pos);
                        adapter.notifyDataSetChanged();
                        if (items.isEmpty()) {
                            finish();
                            return;
                        }
                        pos = Math.min(pos, items.size() - 1);
                        b.pager.setCurrentItem(pos, false);
                        updateBar();
                    } else {
                        Ui.toast(this, "Не удалось удалить");
                    }
                });
    }

    private void exportCurrent() {
        if (items.isEmpty()) return;
        File f = items.get(pos);
        Dialog d = Ui.busy(this, "Экспортирую…");
        io.execute(() -> {
            try {
                vault.export(f);
                runOnUiThread(() -> {
                    if (!isFinishing() && d.isShowing()) d.dismiss();
                    Ui.toast(this, "Скопировано в память телефона");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!isFinishing() && d.isShowing()) d.dismiss();
                    Ui.result(this, "Ошибка экспорта", String.valueOf(e.getMessage()));
                });
            }
        });
    }

    private class PagerAdapter extends RecyclerView.Adapter<PagerAdapter.VH> {

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout v = new FrameLayout(ViewerActivity.this);
            v.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            final ViewGroup fl = (ViewGroup) h.itemView;
            // важное: старый контент ячейки мог быть видео — глушим, иначе играет дальше
            stopMedia(h);
            fl.removeAllViews();
            h.boundPos = position;

            final File f = items.get(position);
            final Object tag = new Object();
            h.itemView.setTag(tag);

            // пока расшифровываем файл — крутилка
            FrameLayout box = new FrameLayout(ViewerActivity.this);
            ProgressBar pb = new ProgressBar(ViewerActivity.this);
            box.addView(pb, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
            fl.addView(box, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            io.execute(() -> {
                File p = null;
                try {
                    p = plain ? f : vault.plain(f);
                } catch (Exception ignored) { }
                final File pf = p;
                runOnUiThread(() -> {
                    if (h.itemView.getTag() != tag) return;
                    fl.removeAllViews();
                    if (pf == null) {
                        TextView err = new TextView(ViewerActivity.this);
                        err.setText("Не удалось расшифровать\n" + Names.display(f));
                        err.setTextColor(Color.WHITE);
                        err.setGravity(Gravity.CENTER);
                        fl.addView(err, new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                        return;
                    }
                    build(fl, f, pf, h);
                });
            });
        }

        private void build(ViewGroup fl, File f, File plain, VH h) {
            if (Vault.isImage(f)) {
                ZoomImageView iv = new ZoomImageView(ViewerActivity.this);
                iv.setTapListener(new ZoomImageView.TapListener() {
                    @Override
                    public void onSingleTap() {
                        toggleBar();
                    }

                    @Override
                    public void onDoubleTap() {
                        toggleBar();
                    }
                });
                fl.addView(iv, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                Glide.with(ViewerActivity.this).load(plain).into(iv);
                syncMedia();
            } else if (Vault.isVideo(f)) {
                // видео с зумом двумя пальцами и двойным тапом на шторку
                ZoomVideoView zv = new ZoomVideoView(ViewerActivity.this, plain, ViewerActivity.this::toggleBar);
                fl.addView(zv, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                h.video = zv;
                syncMedia();
            } else if (Vault.isAudio(f)) {
                VideoView vv = new VideoView(ViewerActivity.this);
                MediaController mc = new MediaController(ViewerActivity.this);
                mc.setAnchorView(vv);
                vv.setMediaController(mc);
                fl.addView(vv, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                vv.setVideoPath(plain.getAbsolutePath());
                h.audio = vv;
                syncMedia();
            } else {
                LinearLayout box = new LinearLayout(ViewerActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setGravity(Gravity.CENTER);
                box.setPadding(40, 40, 40, 40);

                ImageView icon = new ImageView(ViewerActivity.this);
                icon.setImageResource(R.drawable.ic_file);
                icon.setColorFilter(Color.parseColor("#93A0AE"));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(96, 96);
                box.addView(icon, ilp);

                TextView tv = new TextView(ViewerActivity.this);
                tv.setText(Names.display(f));
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(16f);
                tv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = 18;
                box.addView(tv, tlp);

                fl.addView(box, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public void onViewAttachedToWindow(@NonNull VH holder) {
            super.onViewAttachedToWindow(holder);
            if (!attached.contains(holder)) attached.add(holder);
            syncMedia();
        }

        @Override
        public void onViewDetachedFromWindow(@NonNull VH holder) {
            super.onViewDetachedFromWindow(holder);
            attached.remove(holder);
            if (holder.video != null) {
                holder.video.pause();
                holder.video.resetZoom();
            }
            if (holder.audio != null) holder.audio.pause();
        }

        @Override
        public void onViewRecycled(@NonNull VH holder) {
            super.onViewRecycled(holder);
            attached.remove(holder);
            stopMedia(holder);
        }

        class VH extends RecyclerView.ViewHolder {
            ZoomVideoView video;
            VideoView audio;
            int boundPos = -1;

            VH(@NonNull View itemView) {
                super(itemView);
            }
        }
    }
}
