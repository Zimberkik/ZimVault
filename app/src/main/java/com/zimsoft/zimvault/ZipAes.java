package com.zimsoft.zimvault;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * ZIP с паролем по стандарту WinZip AES (AE-2) — тот самый, который понимают
 * 7-Zip, WinRAR и Total Commander.
 *
 * Файлы внутри лежат в чистом виде, шифруется каждый из них AES-256 в режиме CTR,
 * ключ выводится из пароля через PBKDF2-HMAC-SHA1 (1000 итераций), целостность
 * держит HMAC-SHA1 (10 байт в конце записи). В extra-поле ZIP (0x9901) прописано,
 * что это AES, — по нему архиваторы и узнают, что делать.
 *
 * Читает также: обычные ZIP, ZIP с AES и старые ZIP с ZipCrypto (только на чтение).
 *
 * Класс намеренно без единой android-зависимости: его можно собрать и прогнать
 * на ПК обычным javac — так и проверяется совместимость с 7-Zip.
 */
public class ZipAes {

    // ------------------------------------------------------------ константы

    private static final int SIG_LOCAL = 0x04034b50;
    private static final int SIG_CENTRAL = 0x02014b50;
    private static final int SIG_EOCD = 0x06054b50;
    private static final int SIG_EOCD64 = 0x06064b50;
    private static final int SIG_LOC64 = 0x07064b50;
    private static final int SIG_DESC = 0x08074b50;

    private static final int METHOD_STORE = 0;
    private static final int METHOD_DEFLATE = 8;
    private static final int METHOD_AES = 99;

    private static final int EXTRA_AES = 0x9901;
    private static final int EXTRA_ZIP64 = 0x0001;

    private static final int FLAG_ENCRYPTED = 0x0001;
    private static final int FLAG_DESCRIPTOR = 0x0008;
    private static final int FLAG_UTF8 = 0x0800;

    /** AES-256 в терминах WinZip. */
    private static final int STRENGTH_AES256 = 3;

    /** 32 байта ключ шифрования + 32 байта ключ HMAC + 2 байта проверка пароля. */
    private static final int KEY_LEN = 66;
    private static final int PBKDF2_ITER = 1000;
    private static final int SALT_LEN = 16;
    private static final int MAC_LEN = 10;

    private static final long MAX32 = 0xFFFFFFF0L;

    /** Эти форматы уже сжаты — гонять их через deflate только время терять. */
    private static final String[] STORED_EXT = {
            "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "tif", "tiff",
            "mp4", "mkv", "mov", "avi", "3gp", "webm", "m4v", "mpg", "mpeg", "ts",
            "mp3", "m4a", "aac", "ogg", "opus", "flac", "amr", "wav",
            "zip", "rar", "7z", "gz", "xz", "bz2", "apk", "jar", "epub",
            "docx", "xlsx", "pptx", "pdf", "odt", "ods"
    };

    /** Неверный пароль — отдельным типом, чтобы UI показал понятное сообщение. */
    public static class BadPasswordException extends IOException {
        public BadPasswordException(String m) {
            super(m);
        }
    }

    private ZipAes() { }

    // =====================================================================
    //                              ЗАПИСЬ
    // =====================================================================

    /** Описание уже добавленной записи — нужно для центрального каталога. */
    private static final class Rec {
        String name;
        int method;
        int flags;
        int version;
        int time;
        int date;
        long crc;
        long compSize;
        long size;
        long offset;
        boolean aes;
    }

    /**
     * Пишет ZIP потоком. Пароль null или пустой — обычный архив без шифрования.
     * Размеры пишутся в data descriptor (флаг 0x0008), поэтому не нужно знать
     * длину файла заранее и не нужны временные файлы.
     */
    public static class Writer implements Closeable {

        private final CountingOutputStream cnt;
        private final String password;
        private final SecureRandom rnd = new SecureRandom();
        private final List<Rec> recs = new ArrayList<>();
        private boolean finished;

        public Writer(OutputStream out, String password) {
            this.cnt = new CountingOutputStream(out);
            this.password = (password == null || password.isEmpty()) ? null : password;
        }

        public void add(String name, InputStream plain, long sizeHint) throws IOException {
            add(name, plain, sizeHint, System.currentTimeMillis(), false);
        }

        public void add(String name, InputStream plain, long sizeHint, long mtime) throws IOException {
            add(name, plain, sizeHint, mtime, false);
        }

        /**
         * Запись с известным точным размером: размеры пишутся сразу в заголовок,
         * без data descriptor. Так корректно получается ZIP64 для файлов больше
         * 4 ГБ — с дескриптором такие записи ломаются. Сжатия в этом режиме нет
         * (большими бывают видео, им сжатие не помогает).
         */
        public void addExact(String name, InputStream plain, long size, long mtime) throws IOException {
            add(name, plain, size, mtime, true);
        }

        private void add(String name, InputStream plain, long sizeHint, long mtime, boolean exact)
                throws IOException {
            if (finished) throw new IOException("Архив уже закрыт");

            String n = name.replace('\\', '/');
            while (n.startsWith("/")) n = n.substring(1);
            if (n.isEmpty()) throw new IOException("Пустое имя в архиве");
            byte[] nb = n.getBytes(StandardCharsets.UTF_8);

            boolean aes = password != null;
            if (exact && !aes) throw new IOException("Точный режим только с паролем");

            boolean zip64 = sizeHint > MAX32;
            boolean deflate = !exact && compressible(n);
            int method = deflate ? METHOD_DEFLATE : METHOD_STORE;

            long knownComp = exact ? sizeHint + SALT_LEN + 2 + MAC_LEN : 0;

            boolean desc = !exact;
            int flags = FLAG_UTF8;
            if (desc) flags |= FLAG_DESCRIPTOR;
            if (aes) flags |= FLAG_ENCRYPTED;
            int version = zip64 ? 45 : (aes ? 51 : 20);

            byte[] extra = localExtra(aes ? method : -1, zip64, sizeHint, knownComp);
            int[] dt = dosTime(mtime);
            long offset = cnt.count;

            // --- локальный заголовок
            writeInt(SIG_LOCAL);
            writeShort(version);
            writeShort(flags);
            writeShort(aes ? METHOD_AES : method);
            writeShort(dt[0]);
            writeShort(dt[1]);
            writeInt(0);                       // CRC: у AE-2 всегда 0
            if (exact) {
                writeInt(zip64 ? -1 : (int) knownComp);
                writeInt(zip64 ? -1 : (int) sizeHint);
            } else {
                writeInt(zip64 ? -1 : 0);      // размеры узнаем позже
                writeInt(zip64 ? -1 : 0);
            }
            writeShort(nb.length);
            writeShort(extra.length);
            cnt.write(nb);
            cnt.write(extra);

            // --- данные
            long dataStart = cnt.count;
            CRC32 crc = new CRC32();
            Mac mac = null;
            Ctr ctr = null;

            if (aes) {
                byte[] salt = new byte[SALT_LEN];
                rnd.nextBytes(salt);
                byte[] km = pbkdf2(password, salt, PBKDF2_ITER, KEY_LEN);
                cnt.write(salt);
                cnt.write(km, 64, 2);          // проверка пароля
                ctr = new Ctr(new SecretKeySpec(km, 0, 32, "AES"));
                mac = hmac(km);
            }

            OutputStream sink = aes ? new EncOut(cnt, ctr, mac) : cnt;
            long plainLen = 0;
            byte[] buf = new byte[64 * 1024];

            if (deflate) {
                Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
                DeflaterOutputStream d = new DeflaterOutputStream(sink, def, 64 * 1024);
                try {
                    int k;
                    while ((k = plain.read(buf)) > 0) {
                        crc.update(buf, 0, k);
                        d.write(buf, 0, k);
                        plainLen += k;
                    }
                    d.finish();
                } finally {
                    def.end();
                }
            } else {
                int k;
                while ((k = plain.read(buf)) > 0) {
                    crc.update(buf, 0, k);
                    sink.write(buf, 0, k);
                    plainLen += k;
                }
            }

            if (aes) {
                byte[] m = mac.doFinal();
                cnt.write(m, 0, MAC_LEN);
            }
            cnt.flush();

            if (exact && plainLen != sizeHint) {
                throw new IOException("Размер файла не совпал с заявленным");
            }

            long compSize = cnt.count - dataStart;

            // --- data descriptor (только в потоковом режиме)
            if (desc) {
                writeInt(SIG_DESC);
                writeInt(aes ? 0 : (int) crc.getValue());
                if (zip64) {
                    writeLong(compSize);
                    writeLong(plainLen);
                } else {
                    writeInt((int) compSize);
                    writeInt((int) plainLen);
                }
            }

            Rec r = new Rec();
            r.name = n;
            r.method = method;
            r.flags = flags;
            r.version = version;
            r.time = dt[0];
            r.date = dt[1];
            r.crc = aes ? 0 : crc.getValue();
            r.compSize = compSize;
            r.size = plainLen;
            r.offset = offset;
            r.aes = aes;
            recs.add(r);
        }

        /** Дописывает центральный каталог и хвост. Обязательно вызвать. */
        public void finish() throws IOException {
            if (finished) return;
            finished = true;

            long cdStart = cnt.count;
            for (Rec r : recs) {
                boolean z64 = r.compSize > MAX32 || r.size > MAX32 || r.offset > MAX32;
                byte[] extra = centralExtra(r.aes ? r.method : -1, z64, r.size, r.compSize, r.offset);
                byte[] nb = r.name.getBytes(StandardCharsets.UTF_8);

                writeInt(SIG_CENTRAL);
                writeShort(r.version);                 // version made by
                writeShort(z64 ? 45 : r.version);      // version needed
                writeShort(r.flags);
                writeShort(r.aes ? METHOD_AES : r.method);
                writeShort(r.time);
                writeShort(r.date);
                writeInt((int) r.crc);
                writeInt(z64 ? -1 : (int) r.compSize);
                writeInt(z64 ? -1 : (int) r.size);
                writeShort(nb.length);
                writeShort(extra.length);
                writeShort(0);
                writeShort(0);
                writeShort(0);
                writeInt(0);
                writeInt(z64 ? -1 : (int) r.offset);
                cnt.write(nb);
                cnt.write(extra);
            }
            long cdSize = cnt.count - cdStart;

            boolean z64 = recs.size() > 0xFFFF || cdStart > MAX32 || cdSize > MAX32;
            if (z64) {
                long at = cnt.count;
                writeInt(SIG_EOCD64);
                writeLong(44);
                writeShort(45);
                writeShort(45);
                writeInt(0);
                writeInt(0);
                writeLong(recs.size());
                writeLong(recs.size());
                writeLong(cdSize);
                writeLong(cdStart);

                writeInt(SIG_LOC64);
                writeInt(0);
                writeLong(at);
                writeInt(1);
            }

            writeInt(SIG_EOCD);
            writeShort(0);
            writeShort(0);
            writeShort(z64 ? -1 : recs.size());
            writeShort(z64 ? -1 : recs.size());
            writeInt(z64 ? -1 : (int) cdSize);
            writeInt(z64 ? -1 : (int) cdStart);
            writeShort(0);
            cnt.flush();
        }

        @Override
        public void close() throws IOException {
            finish();
            cnt.out.close();
        }

        private void writeShort(int v) throws IOException {
            ZipAes.writeShort(cnt, v);
        }

        private void writeInt(int v) throws IOException {
            ZipAes.writeInt(cnt, v);
        }

        private void writeLong(long v) throws IOException {
            ZipAes.writeLong(cnt, v);
        }

        private byte[] aesExtra(int aesMethod) {
            ByteArrayOutputStream ex = new ByteArrayOutputStream();
            ex.write(EXTRA_AES & 0xFF);
            ex.write((EXTRA_AES >>> 8) & 0xFF);
            ex.write(7);
            ex.write(0);
            ex.write(2);                       // версия AE-2
            ex.write(0);
            ex.write('A');
            ex.write('E');
            ex.write(STRENGTH_AES256);
            ex.write(aesMethod & 0xFF);
            ex.write((aesMethod >>> 8) & 0xFF);
            return ex.toByteArray();
        }

        /** Extra локального заголовка: AES и ZIP64 (размеры без сжатия). */
        private byte[] localExtra(int aesMethod, boolean zip64, long unc, long comp) throws IOException {
            ByteArrayOutputStream ex = new ByteArrayOutputStream();
            if (aesMethod >= 0) {
                byte[] a = aesExtra(aesMethod);
                ex.write(a, 0, a.length);
            }
            if (zip64) {
                ex.write(EXTRA_ZIP64 & 0xFF);
                ex.write((EXTRA_ZIP64 >>> 8) & 0xFF);
                ex.write(16);
                ex.write(0);
                ZipAes.writeLong(ex, unc);
                ZipAes.writeLong(ex, comp);
            }
            return ex.toByteArray();
        }

        /** Extra центрального каталога: AES и ZIP64 (размеры + смещение). */
        private byte[] centralExtra(int aesMethod, boolean zip64, long unc, long comp, long off) throws IOException {
            ByteArrayOutputStream ex = new ByteArrayOutputStream();
            if (aesMethod >= 0) {
                byte[] a = aesExtra(aesMethod);
                ex.write(a, 0, a.length);
            }
            if (zip64) {
                ex.write(EXTRA_ZIP64 & 0xFF);
                ex.write((EXTRA_ZIP64 >>> 8) & 0xFF);
                ex.write(24);
                ex.write(0);
                ZipAes.writeLong(ex, unc);
                ZipAes.writeLong(ex, comp);
                ZipAes.writeLong(ex, off);
            }
            return ex.toByteArray();
        }
    }

    // =====================================================================
    //                              ЧТЕНИЕ
    // =====================================================================

    /** Запись архива. */
    public static class Entry {
        public String name;
        public long size;          // размер после распаковки
        public long compSize;      // размер данных в архиве
        public long offset;        // где начинается локальный заголовок
        public int method;         // настоящий метод (0 или 8)
        public int flags;
        public int version;
        public int time;
        public int date;
        public long crc;
        public boolean aes;
        public boolean zipCrypto;
        public int aesStrength;

        public boolean isDir() {
            return name != null && name.endsWith("/");
        }
    }

    /**
     * Читает архив через произвольный доступ: подойдёт и файл, и канал
     * из открытого дескриптора (так архив можно читать прямо из Downloads,
     * не копируя его в кэш).
     */
    public static class Reader implements Closeable {

        private final SeekableByteChannel ch;
        private final String password;
        private final List<Entry> entries = new ArrayList<>();
        private boolean encrypted;

        public Reader(SeekableByteChannel ch, String password) throws IOException {
            this.ch = ch;
            this.password = (password == null || password.isEmpty()) ? null : password;
            readCentral();
        }

        public List<Entry> entries() {
            return entries;
        }

        public boolean encrypted() {
            return encrypted;
        }

        /** Поток с содержимым записи: уже расшифрованный и распакованный. */
        public InputStream open(Entry e) throws IOException {
            byte[] hdr = new byte[30];
            readAt(e.offset, hdr, 0, 30);
            if (u32(hdr, 0) != SIG_LOCAL) throw new IOException("Архив повреждён: нет заголовка записи");
            int nl = u16(hdr, 26);
            int xl = u16(hdr, 28);
            long dataStart = e.offset + 30 + nl + xl;
            long comp = e.compSize;

            InputStream raw;

            if (e.aes) {
                if (password == null) throw new BadPasswordException("Архив запаролен");
                if (comp < SALT_LEN + 2 + MAC_LEN) throw new IOException("Архив повреждён");

                byte[] sv = new byte[SALT_LEN + 2];
                readAt(dataStart, sv, 0, sv.length);
                byte[] salt = Arrays.copyOfRange(sv, 0, SALT_LEN);
                byte[] km = pbkdf2(password, salt, PBKDF2_ITER, KEY_LEN);
                if (km[64] != sv[16] || km[65] != sv[17]) {
                    throw new BadPasswordException("Неверный пароль");
                }

                long len = comp - SALT_LEN - 2 - MAC_LEN;
                byte[] macBuf = new byte[MAC_LEN];
                readAt(dataStart + SALT_LEN + 2 + len, macBuf, 0, MAC_LEN);

                Ctr ctr = new Ctr(new SecretKeySpec(km, 0, 32, "AES"));
                Mac mac = hmac(km);
                raw = new AesIn(ch, dataStart + SALT_LEN + 2, len, ctr, mac, macBuf);

            } else if (e.zipCrypto) {
                if (password == null) throw new BadPasswordException("Архив запаролен");
                int check = (e.flags & FLAG_DESCRIPTOR) != 0 ? (e.time >>> 8) & 0xFF : (int) ((e.crc >>> 24) & 0xFF);
                raw = new ZipCryptoIn(ch, dataStart, comp, password, check);
            } else {
                raw = new RangeIn(ch, dataStart, comp);
            }

            if (e.method == METHOD_DEFLATE) {
                return new InflaterInputStream(raw, new Inflater(true), 64 * 1024);
            }
            return raw;
        }

        @Override
        public void close() throws IOException {
            ch.close();
        }

        // ------------------------------------------------------- каталог

        private void readCentral() throws IOException {
            long size = ch.size();
            if (size < 22) throw new IOException("Это не ZIP-архив");

            int tailLen = (int) Math.min(size, 66_000);
            byte[] tail = new byte[tailLen];
            readAt(size - tailLen, tail, 0, tailLen);

            int pos = -1;
            for (int i = tailLen - 22; i >= 0; i--) {
                if (u32(tail, i) == SIG_EOCD) {
                    pos = i;
                    break;
                }
            }
            if (pos < 0) throw new IOException("Это не ZIP-архив");

            long eocdAbs = size - tailLen + pos;
            int count = u16(tail, pos + 10);
            long cdSize = u32(tail, pos + 12);
            long cdOff = u32(tail, pos + 16);

            if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOff == 0xFFFFFFFFL) {
                byte[] loc = new byte[20];
                if (eocdAbs >= 20) {
                    readAt(eocdAbs - 20, loc, 0, 20);
                    if (u32(loc, 0) == SIG_LOC64) {
                        long at = u64(loc, 8);
                        byte[] r = new byte[56];
                        readAt(at, r, 0, 56);
                        if (u32(r, 0) == SIG_EOCD64) {
                            count = (int) u64(r, 32);
                            cdSize = u64(r, 40);
                            cdOff = u64(r, 48);
                        }
                    }
                }
            }

            if (cdOff < 0 || cdSize < 0 || cdOff + cdSize > size) {
                throw new IOException("Архив повреждён");
            }

            byte[] cd = new byte[(int) cdSize];
            readAt(cdOff, cd, 0, (int) cdSize);

            int p = 0;
            for (int i = 0; i < count && p + 46 <= cd.length; i++) {
                if (u32(cd, p) != SIG_CENTRAL) break;

                Entry e = new Entry();
                e.version = u16(cd, p + 6);
                e.flags = u16(cd, p + 8);
                int method = u16(cd, p + 10);
                e.time = u16(cd, p + 12);
                e.date = u16(cd, p + 14);
                e.crc = u32(cd, p + 16);
                long comp = u32(cd, p + 20);
                long unc = u32(cd, p + 24);
                int nl = u16(cd, p + 28);
                int xl = u16(cd, p + 30);
                int cl = u16(cd, p + 32);
                long off = u32(cd, p + 42);

                int base = p + 46;
                if (base + nl + xl > cd.length) break;
                e.name = decodeName(cd, base, nl, (e.flags & FLAG_UTF8) != 0);

                int x = base + nl;
                int xEnd = x + xl;
                int aesMethod = -1;
                while (x + 4 <= xEnd) {
                    int id = u16(cd, x);
                    int len = u16(cd, x + 2);
                    int d = x + 4;
                    if (d + len > xEnd) break;

                    if (id == EXTRA_AES && len >= 7) {
                        e.aes = true;
                        e.aesStrength = cd[d + 4] & 0xFF;
                        aesMethod = u16(cd, d + 5);
                    } else if (id == EXTRA_ZIP64) {
                        int q = d;
                        if (unc == 0xFFFFFFFFL && q + 8 <= d + len) {
                            unc = u64(cd, q);
                            q += 8;
                        }
                        if (comp == 0xFFFFFFFFL && q + 8 <= d + len) {
                            comp = u64(cd, q);
                            q += 8;
                        }
                        if (off == 0xFFFFFFFFL && q + 8 <= d + len) {
                            off = u64(cd, q);
                        }
                    }
                    x = d + len;
                }

                if (e.aes) e.method = aesMethod < 0 ? METHOD_STORE : aesMethod;
                else e.method = method;

                if ((e.flags & FLAG_ENCRYPTED) != 0) {
                    encrypted = true;
                    if (!e.aes) e.zipCrypto = true;
                }

                e.compSize = comp;
                e.size = unc;
                e.offset = off;
                entries.add(e);

                p = base + nl + xl + cl;
            }

            if (entries.isEmpty()) throw new IOException("Архив пуст");
        }

        private void readAt(long pos, byte[] b, int off, int len) throws IOException {
            ch.position(pos);
            ByteBuffer bb = ByteBuffer.wrap(b, off, len);
            while (bb.hasRemaining()) {
                int n = ch.read(bb);
                if (n < 0) throw new IOException("Архив обрезан");
            }
        }
    }

    // =====================================================================
    //                        ПОТОКИ И ШИФРОВАНИЕ
    // =====================================================================

    /** AES-CTR с 128-битным счётчиком little-endian, стартует с 1. */
    static final class Ctr {
        private final Cipher ecb;
        private final byte[] counter = new byte[16];
        private final byte[] ks = new byte[16];
        private int pos = 16;

        Ctr(SecretKeySpec key) throws IOException {
            try {
                ecb = Cipher.getInstance("AES/ECB/NoPadding");
                ecb.init(Cipher.ENCRYPT_MODE, key);
            } catch (Exception e) {
                throw new IOException(e);
            }
            counter[0] = 1;
        }

        void xor(byte[] b, int off, int len) throws IOException {
            try {
                for (int i = 0; i < len; i++) {
                    if (pos == 16) {
                        ecb.update(counter, 0, 16, ks, 0);
                        inc();
                        pos = 0;
                    }
                    b[off + i] ^= ks[pos++];
                }
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        private void inc() {
            for (int i = 0; i < 8; i++) {
                counter[i]++;
                if (counter[i] != 0) break;
            }
        }
    }

    /** Шифрует на ходу и считает HMAC по шифртексту. */
    private static final class EncOut extends OutputStream {
        private final OutputStream out;
        private final Ctr ctr;
        private final Mac mac;

        EncOut(OutputStream out, Ctr ctr, Mac mac) {
            this.out = out;
            this.ctr = ctr;
            this.mac = mac;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            byte[] tmp = new byte[len];
            System.arraycopy(b, off, tmp, 0, len);
            ctr.xor(tmp, 0, len);
            mac.update(tmp);
            out.write(tmp, 0, len);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }
    }

    /** Расшифровывает на ходу и проверяет HMAC в конце. */
    private static final class AesIn extends InputStream {
        private final SeekableByteChannel ch;
        private final Ctr ctr;
        private final Mac mac;
        private final byte[] expected;
        private long left;
        private boolean checked;

        AesIn(SeekableByteChannel ch, long start, long len, Ctr ctr, Mac mac, byte[] expected)
                throws IOException {
            this.ch = ch;
            this.ctr = ctr;
            this.mac = mac;
            this.expected = expected;
            this.left = len;
            ch.position(start);
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n <= 0 ? -1 : (b[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
                verify();
                return -1;
            }
            int want = (int) Math.min(len, left);
            ByteBuffer bb = ByteBuffer.wrap(b, off, want);
            int n = ch.read(bb);
            while (n == 0) n = ch.read(bb);
            if (n < 0) throw new IOException("Архив обрезан");

            // HMAC считается по шифртексту — обновляем до расшифровки
            mac.update(b, off, n);
            ctr.xor(b, off, n);
            left -= n;
            if (left <= 0) verify();
            return n;
        }

        private void verify() throws IOException {
            if (checked) return;
            checked = true;
            byte[] m = mac.doFinal();
            for (int i = 0; i < MAC_LEN; i++) {
                if (m[i] != expected[i]) {
                    throw new IOException("Архив повреждён: не сходится контрольная сумма");
                }
            }
        }
    }

    /** Обычный (незашифрованный) кусок канала. */
    private static final class RangeIn extends InputStream {
        private final SeekableByteChannel ch;
        private long left;

        RangeIn(SeekableByteChannel ch, long start, long len) throws IOException {
            this.ch = ch;
            this.left = len;
            ch.position(start);
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n <= 0 ? -1 : (b[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int want = (int) Math.min(len, left);
            ByteBuffer bb = ByteBuffer.wrap(b, off, want);
            int n = ch.read(bb);
            while (n == 0) n = ch.read(bb);
            if (n < 0) return -1;
            left -= n;
            return n;
        }

        @Override
        public int available() {
            return (int) Math.min(left, Integer.MAX_VALUE);
        }
    }

    /** Старое шифрование ZIP (ZipCrypto) — только чтение. */
    private static final class ZipCryptoIn extends InputStream {
        private final SeekableByteChannel ch;
        private long left;
        private int k0 = 0x12345678;
        private int k1 = 0x23456789;
        private int k2 = 0x34567890;

        ZipCryptoIn(SeekableByteChannel ch, long start, long len, String password, int check)
                throws IOException {
            this.ch = ch;
            ch.position(start);

            byte[] pw = password.getBytes(StandardCharsets.UTF_8);
            for (byte b : pw) updateKeys(b & 0xFF);

            byte[] h = new byte[12];
            ByteBuffer bb = ByteBuffer.wrap(h);
            while (bb.hasRemaining()) {
                int n = ch.read(bb);
                if (n < 0) throw new IOException("Архив обрезан");
            }
            for (int i = 0; i < 12; i++) h[i] = (byte) step(h[i] & 0xFF);

            if ((h[11] & 0xFF) != check) throw new BadPasswordException("Неверный пароль");
            this.left = len - 12;
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n <= 0 ? -1 : (b[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int want = (int) Math.min(len, left);
            ByteBuffer bb = ByteBuffer.wrap(b, off, want);
            int n = ch.read(bb);
            while (n == 0) n = ch.read(bb);
            if (n < 0) return -1;
            for (int i = 0; i < n; i++) b[off + i] = (byte) step(b[off + i] & 0xFF);
            left -= n;
            return n;
        }

        private int step(int c) {
            int p = (c ^ decryptByte()) & 0xFF;
            updateKeys(p);
            return p;
        }

        private int decryptByte() {
            int t = (k2 | 2) & 0xFFFF;
            return ((t * (t ^ 1)) >>> 8) & 0xFF;
        }

        private void updateKeys(int b) {
            k0 = crc32(k0, b);
            k1 = (k1 + (k0 & 0xFF)) * 134775813 + 1;
            k2 = crc32(k2, (k1 >>> 24) & 0xFF);
        }

        private static int crc32(int crc, int b) {
            return (crc >>> 8) ^ CRC_TABLE[(crc ^ b) & 0xFF];
        }
    }

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i;
            for (int k = 0; k < 8; k++) {
                c = (c & 1) != 0 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1;
            }
            CRC_TABLE[i] = c;
        }
    }

    // =====================================================================
    //                          МЕЛОЧИ И ХЕЛПЕРЫ
    // =====================================================================

    /** PBKDF2-HMAC-SHA1 по спецификации: пароль в UTF-8, соль как есть. */
    static byte[] pbkdf2(String password, byte[] salt, int iterations, int len) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));

            byte[] out = new byte[len];
            int done = 0;
            int block = 1;
            while (done < len) {
                mac.update(salt);
                mac.update(new byte[]{
                        (byte) (block >>> 24), (byte) (block >>> 16),
                        (byte) (block >>> 8), (byte) block
                });
                byte[] u = mac.doFinal();
                byte[] t = u.clone();
                for (int i = 1; i < iterations; i++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < t.length; j++) t[j] ^= u[j];
                }
                int n = Math.min(t.length, len - done);
                System.arraycopy(t, 0, out, done, n);
                done += n;
                block++;
            }
            return out;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static Mac hmac(byte[] key) throws IOException {
        try {
            Mac m = Mac.getInstance("HmacSHA1");
            m.init(new SecretKeySpec(key, 32, 32, "HmacSHA1"));
            return m;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static boolean compressible(String name) {
        int i = name.lastIndexOf('.');
        if (i < 0) return true;
        String e = name.substring(i + 1).toLowerCase(Locale.US);
        for (String s : STORED_EXT) {
            if (s.equals(e)) return false;
        }
        return true;
    }

    private static int[] dosTime(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        int time = (c.get(Calendar.HOUR_OF_DAY) << 11)
                | (c.get(Calendar.MINUTE) << 5)
                | (c.get(Calendar.SECOND) / 2);
        int date = ((c.get(Calendar.YEAR) - 1980) << 9)
                | ((c.get(Calendar.MONTH) + 1) << 5)
                | c.get(Calendar.DAY_OF_MONTH);
        return new int[]{time, date};
    }

    private static String decodeName(byte[] b, int off, int len, boolean utf8) {
        if (utf8) return new String(b, off, len, StandardCharsets.UTF_8);

        // Флаг UTF-8 не выставлен: сначала пробуем UTF-8 как есть,
        // иначе сравниваем CP866 (OEM, так пишет 7-Zip) и CP1251 (ANSI).
        String u = tryUtf8(b, off, len);
        if (u != null) return u;

        String oem = new String(b, off, len, Charset.forName("CP866"));
        String ansi = new String(b, off, len, Charset.forName("CP1251"));
        return score(ansi) > score(oem) ? ansi : oem;
    }

    private static String tryUtf8(byte[] b, int off, int len) {
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(b, off, len)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Насколько строка похожа на нормальное имя файла. */
    private static int score(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch >= 'а' && ch <= 'я') || (ch >= 'А' && ch <= 'Я') || ch == 'ё' || ch == 'Ё') n += 3;
            else if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) n += 3;
            else if (ch >= '0' && ch <= '9') n += 3;
            else if (ch == ' ' || ch == '.' || ch == '-' || ch == '_' || ch == '(' || ch == ')'
                    || ch == '/' || ch == '[' || ch == ']') n += 2;
            else if (ch < 128) n += 1;
        }
        return n;
    }

    private static int u16(byte[] b, int i) {
        return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int i) {
        return (b[i] & 0xFFL)
                | ((b[i + 1] & 0xFFL) << 8)
                | ((b[i + 2] & 0xFFL) << 16)
                | ((b[i + 3] & 0xFFL) << 24);
    }

    private static long u64(byte[] b, int i) {
        return u32(b, i) | (u32(b, i + 4) << 32);
    }

    private static void writeShort(OutputStream o, int v) throws IOException {
        o.write(v & 0xFF);
        o.write((v >>> 8) & 0xFF);
    }

    private static void writeInt(OutputStream o, int v) throws IOException {
        o.write(v & 0xFF);
        o.write((v >>> 8) & 0xFF);
        o.write((v >>> 16) & 0xFF);
        o.write((v >>> 24) & 0xFF);
    }

    private static void writeLong(OutputStream o, long v) throws IOException {
        writeInt(o, (int) (v & 0xFFFFFFFFL));
        writeInt(o, (int) ((v >>> 32) & 0xFFFFFFFFL));
    }

    /** Счётчик записанных байт — из него берутся смещения в архиве. */
    static final class CountingOutputStream extends OutputStream {
        final OutputStream out;
        long count;

        CountingOutputStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }
    }
}
