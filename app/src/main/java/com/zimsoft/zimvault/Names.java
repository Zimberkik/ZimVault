package com.zimsoft.zimvault;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Настоящие названия папок и файлов не лежат на диске открытым текстом.
 *
 * Папка называется {@code d_<16 hex>}, её имя — в {@code .name} внутри неё.
 * Файл называется {@code f_<16 hex>}, а соответствие «токен → настоящее имя»
 * лежит одним файлом {@code .names} в той же папке (тоже зашифрованным).
 * Всё шифруется ключом сейфа (см. {@link Crypto#sealName}), поэтому без пароля
 * по диску видно только набор случайных токенов и количество файлов.
 *
 * Старые папки и файлы с открытыми именами переименовываются один раз при
 * разблокировке ({@link #migrate}), пути в .origins при этом чинятся.
 */
public class Names {

    private static final String FOLDER_META = ".name";
    private static final String FILE_META = ".names";

    private static final String DPREFIX = "d_";
    private static final String FPREFIX = "f_";
    private static final int TOKEN_LEN = 16;

    private static final SecureRandom RND = new SecureRandom();

    /** путь → настоящее имя папки */
    private static final Map<String, String> FOLDER_NAMES = new ConcurrentHashMap<>();

    /** путь папки → (имя на диске → настоящее имя) */
    private static final Map<String, Map<String, String>> FILE_NAMES = new ConcurrentHashMap<>();

    private Names() { }

    // ------------------------------------------------------------- токены

    public static boolean isToken(String name) {
        return token(name, DPREFIX);
    }

    public static boolean isFileToken(String name) {
        return token(name, FPREFIX);
    }

    private static boolean token(String name, String prefix) {
        if (name == null || !name.startsWith(prefix)) return false;
        if (name.length() != prefix.length() + TOKEN_LEN) return false;
        for (int i = prefix.length(); i < name.length(); i++) {
            if (Character.digit(name.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    private static String token(String prefix) {
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < TOKEN_LEN; i++) sb.append(Character.forDigit(RND.nextInt(16), 16));
        return sb.toString();
    }

    public static void clearCache() {
        FOLDER_NAMES.clear();
        FILE_NAMES.clear();
    }

    // -------------------------------------------------------------- чтение

    /** Настоящее название папки или файла. Для старых — как на диске. */
    public static String display(File f) {
        if (f == null) return "";
        if (f.isDirectory()) return folderName(f);
        return fileName(f);
    }

    private static String folderName(File dir) {
        String key = dir.getAbsolutePath();
        String cached = FOLDER_NAMES.get(key);
        if (cached != null) return cached;

        String name = dir.getName();
        File m = new File(dir, FOLDER_META);
        if (m.isFile()) {
            try {
                String n = Crypto.openName(readAll(m));
                if (n != null && !n.isEmpty()) name = n;
            } catch (Exception ignored) {
                // ключа нет или файл битый — показываем то, что на диске
            }
        }
        FOLDER_NAMES.put(key, name);
        return name;
    }

    private static String fileName(File f) {
        File dir = f.getParentFile();
        if (dir == null) return f.getName();
        String real = filesMap(dir).get(f.getName());
        return real != null ? real : f.getName();
    }

    private static Map<String, String> filesMap(File dir) {
        String key = dir.getAbsolutePath();
        Map<String, String> cached = FILE_NAMES.get(key);
        if (cached != null) return cached;

        Map<String, String> m = new LinkedHashMap<>();
        File meta = new File(dir, FILE_META);
        if (meta.isFile()) {
            try {
                String text = Crypto.openName(readAll(meta));
                for (String line : text.split("\n")) {
                    int i = line.indexOf('\t');
                    if (i > 0) m.put(line.substring(0, i), line.substring(i + 1));
                }
            } catch (Exception ignored) {
                // без ключа карта недоступна — имена останутся токенами
            }
        }
        Map<String, String> prev = FILE_NAMES.putIfAbsent(key, m);
        return prev != null ? prev : m;
    }

    private static boolean saveFilesMap(File dir, Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        try (OutputStream os = new FileOutputStream(new File(dir, FILE_META))) {
            os.write(Crypto.sealName(sb.toString()));
            FILE_NAMES.put(dir.getAbsolutePath(), new LinkedHashMap<>(m));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // -------------------------------------------------------------- папки

    /** Записать настоящее имя папки в .name (папку не переименовывает). */
    public static boolean write(File dir, String name) {
        if (dir == null || name == null) return false;
        try (OutputStream os = new FileOutputStream(new File(dir, FOLDER_META))) {
            os.write(Crypto.sealName(name));
            FOLDER_NAMES.put(dir.getAbsolutePath(), name);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Создать папку с зашифрованным именем. */
    public static File create(File parent, String name) {
        String base = Vault.sanitize(name);
        if (base.isEmpty()) base = "Папка";

        for (int i = 0; i < 50; i++) {
            File d = new File(parent, token(DPREFIX));
            if (d.exists()) continue;
            if (!d.mkdirs()) continue;
            if (write(d, base)) return d;
            Vault.deleteTree(d);
        }
        // не смогли зашифровать имя — папка важнее, создаём обычную
        File d = new File(parent, base);
        int n = 2;
        while (d.exists()) {
            d = new File(parent, base + " (" + n + ")");
            n++;
        }
        d.mkdirs();
        return d;
    }

    /** Переименовать папку: меняется только .name, на диске имя остаётся токеном. */
    public static boolean rename(File dir, String name) {
        String base = Vault.sanitize(name);
        if (base.isEmpty()) return false;
        return write(dir, base);
    }

    /** Есть ли уже папка с таким названием среди соседей. */
    public static boolean existsIn(File parent, String name, File except) {
        if (parent == null) return false;
        File[] kids = parent.listFiles(File::isDirectory);
        if (kids == null) return false;
        String want = Vault.sanitize(name);
        for (File k : kids) {
            if (except != null && k.getAbsolutePath().equals(except.getAbsolutePath())) continue;
            if (display(k).equalsIgnoreCase(want)) return true;
        }
        return false;
    }

    /** Сортировка папок по настоящему имени. */
    public static void sort(List<File> dirs) {
        dirs.sort((a, b) -> display(a).compareToIgnoreCase(display(b)));
    }

    // -------------------------------------------------------------- файлы

    /**
     * Готовит файл с зашифрованным именем: на диске токен, настоящее имя —
     * в карте папки. Если такое имя уже есть, добавляет « (2)», « (3)».
     * Возвращает ещё не созданный файл — писать в него будет вызывающий.
     */
    public static File uniqueFile(File dir, String realName) {
        String base = Vault.sanitize(realName);
        if (base.isEmpty()) base = "файл";

        Map<String, String> m = filesMap(dir);
        String name = base;
        int i = 2;
        while (hasName(m, name)) {
            int dot = base.lastIndexOf('.');
            String b = dot > 0 ? base.substring(0, dot) : base;
            String ex = dot > 0 ? base.substring(dot) : "";
            name = b + " (" + i + ")" + ex;
            i++;
        }

        File f = freeTokenFile(dir);
        m.put(f.getName(), name);
        saveFilesMap(dir, m);
        return f;
    }

    /** Переименовать файл: меняется только карта, диск не трогаем. */
    public static boolean renameFile(File f, String name) {
        File dir = f.getParentFile();
        if (dir == null) return false;
        String base = Vault.sanitize(name);
        if (base.isEmpty()) return false;
        Map<String, String> m = filesMap(dir);
        m.put(f.getName(), base);
        return saveFilesMap(dir, m);
    }

    /** Есть ли в папке файл с таким настоящим именем (кроме except). */
    public static boolean existsFileIn(File dir, String name, File except) {
        if (dir == null) return false;
        String want = Vault.sanitize(name);
        Map<String, String> m = filesMap(dir);
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (except != null && e.getKey().equals(except.getName())) continue;
            if (e.getValue().equalsIgnoreCase(want)) return true;
        }
        return false;
    }

    /** Сортировка файлов по настоящему имени. */
    public static void sortFiles(List<File> files) {
        files.sort((a, b) -> display(a).compareToIgnoreCase(display(b)));
    }

    private static boolean hasName(Map<String, String> m, String name) {
        for (String v : m.values()) {
            if (v.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private static File freeTokenFile(File dir) {
        for (int i = 0; i < 100; i++) {
            File f = new File(dir, token(FPREFIX));
            if (!f.exists()) return f;
        }
        return new File(dir, token(FPREFIX));
    }

    // ------------------------------------------------------------ миграция

    /**
     * Разовая миграция: папки и файлы с открытыми именами переименовываем
     * в токены, а настоящие имена кладём в .name / .names. Заодно чиним пути
     * в .origins, иначе файлы перестанут возвращаться на прежнее место.
     */
    public static void migrate(File root) {
        if (root == null || !Crypto.ready()) return;

        Map<String, String> moves = new LinkedHashMap<>();
        File[] kids = root.listFiles(File::isDirectory);
        if (kids != null) {
            for (File k : kids) migrateDir(root, k, moves);
        }
        if (!moves.isEmpty()) Origins.remapAll(root, moves);
    }

    private static void migrateDir(File root, File dir, Map<String, String> moves) {
        File cur = dir;

        boolean hasMeta = new File(cur, FOLDER_META).isFile();
        if (!hasMeta) {
            String name = cur.getName();
            if (isToken(name)) return;              // имя уже потеряно — не трогаем
            if (!write(cur, name)) return;          // не смогли записать — оставляем как есть
        }

        if (!isToken(cur.getName())) {
            String oldRel = rel(root, cur);
            File tok = null;
            for (int i = 0; i < 50; i++) {
                File t = new File(cur.getParentFile(), token(DPREFIX));
                if (t.exists()) continue;
                tok = t;
                break;
            }
            if (tok != null && cur.renameTo(tok)) {
                FOLDER_NAMES.remove(cur.getAbsolutePath());
                moves.put(oldRel, rel(root, tok));
                cur = tok;
            }
        }

        migrateFiles(root, cur, moves);

        File[] inside = cur.listFiles(File::isDirectory);
        if (inside == null) return;
        for (File k : inside) migrateDir(root, k, moves);
    }

    private static void migrateFiles(File root, File dir, Map<String, String> moves) {
        File[] kids = dir.listFiles(File::isFile);
        if (kids == null || kids.length == 0) return;

        Map<String, String> m = filesMap(dir);
        boolean dirty = false;

        // 1) открытые имена кладём в карту как есть
        for (File k : kids) {
            String dn = k.getName();
            if (dn.startsWith(".") || isFileToken(dn)) continue;
            if (!m.containsKey(dn)) {
                m.put(dn, dn);
                dirty = true;
            }
        }
        if (dirty) saveFilesMap(dir, m);

        // 2) переименовываем на диске в токены
        for (File k : kids) {
            String dn = k.getName();
            if (dn.startsWith(".") || isFileToken(dn)) continue;

            File tok = freeTokenFile(dir);
            String oldRel = rel(root, k);
            if (!k.renameTo(tok)) continue;

            String real = m.remove(dn);
            if (real == null) real = dn;
            m.put(tok.getName(), real);
            moves.put(oldRel, rel(root, tok));
            dirty = true;
        }
        if (dirty) saveFilesMap(dir, m);
    }

    private static String rel(File root, File f) {
        String base = root.getAbsolutePath() + "/";
        String p = f.getAbsolutePath();
        return p.startsWith(base) ? p.substring(base.length()).replace(File.separatorChar, '/') : p;
    }

    // ------------------------------------------------------------- утилиты

    private static byte[] readAll(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.max(16, f.length())];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            if (off == buf.length) return buf;
            byte[] out = new byte[off];
            System.arraycopy(buf, 0, out, 0, off);
            return out;
        }
    }
}
