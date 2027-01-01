package com.zimsoft.zimvault;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.LruCache;

import java.io.File;
import java.util.Locale;

/**
 * Тематические заглушки превью.
 *
 * Когда у файла нет настоящей картинки (документ, архив, музыка, код…),
 * в сетке рисуется карточка: тёмный фон со свечением в цвет темы, лист бумаги
 * с загнутым углом, крупное расширение и подпись категории. Так сетка читается
 * с одного взгляда: где PDF, где архив, где музыка.
 *
 * Карточка зависит только от расширения, поэтому рисуется один раз и живёт
 * в памяти (LruCache) — в сетке нет ни единого лишнего декодирования.
 */
public final class Placeholders {

    /** Размер карточки: плитка в сетке ~360px, больше не нужно. */
    private static final int SIZE = 384;

    private static final LruCache<String, Bitmap> cache = new LruCache<>(40);

    private Placeholders() { }

    public static Bitmap get(File f) {
        return get(Vault.ext(f));
    }

    public static Bitmap get(String ext) {
        String e = ext == null ? "" : ext.trim().toLowerCase(Locale.US);
        Bitmap b = cache.get(e);
        if (b != null) return b;
        b = draw(e);
        cache.put(e, b);
        return b;
    }

    // ------------------------------------------------------------- категории

    private static final int C_PDF = 0xFFF2555A;
    private static final int C_DOC = 0xFF5B9CFF;
    private static final int C_SHEET = 0xFF3ED598;
    private static final int C_SLIDE = 0xFFFFA24D;
    private static final int C_TEXT = 0xFF9FB0C2;
    private static final int C_ARCHIVE = 0xFFFFC24D;
    private static final int C_AUDIO = 0xFFB07CFF;
    private static final int C_APP = 0xFF35D0A5;
    private static final int C_BOOK = 0xFFF06BB0;
    private static final int C_CODE = 0xFF4FD1E0;
    private static final int C_IMAGE = 0xFF7FB3FF;
    private static final int C_VIDEO = 0xFFFF8A80;
    private static final int C_OTHER = 0xFF8B99A8;

    private static final class Cat {
        final int color;
        final String label;

        Cat(int color, String label) {
            this.color = color;
            this.label = label;
        }
    }

    /**
     * Универсальная карточка: для файлов без расширения и для всех типов,
     * которых нет в списке выше. Один объект на всех — сравнение по ссылке.
     */
    private static final Cat OTHER = new Cat(C_OTHER, "ФАЙЛ");

    private static Cat cat(String e) {
        switch (e) {
            case "pdf":
                return new Cat(C_PDF, "ДОКУМЕНТ");
            case "doc": case "docx": case "odt": case "rtf": case "pages": case "wps":
                return new Cat(C_DOC, "ДОКУМЕНТ");
            case "xls": case "xlsx": case "ods": case "csv": case "numbers":
                return new Cat(C_SHEET, "ТАБЛИЦА");
            case "ppt": case "pptx": case "odp": case "key":
                return new Cat(C_SLIDE, "ПРЕЗЕНТАЦИЯ");
            case "txt": case "md": case "markdown": case "log": case "ini":
            case "cfg": case "conf": case "nfo":
                return new Cat(C_TEXT, "ТЕКСТ");
            case "zip": case "7z": case "rar": case "tar": case "gz": case "bz2":
            case "xz": case "tgz": case "cbz": case "cbr": case "iso":
                return new Cat(C_ARCHIVE, "АРХИВ");
            case "mp3": case "flac": case "wav": case "ogg": case "opus": case "m4a":
            case "aac": case "wma": case "amr": case "ape": case "mid":
                return new Cat(C_AUDIO, "АУДИО");
            case "apk": case "xapk": case "aab": case "apks":
                return new Cat(C_APP, "ПРОГРАММА");
            case "epub": case "fb2": case "mobi": case "azw3": case "djvu": case "pdf2":
                return new Cat(C_BOOK, "КНИГА");
            case "json": case "xml": case "yml": case "yaml": case "html": case "htm":
            case "css": case "js": case "java": case "kt": case "py":
            case "sh": case "ps1": case "bat": case "sql": case "c": case "cpp":
            case "h": case "cs": case "php": case "lua":
                return new Cat(C_CODE, "КОД");
            case "png": case "jpg": case "jpeg": case "webp": case "gif": case "bmp":
            case "heic": case "heif": case "avif": case "tif": case "tiff": case "svg":
                return new Cat(C_IMAGE, "ИЗОБРАЖЕНИЕ");
            case "mp4": case "mkv": case "avi": case "mov": case "webm": case "3gp":
            case "m4v": case "flv": case "wmv": case "ts":
                return new Cat(C_VIDEO, "ВИДЕО");
            default:
                return OTHER;
        }
    }

    // --------------------------------------------------------------- отрисовка

    private static Bitmap draw(String ext) {
        Cat c = cat(ext);

        Bitmap b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // фон: тёмный, с мягким свечением в цвет темы
        p.setShader(new LinearGradient(0, 0, 0, SIZE, 0xFF1B1F26, 0xFF12151A, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, SIZE, SIZE, p);
        p.setShader(new RadialGradient(SIZE * 0.5f, SIZE * 0.40f, SIZE * 0.66f,
                new int[]{withAlpha(c.color, 0x3C), withAlpha(c.color, 0x00)},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, SIZE, SIZE, p);
        p.setShader(null);

        // лист бумаги
        float l = SIZE * 0.265f;
        float r = SIZE * 0.735f;
        float t = SIZE * 0.185f;
        float bt = SIZE * 0.835f;
        float rad = SIZE * 0.055f;
        RectF sheet = new RectF(l, t, r, bt);

        p.setStyle(Paint.Style.FILL);
        p.setColor(0x14FFFFFF);
        cv.drawRoundRect(sheet, rad, rad, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(SIZE * 0.005f);
        p.setColor(0x26FFFFFF);
        cv.drawRoundRect(sheet, rad, rad, p);

        // загнутый угол
        float fold = SIZE * 0.115f;
        Path corner = new Path();
        corner.moveTo(r - fold, t);
        corner.lineTo(r, t + fold);
        corner.lineTo(r - fold, t + fold);
        corner.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(withAlpha(c.color, 0x60));
        cv.drawPath(corner, p);
        // тонкая линия сгиба
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(SIZE * 0.004f);
        p.setColor(withAlpha(c.color, 0xAA));
        cv.drawLine(r - fold, t, r - fold, t + fold, p);

        // крупное расширение (у универсальной — знак вопроса)
        boolean univ = (c == OTHER);
        String label = univ ? "?" : (ext.isEmpty() ? "?" : ext.toUpperCase(Locale.US));
        if (label.length() > 6) label = label.substring(0, 6);

        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        float size = SIZE * (univ ? 0.225f : 0.215f);
        p.setTextSize(size);
        float maxW = (r - l) - SIZE * 0.10f;
        float w = p.measureText(label);
        if (w > maxW && w > 0f) {
            size = size * maxW / w;
            p.setTextSize(size);
        }
        p.setColor(c.color);
        p.setShadowLayer(SIZE * 0.035f, 0f, SIZE * 0.012f, withAlpha(c.color, 0x70));
        cv.drawText(label, SIZE / 2f, t + (bt - t) * 0.50f + size * 0.36f, p);
        p.clearShadowLayer();

        // подпись: категория, а у универсальной — само расширение
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        float capSize = SIZE * (univ ? 0.048f : 0.052f);
        p.setTextSize(capSize);
        p.setColor(univ ? 0x99FFFFFF : 0x8CFFFFFF);
        String cap = c.label;
        if (univ) {
            if (ext.isEmpty()) {
                cap = "БЕЗ РАСШИРЕНИЯ";
            } else {
                String e2 = ext.toUpperCase(Locale.US);
                if (e2.length() > 14) e2 = e2.substring(0, 13) + "…";
                cap = "." + e2;
            }
        }
        float cw = p.measureText(cap);
        if (cw > maxW && cw > 0f) p.setTextSize(capSize * maxW / cw);
        cv.drawText(cap, SIZE / 2f, bt - SIZE * 0.075f, p);

        // пара «строчек текста» над расширением — лист читается как документ
        p.setColor(0x1AFFFFFF);
        float lineH = SIZE * 0.012f;
        cv.drawRoundRect(l + SIZE * 0.06f, t + SIZE * 0.075f,
                l + SIZE * 0.06f + SIZE * 0.20f, t + SIZE * 0.075f + lineH, lineH, lineH, p);
        cv.drawRoundRect(l + SIZE * 0.06f, t + SIZE * 0.115f,
                l + SIZE * 0.06f + SIZE * 0.13f, t + SIZE * 0.115f + lineH, lineH, lineH, p);

        return b;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
