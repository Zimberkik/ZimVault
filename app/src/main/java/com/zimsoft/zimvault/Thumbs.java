package com.zimsoft.zimvault;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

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
        File dir = new File(c.getApplicationContext().getCacheDir(), "thumbs");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Нет временной папки");

        String key = Integer.toHexString(file.getAbsolutePath().hashCode())
                + "-" + file.length() + "-" + file.lastModified();
        File out = new File(dir, key + ".jpg");
        if (out.exists() && out.length() > 0) return out;

        Bitmap frame = frame(file, plain);
        if (frame == null) throw new IOException("Нет кадра");

        int w = frame.getWidth();
        int h = frame.getHeight();
        float k = Math.min(1f, MAX_SIDE / (float) Math.max(w, h));
        Bitmap small = frame;
        if (k < 1f) {
            small = Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        }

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
