package com.zimsoft.zimvault;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.core.content.FileProvider;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Архивы: собрать ZIP с паролем и прочитать чужой (ZIP или 7z).
 * Окна и фон общие, чтобы не дублировать это в каждом экране.
 */
public class Archive {

    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final Handler ui = new Handler(Looper.getMainLooper());

    // ------------------------------------------------------------- экспорт

    /**
     * Собрать архив из переданных папок. Архив всегда шифруется паролем
     * приложения — отдельно вводить ничего не нужно.
     */
    public static void export(Activity a, Vault v, List<File> dirs) {
        if (dirs == null || dirs.isEmpty()) {
            Ui.toast(a, "Сейф пуст — нечего собирать");
            return;
        }
        String pw = Crypto.pass();
        if (pw != null && !pw.isEmpty()) {
            run(a, v, dirs, pw);
            return;
        }
        // сейф открыт отпечатком, а пароля в памяти нет — спросим один раз
        Sheet.secret(a, "Пароль сейфа",
                "Архив шифруется паролем приложения — введи его.",
                "Пароль", p -> run(a, v, dirs, p));
    }

    private static void run(Activity a, Vault v, List<File> dirs, String pw) {
        final Dialog busy = Ui.busy(a, "Собираю архив…");
        io.execute(() -> {
            String name;
            try {
                name = v.exportZip(dirs, pw);
            } catch (Exception e) {
                ui.post(() -> {
                    close(busy);
                    if (dead(a)) return;
                    Ui.result(a, "Не получилось", String.valueOf(e.getMessage()));
                });
                return;
            }
            ui.post(() -> {
                close(busy);
                if (dead(a)) return;
                Ui.result(a, "Архив готов",
                        "Файл лежит в Download/ZimVault:\n" + name + "\n\n"
                                + "Зашифрован AES-256 тем же паролем, что и сейф. "
                                + "На ПК: правой кнопкой → 7-Zip → «Извлечь», введи пароль приложения.");
            });
        });
    }

    // -------------------------------------------------------------- импорт

    /** Распаковать архив (ZIP или 7z) в новую папку сейфа. */
    public static void importArchive(Activity a, Vault v, Uri uri, Runnable after) {
        runImport(a, v, uri, Crypto.pass(), true, after);
    }

    private static void runImport(Activity a, Vault v, Uri uri, String pw,
                                  boolean silent, Runnable after) {
        String base = Vault.displayName(a, uri);
        String low = base.toLowerCase(Locale.US);
        if (low.endsWith(".zip")) base = base.substring(0, base.length() - 4);
        else if (low.endsWith(".7z")) base = base.substring(0, base.length() - 3);
        if (base.trim().isEmpty()) base = "Архив";

        final File dest = v.createFolder(base);
        final Dialog busy = Ui.busy(a, "Распаковываю «" + Names.display(dest) + "»…");

        io.execute(() -> {
            try {
                Vault.Result r = v.importArchive(uri, dest, pw);
                ui.post(() -> {
                    close(busy);
                    if (dead(a)) return;
                    if (after != null) after.run();

                    if (r.copied == 0) {
                        StringBuilder sb = new StringBuilder("В архиве нечего распаковать.");
                        for (String e : r.errors) sb.append('\n').append(e);
                        Ui.result(a, "Пусто", sb.toString());
                        return;
                    }
                    Ui.result(a, "Архив распакован",
                            "Файлов: " + r.copied
                                    + "\nРазмер: " + Vault.human(r.bytes)
                                    + (r.failed > 0 ? "\nОшибок: " + r.failed : "")
                                    + "\n\nПапка в сейфе: " + Names.display(dest));
                });
            } catch (ArchiveReader.BadPasswordException e) {
                ui.post(() -> {
                    close(busy);
                    if (dead(a)) return;
                    dropIfEmpty(dest);
                    if (silent) {
                        Sheet.secret(a, "Пароль архива",
                                "Архив запаролен. Введи пароль, которым он создан.",
                                "Пароль", p -> runImport(a, v, uri, p, false, after));
                        return;
                    }
                    Ui.result(a, "Неверный пароль",
                            "Архив не открылся. Проверь пароль и попробуй снова.");
                });
            } catch (Exception e) {
                ui.post(() -> {
                    close(busy);
                    if (dead(a)) return;
                    Ui.result(a, "Ошибка", String.valueOf(e.getMessage()));
                });
            }
        });
    }

    private static void dropIfEmpty(File dest) {
        try {
            String[] kids = dest.list();
            if (dest.isDirectory() && (kids == null || kids.length == 0)) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------ просмотр

    /** Открыть архив «на посмотреть»: сетка с превью, как папка на ПК. */
    public static void view(Activity a, Vault v, Uri uri) {
        viewTry(a, v, uri, Crypto.pass(), true);
    }

    private static void viewTry(Activity a, Vault v, Uri uri, String pw, boolean silent) {
        final Dialog busy = Ui.busy(a, "Читаю архив…");
        io.execute(() -> {
            try {
                ArchiveReader.list(a, uri, pw);
            } catch (ArchiveReader.BadPasswordException e) {
                ui.post(() -> {
                    close(busy);
                    if (dead(a)) return;
                    if (silent) {
                        Sheet.secret(a, "Пароль архива",
                                "Архив запаролен. Введи пароль, чтобы посмотреть, что внутри.",
                                "Пароль", p -> viewTry(a, v, uri, p, false));
                    } else {
                        Ui.result(a, "Неверный пароль",
                                "Архив не открылся. Проверь пароль и попробуй снова.");
                    }
                });
                return;
            } catch (Exception e) {
                ui.post(() -> {
                    close(busy);
                    if (dead(a)) return;
                    Ui.result(a, "Это не архив",
                            "Файл не похож ни на ZIP, ни на 7z.\n\n" + e.getMessage());
                });
                return;
            }
            ui.post(() -> {
                close(busy);
                if (dead(a)) return;
                Intent i = new Intent(a, ArchiveActivity.class);
                i.putExtra(ArchiveActivity.EXTRA_URI, uri.toString());
                i.putExtra(ArchiveActivity.EXTRA_PW, pw);
                i.putExtra(ArchiveActivity.EXTRA_NAME, Vault.displayName(a, uri));
                a.startActivity(i);
            });
        });
    }

    // -------------------------------------------------------------- мелочи

    private static void close(Dialog d) {
        try {
            if (d != null && d.isShowing()) d.dismiss();
        } catch (Exception ignored) { }
    }

    private static boolean dead(Activity a) {
        return a == null || a.isFinishing() || a.isDestroyed();
    }
}
