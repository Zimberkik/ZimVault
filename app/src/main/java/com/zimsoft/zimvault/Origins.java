package com.zimsoft.zimvault;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Помнит, откуда файл забрали в сейф, чтобы потом вернуть его ровно туда же.
 * Список лежит в самой папке сейфа (.origins), поэтому переживает переустановку.
 */
public class Origins {

    private static final String FILE = ".origins";

    private static Map<String, String> cache;

    private static File fileFor(Context c) {
        return new File(new Vault(c).root(), FILE);
    }

    private static String key(Context c, File vaultFile) {
        String root = new Vault(c).root().getAbsolutePath() + "/";
        String p = vaultFile.getAbsolutePath();
        return p.startsWith(root) ? p.substring(root.length()) : p;
    }

    private static synchronized Map<String, String> load(Context c) {
        if (cache != null) return cache;
        Map<String, String> m = new LinkedHashMap<>();
        File f = fileFor(c);
        if (f.exists()) {
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int i = line.indexOf('\t');
                    if (i > 0) m.put(line.substring(0, i), line.substring(i + 1));
                }
            } catch (Exception ignored) { }
        }
        cache = m;
        return m;
    }

    private static synchronized void save(Context c, Map<String, String> m) {
        try (Writer w = new OutputStreamWriter(
                new FileOutputStream(fileFor(c)), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> e : m.entrySet()) {
                w.write(e.getKey());
                w.write('\t');
                w.write(e.getValue());
                w.write('\n');
            }
        } catch (Exception ignored) { }
    }

    public static void put(Context c, File vaultFile, String origPath) {
        Map<String, String> m = load(c);
        m.put(key(c, vaultFile), origPath);
        save(c, m);
    }

    public static String get(Context c, File vaultFile) {
        return load(c).get(key(c, vaultFile));
    }

    public static void remove(Context c, File vaultFile) {
        Map<String, String> m = load(c);
        if (m.remove(key(c, vaultFile)) != null) save(c, m);
    }
}
