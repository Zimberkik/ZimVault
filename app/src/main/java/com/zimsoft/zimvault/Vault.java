package com.zimsoft.zimvault;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import androidx.documentfile.provider.DocumentFile;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Всё, что связано с файлами сейфа.
 *
 * Сейф лежит в общей памяти (/storage/emulated/0/ZimVault), поэтому переживает
 * удаление приложения: поставил заново — файлы на месте. Содержимое каждого
 * файла зашифровано (см. {@link Crypto}).
 */
public class Vault {

    public static final String DIR = "ZimVault";

    private static final String MARK_ENC = ".enc";

    private final Context ctx;

    public Vault(Context c) {
        this.ctx = c.getApplicationContext();
    }

    /** Папка сейфа в общей памяти телефона. */
    public File root() {
        File f = new File(Environment.getExternalStorageDirectory(), DIR);
        if (!f.exists()) f.mkdirs();
        hideFromGallery(f);
        return f;
    }

    /**
     * .nomedia в корне сейфа: иначе MediaStore индексирует шифрованные файлы
     * как картинки/видео и любая галерея рисует вместо них битые превью.
     */
    private void hideFromGallery(File dir) {
        try {
            File nm = new File(dir, ".nomedia");
            if (nm.exists()) return;
            if (!nm.createNewFile()) return;
            MediaScannerConnection.scanFile(ctx, new String[]{nm.getAbsolutePath()}, null, null);
        } catch (Exception ignored) {
        }
    }

    /** Есть ли доступ к общей памяти (Android 11+ требует «Доступ ко всем файлам»). */
    public static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT < 30) return true;
        try {
            return Environment.isExternalStorageManager();
        } catch (Exception e) {
            return false;
        }
    }

    public List<File> folders() {
        File[] arr = root().listFiles(File::isDirectory);
        List<File> out = new ArrayList<>();
        if (arr != null) {
            out.addAll(Arrays.asList(arr));
            Names.sort(out);
        }
        return out;
    }

    /**
     * Создаёт папку с зашифрованным названием: на диске — случайный токен,
     * настоящее имя — в .name внутри (см. {@link Names}).
     */
    public File createFolder(String name) {
        return Names.create(root(), name);
    }

    public static List<File> files(File dir) {
        File[] arr = dir.listFiles(File::isFile);
        List<File> out = new ArrayList<>();
        if (arr != null) {
            for (File f : arr) {
                if (f.getName().startsWith(".")) continue;
                out.add(f);
            }
            Names.sortFiles(out);
        }
        return out;
    }

    public static int count(File dir) {
        int n = 0;
        File[] arr = dir.listFiles();
        if (arr == null) return 0;
        for (File f : arr) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) n += count(f);
            else n++;
        }
        return n;
    }

    public static long sizeOf(File dir) {
        long s = 0;
        File[] arr = dir.listFiles();
        if (arr != null) {
            for (File f : arr) {
                if (f.isFile()) s += f.length();
                else s += sizeOf(f);
            }
        }
        return s;
    }

    public static boolean deleteTree(File f) {
        if (f.isDirectory()) {
            File[] arr = f.listFiles();
            if (arr != null) {
                for (File x : arr) deleteTree(x);
            }
        }
        return f.delete();
    }

    public static String human(long b) {
        if (b < 1024) return b + " Б";
        double k = b / 1024.0;
        if (k < 1024) return String.format(Locale.US, "%.0f КБ", k);
        double m = k / 1024.0;
        if (m < 1024) return String.format(Locale.US, "%.1f МБ", m);
        return String.format(Locale.US, "%.2f ГБ", m / 1024.0);
    }

    public static String sanitize(String n) {
        if (n == null) return "";
        return n.replaceAll("[\\\\/:*?\"<>|\n\r\t]", "_").trim();
    }

    /** Расширение по настоящему имени: на диске у файлов только токены. */
    public static String ext(File f) {
        String n = Names.display(f);
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(i + 1).toLowerCase(Locale.US) : "";
    }

    public static String mime(File f) {
        String e = ext(f);
        // этих форматов MimeTypeMap может не знать — подсказываем сами
        if (e.equals("md") || e.equals("markdown")) return "text/markdown";
        if (e.equals("fb2")) return "application/fb2";
        if (e.equals("cbz")) return "application/vnd.comicbook+zip";
        if (e.equals("cbr")) return "application/vnd.comicbook-rar";
        String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        return m == null ? "application/octet-stream" : m;
    }

    public static boolean isImage(File f) {
        return mime(f).startsWith("image/");
    }

    public static boolean isVideo(File f) {
        return mime(f).startsWith("video/");
    }

    public static boolean isPdf(File f) {
        return "pdf".equals(ext(f));
    }

    public static boolean isMedia(File f) {
        return isImage(f) || isVideo(f);
    }

    public static boolean isAudio(File f) {
        return mime(f).startsWith("audio/");
    }

    // ------------------------------------------------- перенос старого сейфа

    /**
     * Раньше сейф лежал в приватной папке приложения и удалялся вместе с ним.
     * Теперь он в общей памяти — аккуратно перетаскиваем старые файлы.
     */
    public void migrateFromPrivate() {
        File old = new File(ctx.getFilesDir(), "vault");
        if (!old.isDirectory()) return;
        File target = root();
        File[] kids = old.listFiles();
        if (kids != null) {
            for (File k : kids) {
                File dest = new File(target, k.getName());
                if (dest.exists()) continue;
                copyTree(k, dest);
            }
        }
        deleteTree(old);
    }

    private static void copyTree(File src, File dst) {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) copyTree(k, new File(dst, k.getName()));
            }
            return;
        }
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- импорт

    public static class Result {
        public int copied = 0;
        public int failed = 0;
        public int originalsLeft = 0;
        public long bytes = 0;
        public final List<String> errors = new ArrayList<>();

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("Скопировано: ").append(copied);
            sb.append("\nРазмер: ").append(human(bytes));
            if (failed > 0) sb.append("\nОшибок: ").append(failed);
            if (originalsLeft > 0) {
                sb.append("\nНе удалось удалить оригиналов: ").append(originalsLeft);
                sb.append("\n\nЭти файлы остались в памяти телефона — удали их вручную.");
            }
            return sb.toString();
        }
    }

    public static String displayName(Context c, Uri uri) {
        String n = null;
        try (Cursor cur = c.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) n = cur.getString(0);
        } catch (Exception ignored) { }
        if (n == null || n.trim().isEmpty()) {
            String p = uri.getLastPathSegment();
            n = p == null ? "file" : p;
            int i = n.lastIndexOf('/');
            if (i >= 0) n = n.substring(i + 1);
        }
        return sanitize(n);
    }

    public static String treeName(Context c, Uri uri) {
        try {
            DocumentFile d = DocumentFile.fromTreeUri(c, uri);
            if (d != null && d.getName() != null && !d.getName().trim().isEmpty()) {
                return sanitize(d.getName());
            }
        } catch (Exception ignored) { }
        return "Импорт";
    }

    /** Готовит файл в сейфе с зашифрованным именем (см. {@link Names#uniqueFile}). */
    public static File uniqueFile(File dir, String name) {
        return Names.uniqueFile(dir, name);
    }

    /** Копирует содержимое в сейф сразу зашифрованным. */
    public boolean copyUri(Uri uri, File out) {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             OutputStream os = new FileOutputStream(out)) {
            if (in == null) return false;
            Crypto.encrypt(in, os);
            return true;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            return false;
        }
    }

    /** Удаление оригинала из общей памяти (Android 11+, scoped storage). */
    public boolean deleteOriginal(Uri uri) {
        try {
            if (DocumentsContract.deleteDocument(ctx.getContentResolver(), uri)) return true;
        } catch (Exception ignored) { }
        try {
            if (ctx.getContentResolver().delete(uri, null, null) > 0) return true;
        } catch (Exception ignored) { }
        return false;
    }

    public Result importUris(List<Uri> uris, File target) {
        Result r = new Result();
        if (!target.exists()) target.mkdirs();
        for (Uri u : uris) {
            String name = displayName(ctx, u);
            String orig = originalPath(ctx, u);
            File out = uniqueFile(target, name);
            if (copyUri(u, out)) {
                if (orig != null) Origins.put(ctx, out, orig);
                r.copied++;
                r.bytes += out.length();
                if (!deleteOriginal(u)) r.originalsLeft++;
            } else {
                r.failed++;
                r.errors.add(name);
            }
        }
        return r;
    }

    public Result importTree(Uri treeUri, File target) {
        Result r = new Result();
        DocumentFile root = DocumentFile.fromTreeUri(ctx, treeUri);
        if (root == null) {
            r.failed++;
            r.errors.add("папка недоступна");
            return r;
        }
        if (!target.exists()) target.mkdirs();
        walk(root, target, r);
        return r;
    }

    private void walk(DocumentFile dir, File outDir, Result r) {
        DocumentFile[] kids = dir.listFiles();
        if (kids == null) return;
        for (DocumentFile k : kids) {
            String name = sanitize(k.getName() == null ? "file" : k.getName());
            if (k.isDirectory()) {
                File sub = new File(outDir, name);
                if (!sub.exists()) sub.mkdirs();
                walk(k, sub, r);
                try {
                    DocumentFile[] left = k.listFiles();
                    if (left != null && left.length == 0) k.delete();
                } catch (Exception ignored) { }
            } else {
                String orig = originalPath(ctx, k.getUri());
                File out = uniqueFile(outDir, name);
                if (copyUri(k.getUri(), out)) {
                    if (orig != null) Origins.put(ctx, out, orig);
                    r.copied++;
                    r.bytes += out.length();
                    boolean deleted;
                    try {
                        deleted = k.delete();
                    } catch (Exception e) {
                        deleted = false;
                    }
                    if (!deleted) deleted = deleteOriginal(k.getUri());
                    if (!deleted) r.originalsLeft++;
                } else {
                    r.failed++;
                    r.errors.add(name);
                }
            }
        }
    }

    // ------------------------------------------------- исходное место файла

    /** Путь, где файл лежал до сейфа. null — если система не подсказала. */
    public static String originalPath(Context c, Uri uri) {
        try {
            if ("com.android.externalstorage.documents".equals(uri.getAuthority())) {
                String id = DocumentsContract.getDocumentId(uri);
                int i = id.indexOf(':');
                if (i > 0) {
                    String vol = id.substring(0, i);
                    String rel = id.substring(i + 1);
                    String base = "primary".equalsIgnoreCase(vol)
                            ? Environment.getExternalStorageDirectory().getAbsolutePath()
                            : "/storage/" + vol;
                    return base + "/" + rel;
                }
            }
        } catch (Exception ignored) { }

        try (Cursor cur = c.getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String rel = cur.getString(0);
                String name = cur.getString(1);
                if (rel != null && name != null) {
                    if (!rel.endsWith("/")) rel = rel + "/";
                    return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + rel + name;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Вернуть файл туда, откуда его забрали. Возвращает путь, где он оказался. */
    public String restoreTo(File f, String origPath) throws IOException {
        File target = new File(origPath);
        String name = target.getName();
        String mime = mime(f);

        // 1) через MediaStore — без особых разрешений для фото, видео, музыки и Download
        Uri collection = collectionFor(mime, origPath);
        String rel = relativeOf(origPath);
        if (collection != null && rel != null) {
            String placed = insertInto(collection, rel, name, mime, f);
            if (placed != null) return placed;
        }

        // 2) прямой доступ ко всем файлам
        if (hasAllFiles()) {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File out = uniqueFile(parent, name);
            try (InputStream in = new FileInputStream(f);
                 OutputStream os = new FileOutputStream(out)) {
                Crypto.decrypt(in, os);
            }
            scan(out);
            return out.getAbsolutePath();
        }

        throw new IOException("Нет доступа к папке:\n" + origPath);
    }

    public static boolean hasAllFiles() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    private Uri collectionFor(String mime, String origPath) {
        if (mime.startsWith("image/")) {
            return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        }
        if (mime.startsWith("video/")) {
            return MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        }
        if (mime.startsWith("audio/")) {
            return MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        }
        if (origPath.contains("/Download") || origPath.contains("/Downloads")) {
            return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        }
        return null;
    }

    /** "DCIM/Camera/" для /storage/emulated/0/DCIM/Camera/x.jpg; null — не основная память. */
    private String relativeOf(String abs) {
        String base = Environment.getExternalStorageDirectory().getAbsolutePath();
        if (!abs.startsWith(base + "/")) return null;
        String rel = abs.substring(base.length() + 1);
        int i = rel.lastIndexOf('/');
        return i > 0 ? rel.substring(0, i + 1) : "";
    }

    private String insertInto(Uri collection, String rel, String name, String mime, File f) {
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);

            Uri item = ctx.getContentResolver().insert(collection, cv);
            if (item == null) return null;

            try (InputStream in = new FileInputStream(f);
                 OutputStream os = ctx.getContentResolver().openOutputStream(item)) {
                if (os == null) throw new IOException("нет потока");
                Crypto.decrypt(in, os);
            }
            return rel.isEmpty() ? name : rel + name;
        } catch (Exception e) {
            return null;
        }
    }

    private void scan(File f) {
        try {
            MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()}, null, null);
        } catch (Exception ignored) { }
    }

    // --------------------------------------------------------------- экспорт

    /** Копирует расшифрованный файл в общую память и возвращает созданный Uri. */
    public Uri export(File f) throws IOException {
        String mime = mime(f);
        Uri collection;
        String rel;
        if (mime.startsWith("image/")) {
            collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            rel = Environment.DIRECTORY_PICTURES + "/ZimVault";
        } else if (mime.startsWith("video/")) {
            collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            rel = Environment.DIRECTORY_MOVIES + "/ZimVault";
        } else if (mime.startsWith("audio/")) {
            collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            rel = Environment.DIRECTORY_MUSIC + "/ZimVault";
        } else {
            collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            rel = Environment.DIRECTORY_DOWNLOADS + "/ZimVault";
        }

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, Names.display(f));
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);

        Uri item = ctx.getContentResolver().insert(collection, cv);
        if (item == null) throw new IOException("Нет доступа к " + rel);

        try (InputStream in = new FileInputStream(f);
             OutputStream os = ctx.getContentResolver().openOutputStream(item)) {
            if (os == null) throw new IOException("Нет доступа к " + rel);
            Crypto.decrypt(in, os);
        } catch (IOException e) {
            try {
                ctx.getContentResolver().delete(item, null, null);
            } catch (Exception ignored) { }
            throw e;
        }
        return item;
    }

    // ------------------------------------------------- расшифровка для просмотра

    /** Расшифрованная копия файла во временной папке приложения. */
    public File plain(File enc) throws IOException {
        File cache = new File(ctx.getCacheDir(), "plain");
        if (!cache.exists() && !cache.mkdirs()) throw new IOException("Нет временной папки");

        String key = Integer.toHexString(enc.getAbsolutePath().hashCode())
                + "-" + enc.length() + "-" + enc.lastModified();
        String ext = ext(enc);
        File out = new File(cache, key + (ext.isEmpty() ? "" : "." + ext));
        if (out.exists() && out.length() > 0) return out;

        File tmp = new File(cache, key + ".tmp");
        try (InputStream in = new FileInputStream(enc);
             OutputStream os = new FileOutputStream(tmp)) {
            Crypto.decrypt(in, os);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(out)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Не удалось сохранить временный файл");
        }
        return out;
    }

    /** Стираем все расшифрованные копии и превью. */
    public static void clearCache(Context c) {
        File cache = c.getApplicationContext().getCacheDir();
        try {
            deleteTree(new File(cache, "plain"));
        } catch (Exception ignored) { }
        try {
            deleteTree(new File(cache, "thumbs"));
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------- шифрование старых файлов

    public static boolean encryptionPending(File root) {
        return !new File(root, MARK_ENC).exists();
    }

    /** Зашифровать всё, что лежит в сейфе открытым текстом. */
    public void encryptAll() {
        File r = root();
        encryptDir(r);
        try {
            new File(r, MARK_ENC).createNewFile();
        } catch (Exception ignored) { }
    }

    private void encryptDir(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) {
                encryptDir(k);
                continue;
            }
            if (k.getName().startsWith(".")) continue;
            if (Crypto.isEncrypted(k)) continue;

            File tmp = new File(dir, k.getName() + ".zvtmp");
            try (InputStream in = new FileInputStream(k);
                 OutputStream out = new FileOutputStream(tmp)) {
                Crypto.encrypt(in, out);
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                continue;
            }

            File bak = new File(dir, k.getName() + ".zvbak");
            if (k.renameTo(bak)) {
                if (tmp.renameTo(k)) {
                    //noinspection ResultOfMethodCallIgnored
                    bak.delete();
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    bak.renameTo(k);
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            } else {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    // ------------------------------------------- архив для ПК (AES-256)

    /** С этого размера нужен ZIP64 — там размер должен быть известен заранее. */
    private static final long BIG_FILE = 3_900_000_000L;

    /**
     * Собирает папки в ZIP, внутри — открытые файлы. С паролем архив
     * шифруется по стандарту WinZip AES-256: его открывают 7-Zip и WinRAR.
     * Без пароля — обычный ZIP, который читает кто угодно.
     */
    public String exportZip(List<File> dirs, String password) throws IOException {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(new Date());
        String name = "ZimVault-" + stamp + (password == null ? "" : "-AES256") + ".zip";

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ZimVault");

        Uri item = ctx.getContentResolver().insert(
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
        if (item == null) throw new IOException("Не удалось создать архив в Download");

        try (OutputStream raw = ctx.getContentResolver().openOutputStream(item)) {
            if (raw == null) throw new IOException("Нет доступа к Download");
            ZipAes.Writer w = new ZipAes.Writer(raw, password);
            for (File dir : dirs) {
                if (dir != null && dir.isDirectory()) zipTree(dir, Names.display(dir) + "/", w);
            }
            w.finish();
        } catch (IOException e) {
            try {
                ctx.getContentResolver().delete(item, null, null);
            } catch (Exception ignored) { }
            throw e;
        }
        return name;
    }

    private void zipTree(File dir, String prefix, ZipAes.Writer w) throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

        for (File k : kids) {
            if (k.getName().startsWith(".")) continue;
            if (k.isDirectory()) {
                zipTree(k, prefix + Names.display(k) + "/", w);
                continue;
            }
            try (InputStream in = Crypto.decryptStream(new FileInputStream(k))) {
                if (k.length() > BIG_FILE) {
                    w.addExact(prefix + Names.display(k), in, Crypto.plainSize(k), k.lastModified());
                } else {
                    w.add(prefix + Names.display(k), in, k.length(), k.lastModified());
                }
            }
        }
    }

    /** Распаковывает архив (ZIP или 7z) в папку сейфа, шифруя каждый файл на входе. */
    public Result importArchive(Uri uri, File target, String password) throws IOException {
        Result r = new Result();
        if (!target.exists()) target.mkdirs();

        try (ArchiveReader ar = ArchiveReader.open(ctx, uri, password)) {
            for (ArchiveReader.Item e : ar.items()) {
                if (e.dir) continue;

                String path = cleanPath(e.name);
                if (path.isEmpty()) continue;
                String low = path.toLowerCase(Locale.US);
                if (low.startsWith("__macosx/") || low.endsWith(".ds_store")
                        || low.endsWith("thumbs.db") || low.endsWith("desktop.ini")) {
                    continue;
                }

                int slash = path.lastIndexOf('/');
                File dir = target;
                if (slash > 0) {
                    for (String part : path.substring(0, slash).split("/")) {
                        dir = subFolder(dir, part);
                    }
                }

                File out = uniqueFile(dir, path.substring(slash + 1));
                boolean ok = false;
                try (InputStream in = ar.open(e); OutputStream os = new FileOutputStream(out)) {
                    Crypto.encrypt(in, os);
                    ok = true;
                } catch (ArchiveReader.BadPasswordException ex) {
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                    throw ex;
                } catch (Exception ex) {
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                    r.failed++;
                    r.errors.add(path + " — " + ex.getMessage());
                }
                if (ok) {
                    r.copied++;
                    r.bytes += out.length();
                }
            }
        }
        return r;
    }

    /** Подпапка с таким названием: ищем по настоящему имени, иначе создаём зашифрованную. */
    private static File subFolder(File parent, String name) {
        File[] kids = parent.listFiles(File::isDirectory);
        if (kids != null) {
            for (File k : kids) {
                if (Names.display(k).equalsIgnoreCase(name)) return k;
            }
        }
        return Names.create(parent, name);
    }

    /** Путь из архива в безопасном виде: без .., без пустых кусков и мусора. */
    private static String cleanPath(String name) {
        if (name == null) return "";
        String s = name.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);

        StringBuilder sb = new StringBuilder();
        for (String part : s.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) continue;
            String safe = sanitize(part);
            if (safe.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(safe);
        }
        return sb.toString();
    }
}
