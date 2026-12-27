package com.zimsoft.zimvault;

import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.GridLayoutManager;

import com.zimsoft.zimvault.databinding.ActivityArchiveBinding;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Что внутри архива: сетка с превью, как папка на ПК.
 * Фото, видео и аудио открываются своим просмотрщиком, текст — сразу на экране,
 * остальное — «Открыть с помощью…».
 */
public class ArchiveActivity extends BaseActivity {

    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_PW = "pw";
    public static final String EXTRA_NAME = "name";

    private static final int TEXT_LIMIT = 200_000;

    private ActivityArchiveBinding b;
    private MediaAdapter adapter;
    private final List<File> files = new ArrayList<>();
    private File tempDir;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Dialog busy;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        b = ActivityArchiveBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        String uri = getIntent().getStringExtra(EXTRA_URI);
        String pw = getIntent().getStringExtra(EXTRA_PW);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        if (uri == null) {
            finish();
            return;
        }

        b.toolbar.setTitle(name == null ? "Архив" : name);
        b.toolbar.setNavigationOnClickListener(v -> finish());

        tempDir = new File(getCacheDir(), "arch/" + Integer.toHexString(uri.hashCode()));
        // подчищаем всё, что осталось от прошлых архивов (и от убитого процесса)
        deleteTree(new File(getCacheDir(), "arch"));

        adapter = new MediaAdapter(this, new MediaAdapter.Listener() {
            @Override
            public void onClick(File f, int position) {
                open(f);
            }

            @Override
            public void onLongClick(File f) {
                openWith(f);
            }
        });
        adapter.setPlain(true);

        b.list.setLayoutManager(new GridLayoutManager(this, 3));
        b.list.setAdapter(adapter);

        unpack(Uri.parse(uri), pw);
    }

    // ------------------------------------------------------------ распаковка

    private void unpack(Uri uri, String pw) {
        busy = Ui.busy(this, "Распаковываю архив…");
        io.execute(() -> {
            final List<File> out = new ArrayList<>();
            String err = null;

            try (ArchiveReader ar = ArchiveReader.open(this, uri, pw)) {
                List<ArchiveReader.Item> items = ar.items();
                int total = 0;
                for (ArchiveReader.Item it : items) {
                    if (!it.dir) total++;
                }
                if (!tempDir.exists() && !tempDir.mkdirs()) {
                    throw new IOException("Нет временной папки");
                }

                int n = 0;
                for (ArchiveReader.Item it : items) {
                    if (it.dir) continue;
                    String path = safePath(it.name);
                    if (path.isEmpty()) continue;

                    File f = new File(tempDir, path);
                    File parent = f.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();

                    try (InputStream in = ar.open(it); OutputStream os = new FileOutputStream(f)) {
                        byte[] buf = new byte[64 * 1024];
                        int r;
                        while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
                    } catch (Exception e) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                        continue;
                    }
                    out.add(f);
                    n++;
                    final int done = n;
                    final int all = total;
                    ui.post(() -> {
                        if (!isFinishing()) b.toolbar.setSubtitle(done + " из " + all);
                    });
                }
            } catch (Exception e) {
                err = String.valueOf(e.getMessage());
            }

            out.sort((x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            final String error = err;

            ui.post(() -> {
                if (isFinishing()) return;
                if (busy != null && busy.isShowing()) busy.dismiss();

                if (error != null && out.isEmpty()) {
                    Ui.result(this, "Не получилось", error);
                    finish();
                    return;
                }

                files.clear();
                files.addAll(out);
                adapter.setItems(files);
                b.toolbar.setSubtitle("Файлов: " + files.size());
                b.empty.setVisibility(files.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    // ------------------------------------------------------------ открытие

    private void open(File f) {
        String low = f.getName().toLowerCase(Locale.US);
        if (Vault.isImage(f) || Vault.isVideo(f) || Vault.isAudio(f)) {
            openMedia(f);
        } else if (isText(low)) {
            showText(f);
        } else {
            openWith(f);
        }
    }

    private static boolean isText(String low) {
        return low.endsWith(".txt") || low.endsWith(".log")
                || low.endsWith(".json") || low.endsWith(".xml") || low.endsWith(".csv")
                || low.endsWith(".ini") || low.endsWith(".cfg") || low.endsWith(".conf")
                || low.endsWith(".yml") || low.endsWith(".yaml") || low.endsWith(".srt")
                || low.endsWith(".properties") || low.endsWith(".toml") || low.endsWith(".sql")
                || low.endsWith(".js") || low.endsWith(".css") || low.endsWith(".java")
                || low.endsWith(".kt") || low.endsWith(".py") || low.endsWith(".sh");
    }

    /** Фото, видео и аудио — в свой просмотрщик, листать свайпом. */
    private void openMedia(File f) {
        File dir = f.getParentFile();
        if (dir == null) return;

        List<File> media = new ArrayList<>();
        for (File x : Vault.files(dir)) {
            if (Vault.isMedia(x) || Vault.isAudio(x)) media.add(x);
        }
        int pos = Math.max(0, media.indexOf(f));

        Intent i = new Intent(this, ViewerActivity.class);
        i.putExtra(ViewerActivity.EXTRA_DIR, dir.getAbsolutePath());
        i.putExtra(ViewerActivity.EXTRA_POS, pos);
        i.putExtra(ViewerActivity.EXTRA_PLAIN, true);
        startActivity(i);
    }

    private void showText(File f) {
        String text;
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[TEXT_LIMIT];
            int n = 0;
            int r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
            text = new String(buf, 0, n, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            if (f.length() > n) text += "\n\n… (файл больше, показано начало)";
        } catch (Exception e) {
            Ui.result(this, f.getName(), "Не удалось прочитать: " + e.getMessage());
            return;
        }
        Ui.result(this, f.getName(), text);
    }

    /** Всё остальное — своим приложением (pdf — MuPDF, md — Markor), иначе «Открыть с помощью…». */
    private void openWith(File f) {
        OpenWith.open(this, f);
    }

    // -------------------------------------------------------------- мелочи

    private static String safePath(String name) {
        if (name == null) return "";
        String s = name.replace('\\', '/');
        StringBuilder sb = new StringBuilder();
        for (String part : s.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(part);
        }
        return sb.toString();
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteTree(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // распакованное лежит в кеше открытым текстом — убираем за собой
        if (isFinishing()) deleteTree(tempDir);
    }
}
