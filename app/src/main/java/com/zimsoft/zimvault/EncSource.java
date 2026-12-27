package com.zimsoft.zimvault;

import android.media.MediaDataSource;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;

/**
 * Открытые данные зашифрованного файла для медиа-движка.
 *
 * Файл сейфа — это цепочка кусков по 256 КБ, у каждого свой nonce. Поэтому
 * движок может читать любой кусок отдельно: для превью видео расшифровываются
 * только нужные куски, а не весь файл, и на диск ничего открытым не пишется.
 */
public class EncSource extends MediaDataSource {

    private final RandomAccessFile raf;
    private final byte[] nonce;
    private final long[] starts;   // смещение шифротекста куска
    private final int[] lens;      // длина шифротекста куска (открытые + 16 тега)
    private final long[] plainAt;  // сколько открытых байт лежит до куска
    private final long size;       // размер открытых данных

    private int cachedIdx = -1;
    private byte[] cachedData;

    private EncSource(RandomAccessFile raf, byte[] nonce, long[] starts, int[] lens,
                      long[] plainAt, long size) {
        this.raf = raf;
        this.nonce = nonce;
        this.starts = starts;
        this.lens = lens;
        this.plainAt = plainAt;
        this.size = size;
    }

    /** Открывает зашифрованный файл и строит карту кусков (читает только заголовки). */
    public static EncSource open(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long total = raf.length();
            if (total < 11) throw new IOException("Файл повреждён");

            byte[] head = new byte[11];
            raf.readFully(head);
            if (head[0] != 'Z' || head[1] != 'V' || head[2] != '1') {
                throw new IOException("Файл не зашифрован");
            }
            byte[] nonce = Arrays.copyOfRange(head, 3, 11);

            // первый проход: сколько кусков и где они начинаются
            long pos = 11;
            int count = 0;
            while (pos + 4 <= total) {
                raf.seek(pos);
                int len = raf.readInt();
                if (len <= 16 || len > Crypto.CHUNK + 64) throw new IOException("Файл повреждён");
                pos += 4 + len;
                count++;
            }
            if (count == 0) throw new IOException("Файл пуст");

            long[] starts = new long[count];
            int[] lens = new int[count];
            long[] plainAt = new long[count];

            pos = 11;
            long cum = 0;
            for (int i = 0; i < count; i++) {
                raf.seek(pos);
                int len = raf.readInt();
                starts[i] = pos + 4;
                lens[i] = len;
                plainAt[i] = cum;
                cum += len - 16;
                pos += 4 + len;
            }
            return new EncSource(raf, nonce, starts, lens, plainAt, cum);
        } catch (FileNotFoundException e) {
            closeQuietly(raf);
            throw e;
        } catch (IOException e) {
            closeQuietly(raf);
            throw e;
        } catch (Exception e) {
            closeQuietly(raf);
            throw new IOException(e);
        }
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
        if (position < 0 || position >= this.size || size <= 0) return -1;

        int total = 0;
        while (total < size && position < this.size) {
            int idx = chunkOf(position);
            if (idx < 0) break;

            if (cachedIdx != idx) load(idx);

            int chunkPlain = lens[idx] - 16;
            int in = (int) (position - plainAt[idx]);
            int n = Math.min(size - total, chunkPlain - in);
            if (n <= 0) break;

            System.arraycopy(cachedData, in, buffer, offset + total, n);
            total += n;
            position += n;
        }
        return total == 0 ? -1 : total;
    }

    @Override
    public long getSize() {
        return size;
    }

    @Override
    public void close() throws IOException {
        cachedData = null;
        cachedIdx = -1;
        raf.close();
    }

    // ------------------------------------------------------------- внутреннее

    private int chunkOf(long plainPos) {
        int lo = 0;
        int hi = plainAt.length - 1;
        int res = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (plainAt[mid] <= plainPos) {
                res = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return res;
    }

    private void load(int idx) throws IOException {
        byte[] ct = new byte[lens[idx]];
        raf.seek(starts[idx]);
        raf.readFully(ct);
        try {
            cachedData = Crypto.openChunk(Crypto.key(), nonce, idx, ct);
            cachedIdx = idx;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static void closeQuietly(RandomAccessFile f) {
        try {
            f.close();
        } catch (Exception ignored) { }
    }
}
