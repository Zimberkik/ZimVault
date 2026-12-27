package com.zimsoft.zimvault;

import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MenuItem;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.GridLayoutManager;

import com.zimsoft.zimvault.databinding.ActivityFolderBinding;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class FolderActivity extends BaseActivity implements MediaAdapter.Listener {

    public static final String EXTRA_DIR = "dir";

    private ActivityFolderBinding b;
    private Vault vault;
    private File dir;
    private MediaAdapter adapter;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<String[]> filesLauncher;
    private ActivityResultLauncher<Uri> treeLauncher;
    private Dialog busy;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        b = ActivityFolderBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        vault = new Vault(this);
        String p = getIntent().getStringExtra(EXTRA_DIR);
        dir = p == null ? null : new File(p);
        if (dir == null || !dir.isDirectory()) {
            finish();
            return;
        }

        b.toolbar.setTitle(Names.display(dir));
        b.toolbar.setNavigationOnClickListener(v -> finish());
        b.toolbar.inflateMenu(R.menu.menu_folder);
        b.toolbar.setOnMenuItemClickListener(this::onMenu);

        adapter = new MediaAdapter(this, this);
        b.list.setLayoutManager(new GridLayoutManager(this, 3));
        b.list.setAdapter(adapter);
        b.fab.setOnClickListener(v -> filesLauncher.launch(new String[]{"*/*"}));

        filesLauncher = registerForActivityResult(new OpenDocs(), uris -> {
            if (uris == null || uris.isEmpty()) return;
            for (Uri u : uris) grant(u);
            doImport(uris);
        });

        treeLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri == null) return;
            grant(uri);
            doTreeImport(uri);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    private void grant(Uri u) {
        try {
            getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) { }
    }

    private void load() {
        io.execute(() -> {
            List<File> files = Vault.files(dir);
            ui.post(() -> {
                if (isFinishing()) return;
                adapter.setItems(files);
                b.empty.setVisibility(files.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private boolean onMenu(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_info) {
            Ui.openInternal(this, new Intent(this, InfoActivity.class));
            return true;
        }
        if (id == R.id.action_import_tree) {
            treeLauncher.launch(null);
            return true;
        }
        if (id == R.id.action_export_all) {
            exportAll();
            return true;
        }
        if (id == R.id.action_zip_export) {
            Archive.export(this, vault, Collections.singletonList(dir));
            return true;
        }
        if (id == R.id.action_restore_all) {
            restoreAll();
            return true;
        }
        if (id == R.id.action_rename) {
            renameFolder();
            return true;
        }
        if (id == R.id.action_delete) {
            deleteFolder();
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------- файлы

    @Override
    public void onClick(File f, int position) {
        if (Vault.isMedia(f)) {
            Intent i = new Intent(this, ViewerActivity.class);
            i.putExtra(ViewerActivity.EXTRA_DIR, dir.getAbsolutePath());
            i.putExtra(ViewerActivity.EXTRA_POS, position);
            Ui.openInternal(this, i);
        } else {
            openExternally(f);
        }
    }

    @Override
    public void onLongClick(File f) {
        String[] items = {"Открыть", "Вернуть на место", "Экспортировать в память телефона", "Удалить"};
        Ui.list(this, Names.display(f), items, which -> {
            if (which == 0) {
                if (Vault.isMedia(f)) {
                    int pos = Vault.files(dir).indexOf(f);
                    onClick(f, Math.max(0, pos));
                } else {
                    openExternally(f);
                }
            } else if (which == 1) {
                restoreOne(f);
            } else if (which == 2) {
                exportOne(f);
            } else if (which == 3) {
                deleteOne(f);
            }
        });
    }

    private void openExternally(final File f) {
        busy = Ui.busy(this, "Расшифровываю…");
        io.execute(() -> {
            File plain;
            try {
                plain = vault.plain(f);
            } catch (Exception e) {
                ui.post(() -> {
                    dismissBusy();
                    Ui.result(this, "Ошибка", String.valueOf(e.getMessage()));
                });
                return;
            }
            ui.post(() -> {
                dismissBusy();
                OpenWith.open(this, plain);
            });
        });
    }

    // ---------------------------------------------------- возврат на место

    private void restoreOne(File f) {
        String orig = Origins.get(this, f);
        if (orig == null) {
            Ui.result(this, "Не знаю, откуда файл",
                    "Для этого файла не записан исходный путь — он попал в сейф не через импорт"
                            + " или был добавлен до обновления.\n\nМожно выбрать «Экспортировать в память телефона».");
            return;
        }
        Ui.confirm(this, "Вернуть на место?",
                Names.display(f) + "\n\nФайл уйдёт обратно в:\n" + orig + "\n\nИз сейфа он будет удалён.",
                "Вернуть", () -> doRestore(java.util.Collections.singletonList(f)));
    }

    private void restoreAll() {
        List<File> files = Vault.files(dir);
        if (files.isEmpty()) {
            Ui.toast(this, "Папка пуста");
            return;
        }
        int known = 0;
        for (File f : files) if (Origins.get(this, f) != null) known++;
        if (known == 0) {
            Ui.result(this, "Не знаю, откуда файлы",
                    "Ни для одного файла нет исходного пути — они попали в сейф не через импорт"
                            + " или были добавлены до обновления.\n\nМожно выбрать «Экспортировать всё».");
            return;
        }
        Ui.confirm(this, "Вернуть всё на место?",
                "Файлы уйдут по своим прежним местам, из сейфа они исчезнут.\n\nС известным путём: "
                        + known + " из " + files.size(),
                "Вернуть", () -> doRestore(files));
    }

    private void doRestore(List<File> files) {
        busy = Ui.busy(this, "Возвращаю файлы…");
        io.execute(() -> {
            Restore.Result r = Restore.run(this, files);
            ui.post(() -> {
                dismissBusy();
                load();
                if (r.fail > 0 && !Restore.hasAllFiles()) {
                    Ui.confirm(this, "Нужен доступ ко всем файлам",
                            r.summary() + "\n\nВключи «Доступ ко всем файлам» и повтори — тогда файл ляжет точно в свою папку.",
                            "Открыть настройки", () -> Restore.openAllFilesSettings(this));
                } else {
                    Ui.result(this, "Готово", r.summary());
                }
            });
        });
    }

    private void exportOne(File f) {
        busy = Ui.busy(this, "Экспортирую…");
        io.execute(() -> {
            try {
                vault.export(f);
                ui.post(() -> {
                    dismissBusy();
                    Ui.toast(this, "Файл скопирован в память телефона");
                });
            } catch (Exception e) {
                ui.post(() -> {
                    dismissBusy();
                    Ui.result(this, "Ошибка экспорта", String.valueOf(e.getMessage()));
                });
            }
        });
    }

    private void deleteOne(File f) {
        Ui.confirm(this, "Удалить файл?",
                Names.display(f) + "\n\nФайл будет стёрт из сейфа без возможности восстановления.",
                "Удалить", () -> {
                    if (!f.delete()) Ui.toast(this, "Не удалось удалить");
                    load();
                });
    }

    private void exportAll() {
        List<File> files = Vault.files(dir);
        if (files.isEmpty()) {
            Ui.toast(this, "Папка пуста");
            return;
        }
        busy = Ui.busy(this, "Экспортирую " + files.size() + " "
                + FolderAdapter.plural(files.size(), "файл", "файла", "файлов") + "…");
        io.execute(() -> {
            int ok = 0, fail = 0;
            for (File f : Vault.files(dir)) {
                try {
                    vault.export(f);
                    ok++;
                } catch (Exception e) {
                    fail++;
                }
            }
            final int okc = ok, failc = fail;
            ui.post(() -> {
                dismissBusy();
                Ui.result(this, "Экспорт",
                        "Скопировано: " + okc + (failc > 0 ? "\nОшибок: " + failc : "")
                                + "\n\nФото — Pictures/ZimVault, видео — Movies/ZimVault, документы — Download/ZimVault.");
            });
        });
    }

    // ------------------------------------------------------------- папка

    private void renameFolder() {
        Ui.input(this, "Переименовать папку", "Название", Names.display(dir), name -> {
            if (name == null || name.trim().isEmpty()) return;
            if (Names.existsIn(dir.getParentFile(), name, dir)) {
                Ui.toast(this, "Папка с таким именем уже есть");
                return;
            }
            if (Names.rename(dir, name)) {
                b.toolbar.setTitle(Names.display(dir));
            } else {
                Ui.toast(this, "Не удалось переименовать");
            }
        });
    }

    private void deleteFolder() {
        Ui.confirm(this, "Удалить папку?",
                Names.display(dir) + "\n\nВсе файлы внутри будут стёрты без возможности восстановления.",
                "Удалить", () -> {
                    Vault.deleteTree(dir);
                    finish();
                });
    }

    private void doImport(List<Uri> uris) {
        busy = Ui.busy(this, "Импортирую " + uris.size() + " "
                + FolderAdapter.plural(uris.size(), "файл", "файла", "файлов") + "…");
        io.execute(() -> {
            Vault.Result r = vault.importUris(uris, dir);
            ui.post(() -> {
                dismissBusy();
                load();
                Ui.result(this, "Импорт завершён", r.summary());
            });
        });
    }

    private void doTreeImport(Uri uri) {
        File dest = new File(dir, Vault.treeName(this, uri));
        if (!dest.exists()) dest.mkdirs();
        busy = Ui.busy(this, "Импортирую папку «" + Names.display(dest) + "»…");
        io.execute(() -> {
            Vault.Result r = vault.importTree(uri, dest);
            ui.post(() -> {
                dismissBusy();
                load();
                Ui.result(this, "Импорт завершён", r.summary());
            });
        });
    }

    private void dismissBusy() {
        try {
            if (busy != null && busy.isShowing()) busy.dismiss();
        } catch (Exception ignored) { }
        busy = null;
    }
}
