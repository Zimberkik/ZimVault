package com.zimsoft.zimvault;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Чтение архива в любом из двух форматов: наш ZIP (AES-256) и 7z.
 * Только чтение — собираем мы всегда ZIP, его понимают и телефон, и ПК.
 */
public class ArchiveReader implements Closeable {

    /** Один файл внутри архива. */
    public static final class Item {
        public final String name;
        public final long size;
        public final boolean dir;
        private final Object src;

        Item(String name, long size, boolean dir, Object src) {
            this.name = name;
            this.size = size;
            this.dir = dir;
            this.src = src;
        }
    }

    /** Нужен пароль или он не подошёл — вызывающий спросит его у человека. */
    public static class BadPasswordException extends IOException {
        BadPasswordException(String m) {
            super(m == null ? "Неверный пароль" : m);
        }
    }

    private final ParcelFileDescriptor pfd;
    private final ZipAes.Reader zip;
    private final SevenZFile seven;
    private final List<Item> items = new ArrayList<>();

    private ArchiveReader(ParcelFileDescriptor pfd, ZipAes.Reader zip, SevenZFile seven) {
        this.pfd = pfd;
        this.zip = zip;
        this.seven = seven;
    }

    /** Это 7z? Смотрим первые байты — расширению верить нельзя. */
    public static boolean is7z(Context c, Uri uri) {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) return false;
            byte[] b = new byte[6];
            int n = in.read(b);
            return n == 6 && SevenZFile.matches(b, 6);
        } catch (Exception e) {
            return false;
        }
    }

    public static ArchiveReader open(Context c, Uri uri, String password) throws IOException {
        ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r");
        if (pfd == null) throw new IOException("Не удалось открыть архив");

        FileChannel ch = new FileInputStream(pfd.getFileDescriptor()).getChannel();
        try {
            if (is7z(c, uri)) {
                SevenZFile sz;
                try {
                    sz = new SevenZFile(ch, password == null ? null : password.toCharArray());
                } catch (PasswordRequiredException e) {
                    closeQuietly(pfd);
                    throw new BadPasswordException("Архив запаролен");
                } catch (IOException e) {
                    // 7z узнаёт о неверном пароле на расшифровке оглавления
                    closeQuietly(pfd);
                    throw new BadPasswordException(e.getMessage());
                }

                ArchiveReader r = new ArchiveReader(pfd, null, sz);
                for (SevenZArchiveEntry e : sz.getEntries()) {
                    r.items.add(new Item(e.getName(), e.getSize(), e.isDirectory(), e));
                }
                return r;
            }

            ZipAes.Reader zr = new ZipAes.Reader(ch, password);
            if (zr.encrypted() && (password == null || password.isEmpty())) {
                throw new BadPasswordException("Архив запаролен");
            }
            ArchiveReader r = new ArchiveReader(pfd, zr, null);
            for (ZipAes.Entry e : zr.entries()) {
                r.items.add(new Item(e.name, e.size, e.isDir(), e));
            }
            return r;
        } catch (PasswordRequiredException e) {
            closeQuietly(pfd);
            throw new BadPasswordException("Архив запаролен");
        } catch (ZipAes.BadPasswordException e) {
            closeQuietly(pfd);
            throw new BadPasswordException(e.getMessage());
        } catch (IOException e) {
            closeQuietly(pfd);
            throw e;
        }
    }

    public List<Item> items() {
        return items;
    }

    /** Поток с содержимым файла (уже расшифрованным). */
    public InputStream open(Item item) throws IOException {
        if (zip != null) {
            try {
                return zip.open((ZipAes.Entry) item.src);
            } catch (ZipAes.BadPasswordException e) {
                throw new BadPasswordException(e.getMessage());
            }
        }

        final InputStream in;
        try {
            in = seven.getInputStream((SevenZArchiveEntry) item.src);
        } catch (IOException e) {
            throw translate(e);
        }
        // 7z с открытым оглавлением узнаёт о неверном пароле только на чтении
        return new FilterInputStream(in) {
            @Override
            public int read() throws IOException {
                try {
                    return super.read();
                } catch (IOException e) {
                    throw translate(e);
                }
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                try {
                    return super.read(b, off, len);
                } catch (IOException e) {
                    throw translate(e);
                }
            }
        };
    }

    /** Ошибки 7z при неверном пароле: «Invalid password», CRC и прочий крипто-мусор. */
    private static IOException translate(IOException e) {
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.US);
        if (m.contains("password") || m.contains("crc") || m.contains("crypto")
                || m.contains("padding") || m.contains("bad")) {
            return new BadPasswordException(e.getMessage());
        }
        return e;
    }

    @Override
    public void close() {
        try {
            if (seven != null) seven.close();
        } catch (Exception ignored) { }
        try {
            if (zip != null) zip.close();
        } catch (Exception ignored) { }
        closeQuietly(pfd);
    }

    private static void closeQuietly(ParcelFileDescriptor p) {
        try {
            if (p != null) p.close();
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------- удобства

    /** Открыть, прочитать оглавление, закрыть. */
    public static List<Item> list(Context c, Uri uri, String password) throws IOException {
        try (ArchiveReader r = open(c, uri, password)) {
            return new ArrayList<>(r.items());
        }
    }

    /** Достать один файл во временную папку — уже расшифрованным. */
    public static File extract(Context c, Uri uri, String password, String name) throws IOException {
        File cache = new File(c.getCacheDir(), "plain");
        if (!cache.exists() && !cache.mkdirs()) throw new IOException("Нет временной папки");

        try (ArchiveReader r = open(c, uri, password)) {
            Item target = null;
            for (Item i : r.items()) {
                if (!i.dir && i.name.equals(name)) {
                    target = i;
                    break;
                }
            }
            if (target == null) throw new IOException("Файла нет в архиве");

            String base = Vault.sanitize(name.substring(name.lastIndexOf('/') + 1));
            if (base.isEmpty()) base = "file";
            File out = new File(cache, "zip-" + Integer.toHexString(name.hashCode()) + "-" + base);
            File tmp = new File(cache, out.getName() + ".tmp");

            try (InputStream in = r.open(target); OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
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
    }
}
