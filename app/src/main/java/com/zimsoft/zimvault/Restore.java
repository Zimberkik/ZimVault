package com.zimsoft.zimvault;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.util.List;

/** Возврат файлов из сейфа туда, откуда их забрали. */
public class Restore {

    public static class Result {
        public int ok;
        public int fail;
        public int noPath;
        public String error;

        public String summary() {
            StringBuilder sb = new StringBuilder("Возвращено: " + ok);
            if (noPath > 0) sb.append("\nБез исходного пути: ").append(noPath);
            if (fail > 0) sb.append("\nОшибок: ").append(fail);
            if (error != null) sb.append("\n\n").append(error);
            return sb.toString();
        }
    }

    public static Result run(Context c, List<File> files) {
        Vault vault = new Vault(c);
        Result r = new Result();
        for (File f : files) {
            String orig = Origins.get(c, f);
            if (orig == null) {
                r.noPath++;
                continue;
            }
            try {
                vault.restoreTo(f, orig);
                if (f.delete()) Origins.remove(c, f);
                r.ok++;
            } catch (Exception e) {
                r.fail++;
                r.error = String.valueOf(e.getMessage());
            }
        }
        return r;
    }

    public static boolean hasAllFiles() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    public static void openAllFilesSettings(Context c) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception ignored) { }
    }
}
