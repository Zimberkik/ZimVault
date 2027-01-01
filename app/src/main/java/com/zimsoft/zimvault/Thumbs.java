package com.zimsoft.zimvault;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaMetadataRetriever;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Превью видео для сетки.
 *
 * Кадр берётся прямо из зашифрованного файла (см. {@link EncSource}) —
 * расшифровываются только нужные куски. Готовый кадр лежит в кэше картинкой,
 * поэтому второй раз видео не трогаем вообще.
 */
public class Thumbs {

    private static final int MAX_SIDE = 512;

    public static File get(Context c, File file, boolean plain) throws IOException {
        File dir = dir(c);
        String key = Integer.toHexString(file.getAbsolutePath().hashCode())
                + "-" + file.length() + "-" + file.lastModified();
        File out = new File(dir, key + ".jpg");
        if (out.exists() && out.length() > 0) return out;

        Bitmap frame = frame(file, plain);
        if (frame == null) throw new IOException("Нет кадра");
        return save(frame, dir, key);
    }

    /**
     * Превью PDF — первая страница.
     *
     * PdfRenderer умеет читать только обычный файл, поэтому сюда приходит уже
     * расшифрованная копия (её же потом отдаём MuPDF при открытии — второй раз
     * ничего не расшифровывается).
     */
    public static File pdf(Context c, File plainFile) throws IOException {
        File dir = dir(c);
        String key = "pdf-" + Integer.toHexString(plainFile.getAbsolutePath().hashCode())
                + "-" + plainFile.length() + "-" + plainFile.lastModified();
        File out = new File(dir, key + ".jpg");
        if (out.exists() && out.length() > 0) return out;

        Bitmap page = firstPage(plainFile);
        if (page == null) throw new IOException("Нет страницы");
        return save(page, dir, key);
    }

    private static File dir(Context c) throws IOException {
        File dir = new File(c.getApplicationContext().getCacheDir(), "thumbs");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Нет временной папки");
        return dir;
    }

    /** Первая страница PDF в битмап (белый фон, как на бумаге). */
    private static Bitmap firstPage(File plainFile) {
        ParcelFileDescriptor fd = null;
        PdfRenderer r = null;
        try {
            fd = ParcelFileDescriptor.open(plainFile, ParcelFileDescriptor.MODE_READ_ONLY);
            r = new PdfRenderer(fd);
            if (r.getPageCount() <= 0) return null;

            try (PdfRenderer.Page page = r.openPage(0)) {
                int pw = page.getWidth();
                int ph = page.getHeight();
                if (pw <= 0 || ph <= 0) return null;

                float k = Math.min(1f, MAX_SIDE / (float) Math.max(pw, ph));
                int w = Math.max(1, Math.round(pw * k));
                int h = Math.max(1, Math.round(ph * k));

                Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                b.eraseColor(0xFFFFFFFF);
                page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Exception ignored) { }
            }
            if (fd != null) {
                try {
                    fd.close();
                } catch (Exception ignored) { }
            }
        }
    }

    /** Сжать и положить в кэш под ключом. */
    private static File save(Bitmap frame, File dir, String key) throws IOException {
        int w = frame.getWidth();
        int h = frame.getHeight();
        float k = Math.min(1f, MAX_SIDE / (float) Math.max(w, h));
        Bitmap small = frame;
        if (k < 1f) {
            small = Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        }

        File out = new File(dir, key + ".jpg");
        File tmp = new File(dir, key + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            small.compress(Bitmap.CompressFormat.JPEG, 85, os);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        } finally {
            if (small != frame) small.recycle();
            frame.recycle();
        }

        if (!tmp.renameTo(out)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Не удалось сохранить кадр");
        }
        return out;
    }

    /** Кадр из середины первой секунды: обычно уже с картинкой, а не чёрный. */
    private static Bitmap frame(File file, boolean plain) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        EncSource src = null;
        try {
            if (plain) {
                r.setDataSource(file.getAbsolutePath());
            } else {
                src = EncSource.open(file);
                r.setDataSource(src);
            }
            Bitmap b = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) b = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) b = r.getFrameAtTime(0);
            return b;
        } catch (Exception e) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) { }
            if (src != null) {
                try {
                    src.close();
                } catch (Exception ignored) { }
            }
        }
    }
}
