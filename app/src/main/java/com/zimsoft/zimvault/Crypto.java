package com.zimsoft.zimvault;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM для файлов сейфа.
 *
 * Ключ сейфа (DEK) случайный, лежит в папке сейфа в двух обёртках:
 * .zimkey      — зашифрован ключом из пароля (PBKDF2), поэтому сейф читается
 *                и после переустановки приложения;
 * .zimkey.bio  — зашифрован ключом Android Keystore, чтобы работал отпечаток
 *                (после переустановки пропадает, остаётся пароль).
 *
 * Файлы шифруются кусками по 256 КБ: [ZV1][8 байт nonce][len][ciphertext]...
 */
public class Crypto {

    private static final String KEY_FILE = ".zimkey";
    private static final String BIO_FILE = ".zimkey.bio";
    private static final String KS_ALIAS = "zimvault-dek";

    private static final String PIN_MAGIC = "ZVK1";
    private static final String BIO_MAGIC = "ZVB1";
    private static final byte[] FILE_MAGIC = {'Z', 'V', '1'};

    private static final int ITER = 120_000;
    static final int CHUNK = 256 * 1024;
    private static final int TAG_BITS = 128;

    private static volatile SecretKey dek;

    /** Пароль сейфа в памяти: им же шифруются архивы для ПК. */
    private static volatile String pass;

    // ------------------------------------------------------------- состояние

    /** Пароль сейфа, если он известен в этой сессии (иначе null). */
    public static String pass() {
        return pass;
    }

    public static boolean ready() {
        return dek != null;
    }

    public static void lock() {
        dek = null;
        pass = null;
    }

    public static boolean hasKey(File vault) {
        return new File(vault, KEY_FILE).exists();
    }

    /** Первый запуск: создаём ключ сейфа и оборачиваем его паролем. */
    public static void setup(File vault, String pin) throws Exception {
        if (hasKey(vault)) {
            unlockWithPin(vault, pin);
            return;
        }
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        dek = new SecretKeySpec(raw, "AES");
        pass = pin;
        wrapWithPin(vault, pin);
        wrapWithKeystore(vault);
    }

    public static void unlockWithPin(File vault, String pin) throws Exception {
        byte[] all = readAll(new File(vault, KEY_FILE));
        if (all.length < 4 + 16 + 12 + 16) throw new IOException("Файл ключа повреждён");
        if (!PIN_MAGIC.equals(new String(all, 0, 4, StandardCharsets.UTF_8))) {
            throw new IOException("Файл ключа повреждён");
        }
        byte[] salt = Arrays.copyOfRange(all, 4, 20);
        byte[] iv = Arrays.copyOfRange(all, 20, 32);
        byte[] ct = Arrays.copyOfRange(all, 32, all.length);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, kek(pin, salt), new GCMParameterSpec(TAG_BITS, iv));
        dek = new SecretKeySpec(c.doFinal(ct), "AES");
        pass = pin;
    }

    /** Пароль сменился — переворачиваем обёртку ключа, файлы не трогаем. */
    public static void changePin(File vault, String pin) throws Exception {
        if (dek == null) throw new IOException("Сейф заблокирован");
        pass = pin;
        wrapWithPin(vault, pin);
        wrapWithKeystore(vault);
    }

    /**
     * Обновляем «отпечатковую» обёртку ключа. Нужно после переустановки:
     * ключ Android Keystore тогда новый, а старая обёртка уже не расшифруется.
     */
    public static void refreshBio(File vault) {
        if (dek == null) return;
        if (pass == null) pass = readPassFromBio(new File(vault, BIO_FILE));
        wrapWithKeystore(vault);
    }

    public static boolean unlockWithKeystore(File vault) {
        try {
            File f = new File(vault, BIO_FILE);
            if (!f.exists()) return false;
            byte[] all = readAll(f);
            if (all.length < 64) return false;
            byte[] iv = Arrays.copyOfRange(all, 4, 16);
            byte[] ct = Arrays.copyOfRange(all, 16, 64);   // ровно ключ сейфа + тег

            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(TAG_BITS, iv));
            dek = new SecretKeySpec(c.doFinal(ct), "AES");
            pass = readPassFromBio(f);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Второй блок в .zimkey.bio — сам пароль сейфа, чтобы после входа
     * по отпечатку архивы тоже шифровались «паролем приложения».
     */
    private static String readPassFromBio(File f) {
        try {
            byte[] all = readAll(f);
            if (all.length < 64 + 12 + 16) return null;
            int off = 64;                    // magic 4 + iv 12 + ct(dek) 32 + tag 16
            byte[] iv = Arrays.copyOfRange(all, off, off + 12);
            byte[] ct = Arrays.copyOfRange(all, off + 12, all.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(TAG_BITS, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- обёртки

    private static void wrapWithPin(File vault, String pin) throws Exception {
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(salt);
        new SecureRandom().nextBytes(iv);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, kek(pin, salt), new GCMParameterSpec(TAG_BITS, iv));
        byte[] ct = c.doFinal(dek.getEncoded());

        try (OutputStream os = new FileOutputStream(new File(vault, KEY_FILE))) {
            os.write(PIN_MAGIC.getBytes(StandardCharsets.UTF_8));
            os.write(salt);
            os.write(iv);
            os.write(ct);
        }
    }

    private static void wrapWithKeystore(File vault) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, keystoreKey());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(dek.getEncoded());

            try (OutputStream os = new FileOutputStream(new File(vault, BIO_FILE))) {
                os.write(BIO_MAGIC.getBytes(StandardCharsets.UTF_8));
                os.write(iv);
                os.write(ct);

                // второй блок — сам пароль, чтобы работал экспорт после отпечатка
                String p = pass;
                if (p != null && !p.isEmpty()) {
                    Cipher c2 = Cipher.getInstance("AES/GCM/NoPadding");
                    c2.init(Cipher.ENCRYPT_MODE, keystoreKey());
                    byte[] iv2 = c2.getIV();
                    byte[] ct2 = c2.doFinal(p.getBytes(StandardCharsets.UTF_8));
                    os.write(iv2);
                    os.write(ct2);
                }
            }
        } catch (Exception ignored) { }
    }

    private static SecretKey kek(String pin, byte[] salt) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, ITER, 256);
        return new SecretKeySpec(f.generateSecret(spec).getEncoded(), "AES");
    }

    private static SecretKey keystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KS_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(KS_ALIAS, null)).getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(KS_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    // --------------------------------------------------------- имена папок

    private static final String NAME_MAGIC = "ZVN1";

    /**
     * Настоящее название папки в зашифрованном виде: [ZVN1][iv 12][ct+tag].
     * Ключ тот же, что у файлов (DEK), поэтому имя не прочитать без пароля сейфа.
     */
    public static byte[] sealName(String name) throws IOException {
        SecretKey k = dek;
        if (k == null) throw new IOException("Сейф заблокирован");
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, k);
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(name.getBytes(StandardCharsets.UTF_8));

            byte[] out = new byte[4 + iv.length + ct.length];
            System.arraycopy(NAME_MAGIC.getBytes(StandardCharsets.UTF_8), 0, out, 0, 4);
            System.arraycopy(iv, 0, out, 4, iv.length);
            System.arraycopy(ct, 0, out, 4 + iv.length, ct.length);
            return out;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    public static String openName(byte[] blob) throws IOException {
        SecretKey k = dek;
        if (k == null) throw new IOException("Сейф заблокирован");
        if (blob == null || blob.length < 4 + 12 + 16) throw new IOException("Имя повреждено");
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, Arrays.copyOfRange(blob, 4, 16)));
            byte[] pt = c.doFinal(Arrays.copyOfRange(blob, 16, blob.length));
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    // ------------------------------------------------------------- файлы

    public static void encrypt(InputStream in, OutputStream out) throws IOException {
        SecretKey k = dek;
        if (k == null) throw new IOException("Сейф заблокирован");

        try {
            byte[] nonce = new byte[8];
            new SecureRandom().nextBytes(nonce);
            out.write(FILE_MAGIC);
            out.write(nonce);

            byte[] buf = new byte[CHUNK];
            int idx = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                byte[] ct = seal(k, nonce, idx, buf, n);
                writeInt(out, ct.length);
                out.write(ct);
                idx++;
            }
            out.flush();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    public static void decrypt(InputStream in, OutputStream out) throws IOException {
        try (InputStream din = decryptStream(in)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = din.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    /**
     * Расшифровка потоком: отдаёт открытые данные кусками, не собирая файл
     * целиком ни в памяти, ни во временной папке. Нужна для экспорта в архив.
     */
    public static InputStream decryptStream(InputStream in) throws IOException {
        SecretKey k = dek;
        if (k == null) throw new IOException("Сейф заблокирован");

        byte[] head = readN(in, 11);
        if (head[0] != FILE_MAGIC[0] || head[1] != FILE_MAGIC[1] || head[2] != FILE_MAGIC[2]) {
            throw new IOException("Файл не зашифрован");
        }
        return new ChunkIn(in, k, Arrays.copyOfRange(head, 3, 11));
    }

    /** Размер открытых данных, не расшифровывая их (для ZIP64 и отчётов). */
    public static long plainSize(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] head = new byte[3];
            if (readSome(in, head) < 3) return 0;
            if (head[0] != FILE_MAGIC[0] || head[1] != FILE_MAGIC[1] || head[2] != FILE_MAGIC[2]) {
                return f.length();
            }
            readN(in, 8);
            long total = 0;
            byte[] lb = new byte[4];
            while (true) {
                int r = readSome(in, lb);
                if (r == 0) break;
                if (r < 4) throw new IOException("Файл повреждён");
                int len = ((lb[0] & 0xFF) << 24) | ((lb[1] & 0xFF) << 16)
                        | ((lb[2] & 0xFF) << 8) | (lb[3] & 0xFF);
                if (len <= 0 || len > CHUNK + 64) throw new IOException("Файл повреждён");
                total += len - 16;
                long left = len;
                while (left > 0) {
                    long s = in.skip(left);
                    if (s <= 0) {
                        if (in.read() < 0) throw new IOException("Файл обрезан");
                        s = 1;
                    }
                    left -= s;
                }
            }
            return total;
        }
    }

    /** Кусок за куском расшифровывает файл сейфа. */
    private static final class ChunkIn extends InputStream {
        private final InputStream in;
        private final SecretKey key;
        private final byte[] nonce;
        private byte[] buf = new byte[0];
        private int pos = 0;
        private int idx = 0;
        private boolean done = false;

        ChunkIn(InputStream in, SecretKey key, byte[] nonce) {
            this.in = in;
            this.key = key;
            this.nonce = nonce;
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n <= 0 ? -1 : (b[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (pos >= buf.length) {
                if (done || !fill()) return -1;
            }
            int n = Math.min(len, buf.length - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        private boolean fill() throws IOException {
            byte[] lb = new byte[4];
            int r = readSome(in, lb);
            if (r == 0) {
                done = true;
                return false;
            }
            if (r < 4) throw new IOException("Файл повреждён");
            int len = ((lb[0] & 0xFF) << 24) | ((lb[1] & 0xFF) << 16)
                    | ((lb[2] & 0xFF) << 8) | (lb[3] & 0xFF);
            if (len <= 0 || len > CHUNK + 64) throw new IOException("Файл повреждён");

            byte[] ct = readN(in, len);
            try {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce12(nonce, idx)));
                buf = c.doFinal(ct);
            } catch (Exception e) {
                throw new IOException(e);
            }
            idx++;
            pos = 0;
            return true;
        }

        @Override
        public int available() {
            return buf.length - pos;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    /** Проверка перед шифрованием: зашифровали и расшифровали — совпало? */
    public static boolean selfTest() {
        try {
            byte[] data = new byte[300_000];
            new SecureRandom().nextBytes(data);

            java.io.ByteArrayOutputStream enc = new java.io.ByteArrayOutputStream();
            encrypt(new java.io.ByteArrayInputStream(data), enc);

            java.io.ByteArrayOutputStream dec = new java.io.ByteArrayOutputStream();
            decrypt(new java.io.ByteArrayInputStream(enc.toByteArray()), dec);

            return Arrays.equals(data, dec.toByteArray());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isEncrypted(File f) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] m = new byte[3];
            if (readSome(in, m) < 3) return false;
            return m[0] == FILE_MAGIC[0] && m[1] == FILE_MAGIC[1] && m[2] == FILE_MAGIC[2];
        } catch (Exception e) {
            return false;
        }
    }

    /** Ключ сейфа — для случайного доступа к файлу (см. EncSource). */
    static SecretKey key() {
        SecretKey k = dek;
        if (k == null) throw new IllegalStateException("Сейф заблокирован");
        return k;
    }

    /** Расшифровать один кусок файла по его номеру. */
    static byte[] openChunk(SecretKey k, byte[] nonce, int idx, byte[] ct) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, nonce12(nonce, idx)));
        return c.doFinal(ct);
    }

    private static byte[] seal(SecretKey k, byte[] nonce, int idx, byte[] buf, int len) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, k, new GCMParameterSpec(TAG_BITS, nonce12(nonce, idx)));
        return c.doFinal(buf, 0, len);
    }

    static byte[] nonce12(byte[] nonce, int idx) {
        byte[] n = new byte[12];
        System.arraycopy(nonce, 0, n, 0, 8);
        n[8] = (byte) (idx >>> 24);
        n[9] = (byte) (idx >>> 16);
        n[10] = (byte) (idx >>> 8);
        n[11] = (byte) idx;
        return n;
    }

    private static void writeInt(OutputStream out, int v) throws IOException {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    private static byte[] readN(InputStream in, int len) throws IOException {
        byte[] b = new byte[len];
        if (readSome(in, b) < len) throw new IOException("Файл обрезан");
        return b;
    }

    private static int readSome(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n <= 0) break;
            off += n;
        }
        return off;
    }
}
