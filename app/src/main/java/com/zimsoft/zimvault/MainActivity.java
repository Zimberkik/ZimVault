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
import androidx.recyclerview.widget.LinearLayoutManager;

import com.zimsoft.zimvault.databinding.ActivityMainBinding;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends BaseActivity implements FolderAdapter.Listener {

    private ActivityMainBinding b;
    private Vault vault;
    private FolderAdapter adapter;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<Uri> treeLauncher;
    private ActivityResultLauncher<String[]> filesLauncher;
    private ActivityResultLauncher<String[]> zipLauncher;
    private ActivityResultLauncher<String[]> zipViewLauncher;

    /** Куда класть следующую порцию импорта. */
    private File target;
    private Dialog busy;
    private boolean askedAccess;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        b = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        vault = new Vault(this);
        if (Vault.hasAccess(this)) Prefs.get(this).mirrorTo(vault.root());
        adapter = new FolderAdapter(this);
        b.list.setLayoutManager(new LinearLayoutManager(this));
        b.list.setAdapter(adapter);

        b.toolbar.inflateMenu(R.menu.menu_main);
        b.toolbar.setOnMenuItemClickListener(this::onMenu);
        MenuItem bio = b.toolbar.getMenu().findItem(R.id.action_bio);
        if (bio != null) bio.setChecked(Prefs.get(this).biometric());

        b.fab.setOnClickListener(v -> newFolderDialog(null));
        b.btnImportTree.setOnClickListener(v -> pickTree(null));
        b.btnAddFiles.setOnClickListener(v -> chooseTargetThenFiles());
        b.btnZipExport.setOnClickListener(v -> zipExport());
        b.btnZipImport.setOnClickListener(v -> zipImport());

        filesLauncher = registerForActivityResult(new OpenDocs(), uris -> {
            File dest = target;
            target = null;
            if (uris == null || uris.isEmpty() || dest == null) return;
            for (Uri u : uris) grant(u);
            doImport(uris, dest);
        });

        treeLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            File dest = target;
            target = null;
            if (uri == null) return;
            grant(uri);
            doTreeImport(uri, dest != null ? dest : vault.createFolder(Vault.treeName(this, uri)));
        });

        zipLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri == null) return;
            grant(uri);
            Archive.importArchive(this, vault, uri, this::refresh);
        });

        zipViewLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri == null) return;
            grant(uri);
            Archive.view(this, vault, uri);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (!Vault.hasAccess(this) && !askedAccess) {
            askedAccess = true;
            Ui.confirm(this, "Нужен доступ ко всем файлам",
                    "Сейф лежит в памяти телефона, чтобы файлы пережили удаление приложения. "
                            + "Разреши «Доступ ко всем файлам» — и папки появятся.",
                    "Открыть настройки", () -> Restore.openAllFilesSettings(this));
        }
    }

    private void grant(Uri u) {
        try {
            getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) { }
    }

    private void refresh() {
        io.execute(() -> {
            List<FolderAdapter.Row> rows = new ArrayList<>();
            for (File f : vault.folders()) {
                rows.add(new FolderAdapter.Row(f, Vault.count(f), Vault.sizeOf(f)));
            }
            ui.post(() -> {
                if (isFinishing()) return;
                adapter.setRows(rows);
                b.empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private boolean onMenu(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_info) {
            Ui.openInternal(this, new Intent(this, InfoActivity.class));
            return true;
        }
        if (id == R.id.action_pin) {
            changePin();
            return true;
        }
        if (id == R.id.action_bio) {
            boolean on = !Prefs.get(this).biometric();
            Prefs.get(this).setBiometric(on);
            item.setChecked(on);
            Ui.toast(this, on ? "Вход по отпечатку включён" : "Вход по отпечатку выключен");
            return true;
        }
        if (id == R.id.action_zip_export) {
            zipExport();
            return true;
        }
        if (id == R.id.action_zip_import) {
            zipImport();
            return true;
        }
        if (id == R.id.action_zip_view) {
            zipView();
            return true;
        }
        return false;
    }

    // ------------------------------------------------- действия из меню

    private void zipExport() {
        Archive.export(this, vault, new ArrayList<>(vault.folders()));
    }

    private void zipImport() {
        zipLauncher.launch(new String[]{"*/*"});
    }

    private void zipView() {
        zipViewLauncher.launch(new String[]{"*/*"});
    }

    private void changePin() {
        Ui.openInternal(this, new Intent(this, LockActivity.class).putExtra("change", true));
    }

    private void toggleBio() {
        boolean on = !Prefs.get(this).biometric();
        Prefs.get(this).setBiometric(on);
        MenuItem bio = b.toolbar.getMenu().findItem(R.id.action_bio);
        if (bio != null) bio.setChecked(on);
        Ui.toast(this, on ? "Вход по отпечатку включён" : "Вход по отпечатку выключен");
    }

    // ------------------------------------------------------------- папки

    private void newFolderDialog(Runnable after) {
        Ui.input(this, "Новая папка", "Название папки", null, name -> {
            File f = vault.createFolder(name);
            refresh();
            if (after != null) {
                target = f;
                after.run();
            }
        });
    }

    private void chooseTargetThenFiles() {
        List<File> folders = vault.folders();
        if (folders.isEmpty()) {
            newFolderDialog(this::launchFiles);
            return;
        }
        List<String> names = new ArrayList<>();
        for (File f : folders) names.add(Names.display(f));
        names.add("＋ Новая папка…");

        Ui.list(this, "Куда добавить файлы?", names.toArray(new String[0]), which -> {
            if (which == names.size() - 1) {
                newFolderDialog(this::launchFiles);
                return;
            }
            target = folders.get(which);
            launchFiles();
        });
    }

    private void launchFiles() {
        filesLauncher.launch(new String[]{"*/*"});
    }

    private void pickTree(File dest) {
        target = dest;
        treeLauncher.launch(null);
    }

    @Override
    public void onClick(File folder) {
        Intent i = new Intent(this, FolderActivity.class);
        i.putExtra(FolderActivity.EXTRA_DIR, folder.getAbsolutePath());
        Ui.openInternal(this, i);
    }

    @Override
    public void onLongClick(File folder) {
        String[] items = {"Переименовать", "Экспортировать всё в память телефона", "Удалить папку"};
        Ui.list(this, Names.display(folder), items, which -> {
            if (which == 0) rename(folder);
            else if (which == 1) exportAll(folder);
            else if (which == 2) deleteFolder(folder);
        });
    }

    private void rename(File folder) {
        Ui.input(this, "Переименовать папку", "Название", Names.display(folder), name -> {
            if (name == null || name.trim().isEmpty()) return;
            if (Names.existsIn(folder.getParentFile(), name, folder)) {
                Ui.toast(this, "Папка с таким именем уже есть");
                return;
            }
            if (Names.rename(folder, name)) refresh();
            else Ui.toast(this, "Не удалось переименовать");
        });
    }

    private void deleteFolder(File folder) {
        Ui.confirm(this, "Удалить папку?",
                Names.display(folder) + "\n\nВсе файлы внутри будут стёрты без возможности восстановления.",
                "Удалить", () -> {
                    Vault.deleteTree(folder);
                    refresh();
                });
    }

    private void exportAll(File dir) {
        busy = Ui.busy(this, "Экспортирую «" + Names.display(dir) + "»…");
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
                        "Скопировано: " + okc
                                + (failc > 0 ? "\nОшибок: " + failc : "")
                                + "\n\nФото — Pictures/ZimVault, видео — Movies/ZimVault, документы — Download/ZimVault.");
            });
        });
    }

    // ------------------------------------------------------------ импорт

    private void doImport(List<Uri> uris, File dest) {
        busy = Ui.busy(this, "Импортирую " + uris.size() + " "
                + FolderAdapter.plural(uris.size(), "файл", "файла", "файлов") + "…");
        io.execute(() -> {
            Vault.Result r = vault.importUris(uris, dest);
            ui.post(() -> {
                dismissBusy();
                refresh();
                Ui.result(this, "Импорт завершён", r.summary() + "\n\nПапка: " + Names.display(dest));
            });
        });
    }

    private void doTreeImport(Uri uri, File dest) {
        busy = Ui.busy(this, "Импортирую папку «" + Names.display(dest) + "»…");
        io.execute(() -> {
            Vault.Result r = vault.importTree(uri, dest);
            ui.post(() -> {
                dismissBusy();
                refresh();
                Ui.result(this, "Импорт завершён", r.summary() + "\n\nПапка: " + Names.display(dest));
            });
        });
    }

    private void dismissBusy() {
        try {
            if (busy != null && busy.isShowing()) busy.dismiss();
        } catch (Exception ignored) { }
        busy = null;
    }

    // -------------------------------------------------------------- прочее
}
