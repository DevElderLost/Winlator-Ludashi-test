package com.winlator.cmod.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pembaca minimal berkas kursor Xcursor (format libXcursor, mis. DMZ-White/cursors/left_ptr).
 * Hanya mengambil satu gambar (ukuran nominal terdekat dengan yang diminta). Piksel: ARGB32 premultiplied.
 */
public final class XcursorFile {
    private static final int MAGIC = 0x72756358;        // "Xcur" (little-endian)
    private static final int IMAGE_TYPE = 0xfffd0002;
    private static final int MAX_DIM = 256;

    public final int width, height, hotX, hotY, nominalSize;
    public final int[] pixels;

    private XcursorFile(int width, int height, int hotX, int hotY, int nominalSize, int[] pixels) {
        this.width = width;
        this.height = height;
        this.hotX = hotX;
        this.hotY = hotY;
        this.nominalSize = nominalSize;
        this.pixels = pixels;
    }

    public static XcursorFile load(File file, int preferredSize) throws IOException {
        byte[] data = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) throw new IOException("berkas terpotong: " + file);
                off += n;
            }
        }
        if (data.length < 16) throw new IOException("bukan berkas Xcursor: " + file);
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt(0) != MAGIC) throw new IOException("bukan berkas Xcursor: " + file);
        int ntoc = b.getInt(12);
        if (ntoc < 0 || 16L + (long) ntoc * 12 > data.length) throw new IOException("TOC Xcursor rusak: " + file);

        int bestPos = -1, bestSize = 0, bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < ntoc; i++) {
            int o = 16 + i * 12;
            if (b.getInt(o) != IMAGE_TYPE) continue;
            int size = b.getInt(o + 4);
            int diff = Math.abs(size - preferredSize);
            if (diff < bestDiff) {   // '<' : untuk kursor animasi, ambil frame pertama dari ukuran itu
                bestDiff = diff;
                bestSize = size;
                bestPos = b.getInt(o + 8);
            }
        }
        if (bestPos < 0 || (long) bestPos + 36 > data.length) throw new IOException("tidak ada gambar di " + file);

        int w = b.getInt(bestPos + 16), h = b.getInt(bestPos + 20);
        int xhot = b.getInt(bestPos + 24), yhot = b.getInt(bestPos + 28);
        if (w <= 0 || h <= 0 || w > MAX_DIM || h > MAX_DIM) throw new IOException("ukuran kursor tidak valid: " + w + "x" + h);
        long end = (long) bestPos + 36 + (long) w * h * 4;
        if (end > data.length) throw new IOException("piksel kursor terpotong: " + file);

        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) px[i] = b.getInt(bestPos + 36 + i * 4);
        return new XcursorFile(w, h, xhot, yhot, bestSize, px);
    }
}
