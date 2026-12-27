package com.zimsoft.zimvault;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import androidx.core.content.FileProvider;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * Открыть файл «своим» приложением: pdf — MuPDF, md — Markor, офис — LibreOffice.
 * Если такого приложения нет — обычное системное «Открыть с помощью…».
 */
public class OpenWith {

    private static final Map<String, String[]> PREF = new HashMap<>();

    static {
        pref("com.artifex.mupdf.viewer.app", "pdf", "cbz", "xps", "djvu");
        pref("net.gsantner.markor", "md", "markdown");
        pref("org.documentfoundation.libreoffice",
                "doc", "docx", "odt", "rtf", "xls", "xlsx", "ods", "ppt", "pptx", "odp");
        pref("org.coolreader", "epub", "fb2", "mobi");
        pref("org.mozilla.firefox", "html", "htm", "mht");
        pref("com.cxinventor.file.explorer", "zip", "rar", "7z", "tar", "gz");
        pref("com.google.android.packageinstaller", "apk");
    }

    private static void pref(String pkg, String... exts) {
        for (String e : exts) PREF.put(e, new String[]{pkg});
    }

    /** Открыть файл: сначала пробуем приложение по умолчанию, потом спрашиваем. */
    public static void open(Activity a, File f) {
        Uri u;
        try {
            u = FileProvider.getUriForFile(a, a.getPackageName() + ".files", f);
        } catch (Exception e) {
            Ui.toast(a, "Нечем открыть этот файл");
            return;
        }

        Intent base = new Intent(Intent.ACTION_VIEW);
        base.setDataAndType(u, Vault.mime(f));
        base.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        PackageManager pm = a.getPackageManager();
        String[] pkgs = PREF.get(Vault.ext(f));
        if (pkgs != null) {
            for (String pkg : pkgs) {
                Intent direct = new Intent(base).setPackage(pkg);
                if (direct.resolveActivity(pm) != null) {
                    try {
                        a.startActivity(direct);
                        return;
                    } catch (Exception ignored) { }
                }
            }
        }

        try {
            a.startActivity(Intent.createChooser(base, "Открыть с помощью…"));
        } catch (Exception e) {
            Ui.toast(a, "Нечем открыть этот файл");
        }
    }
}
