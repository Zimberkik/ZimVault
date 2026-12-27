package com.zimsoft.zimvault;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.zimsoft.zimvault.databinding.ItemFolderBinding;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class FolderAdapter extends RecyclerView.Adapter<FolderAdapter.VH> {

    public interface Listener {
        void onClick(File folder);

        void onLongClick(File folder);
    }

    public static class Row {
        public final File file;
        public final int count;
        public final long size;

        public Row(File file, int count, long size) {
            this.file = file;
            this.count = count;
            this.size = size;
        }
    }

    private final List<Row> items = new ArrayList<>();
    private final Listener listener;

    public FolderAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setRows(List<Row> rows) {
        items.clear();
        items.addAll(rows);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(ItemFolderBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Row row = items.get(position);
        h.b.name.setText(Names.display(row.file));
        h.b.meta.setText(row.count + " " + plural(row.count, "файл", "файла", "файлов")
                + " · " + Vault.human(row.size));
        h.b.getRoot().setOnClickListener(v -> listener.onClick(row.file));
        h.b.getRoot().setOnLongClickListener(v -> {
            listener.onLongClick(row.file);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    public static String plural(int n, String one, String few, String many) {
        int a = Math.abs(n) % 100;
        int b = Math.abs(n) % 10;
        if (a > 10 && a < 20) return many;
        if (b == 1) return one;
        if (b >= 2 && b <= 4) return few;
        return many;
    }

    static class VH extends RecyclerView.ViewHolder {
        final ItemFolderBinding b;

        VH(ItemFolderBinding b) {
            super(b.getRoot());
            this.b = b;
        }
    }
}
