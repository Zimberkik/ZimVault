package com.zimsoft.zimvault;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.zimsoft.zimvault.databinding.ItemMediaBinding;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaAdapter extends RecyclerView.Adapter<MediaAdapter.VH> {

    public interface Listener {
        void onClick(File file, int position);

        void onLongClick(File file);
    }

    private static final ExecutorService io = Executors.newFixedThreadPool(2);

    private final Context ctx;
    private final Vault vault;
    private final List<File> items = new ArrayList<>();
    private final Listener listener;
    private boolean plain;

    /** Файлы уже открытые (распакованный архив) — расшифровывать не надо. */
    public void setPlain(boolean on) {
        plain = on;
    }

    public MediaAdapter(Context c, Listener listener) {
        this.ctx = c.getApplicationContext();
        this.vault = new Vault(c);
        this.listener = listener;
    }

    public void setItems(List<File> files) {
        items.clear();
        items.addAll(files);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(ItemMediaBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        final File f = items.get(position);
        final ItemMediaBinding b = h.b;
        b.name.setText(Names.display(f));
        b.thumb.setTag(f);

        if (Vault.isImage(f) || Vault.isVideo(f)) {
            final boolean video = Vault.isVideo(f);
            b.play.setVisibility(video ? View.VISIBLE : View.GONE);
            resetThumb(b);

            // файлы в сейфе зашифрованы: фото расшифровываем во временную папку,
            // у видео берём кадр прямо из шифра (Thumbs)
            io.execute(() -> {
                File p = null;
                try {
                    p = video ? Thumbs.get(ctx, f, plain) : (plain ? f : vault.plain(f));
                } catch (Exception ignored) { }
                final File pf = p;
                b.thumb.post(() -> {
                    if (b.thumb.getTag() != f) return;
                    if (pf != null) Glide.with(b.thumb).load(pf).centerCrop().into(b.thumb);
                    else placeholder(b, f);
                });
            });
        } else if (Vault.isPdf(f)) {
            // превью PDF — первая страница, целиком (fitCenter), как лист бумаги
            b.play.setVisibility(View.GONE);
            resetThumb(b);
            final boolean plainPdf = plain;
            io.execute(() -> {
                File t = null;
                try {
                    t = Thumbs.pdf(ctx, plainPdf ? f : vault.plain(f));
                } catch (Exception ignored) { }
                final File tf = t;
                b.thumb.post(() -> {
                    if (b.thumb.getTag() != f) return;
                    if (tf != null) Glide.with(b.thumb).load(tf).fitCenter().into(b.thumb);
                    else placeholder(b, f);
                });
            });
        } else {
            // документам, архивам, музыке и прочему — тематическая карточка
            placeholder(b, f);
        }

        b.getRoot().setOnClickListener(v -> listener.onClick(f, h.getAdapterPosition()));
        b.getRoot().setOnLongClickListener(v -> {
            listener.onLongClick(f);
            return true;
        });
    }

    /** Подготовить плитку под новую картинку (сбросить старое превью и фильтры). */
    private void resetThumb(ItemMediaBinding b) {
        b.thumb.clearColorFilter();
        b.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        b.thumb.setImageDrawable(null);
        Glide.with(b.thumb).clear(b.thumb);
    }

    /** Тематическая заглушка по расширению файла. */
    private void placeholder(ItemMediaBinding b, File f) {
        b.play.setVisibility(View.GONE);
        Glide.with(b.thumb).clear(b.thumb);
        b.thumb.clearColorFilter();
        b.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        b.thumb.setImageBitmap(Placeholders.get(f));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final ItemMediaBinding b;

        VH(ItemMediaBinding b) {
            super(b.getRoot());
            this.b = b;
        }
    }
}
