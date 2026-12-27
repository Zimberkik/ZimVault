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

    private final Vault vault;
    private final List<File> items = new ArrayList<>();
    private final Listener listener;
    private boolean plain;

    /** Файлы уже открытые (распакованный архив) — расшифровывать не надо. */
    public void setPlain(boolean on) {
        plain = on;
    }

    public MediaAdapter(Context c, Listener listener) {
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
        b.name.setText(f.getName());
        b.thumb.setTag(f);

        if (Vault.isImage(f) || (plain && Vault.isVideo(f))) {
            b.play.setVisibility(Vault.isVideo(f) ? View.VISIBLE : View.GONE);
            b.thumb.clearColorFilter();
            b.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            b.thumb.setImageDrawable(null);
            Glide.with(b.thumb).clear(b.thumb);

            // файлы в сейфе зашифрованы — сначала расшифровываем во временную папку
            io.execute(() -> {
                File p = null;
                try {
                    p = plain ? f : vault.plain(f);
                } catch (Exception ignored) { }
                final File pf = p;
                b.thumb.post(() -> {
                    if (b.thumb.getTag() != f) return;
                    if (pf != null) {
                        Glide.with(b.thumb).load(pf).centerCrop().into(b.thumb);
                    } else {
                        b.thumb.setScaleType(ImageView.ScaleType.CENTER);
                        b.thumb.setImageResource(R.drawable.ic_file);
                        b.thumb.setColorFilter(ContextCompat.getColor(b.thumb.getContext(), R.color.text_dim));
                    }
                });
            });
        } else if (Vault.isVideo(f)) {
            b.play.setVisibility(View.VISIBLE);
            Glide.with(b.thumb).clear(b.thumb);
            b.thumb.setScaleType(ImageView.ScaleType.CENTER);
            b.thumb.setImageResource(R.drawable.ic_file);
            b.thumb.setColorFilter(ContextCompat.getColor(b.thumb.getContext(), R.color.text_dim));
        } else {
            b.play.setVisibility(View.GONE);
            Glide.with(b.thumb).clear(b.thumb);
            b.thumb.setScaleType(ImageView.ScaleType.CENTER);
            b.thumb.setImageResource(R.drawable.ic_file);
            b.thumb.setColorFilter(ContextCompat.getColor(b.thumb.getContext(), R.color.text_dim));
        }

        b.getRoot().setOnClickListener(v -> listener.onClick(f, h.getAdapterPosition()));
        b.getRoot().setOnLongClickListener(v -> {
            listener.onLongClick(f);
            return true;
        });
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
