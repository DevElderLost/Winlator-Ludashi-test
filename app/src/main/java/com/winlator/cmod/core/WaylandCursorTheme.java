package com.winlator.cmod.core;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.InputStream;

/**
 * Tema kursor bawaan Display Server Wayland: DMZ-White (paket dmz-cursor-theme, lisensi CC BY-SA 3.0).
 * Asset wayland-cursors.tzst dibuat CI (lihat .github/workflows/build.yml) dan diekstrak ke imagefs/usr/share/icons,
 * lalu dipakai lewat XCURSOR_PATH/XCURSOR_THEME oleh Xwayland dan Wine, serta sebagai kursor cadangan overlay.
 */
public final class WaylandCursorTheme {
    private static final String TAG = "WaylandCursorTheme";
    public static final String THEME = "DMZ-White";
    public static final String ASSET = "wayland-cursors.tzst";
    public static final int DEFAULT_SIZE = 24;

    private WaylandCursorTheme() {}

    public static File iconsDir(File imageFsRoot) { return new File(imageFsRoot, "usr/share/icons"); }

    public static File cursorFile(File imageFsRoot, String name) {
        return new File(iconsDir(imageFsRoot), THEME + "/cursors/" + name);
    }

    /** @return folder icons (nilai XCURSOR_PATH). Bila asset tidak ada, folder tetap dikembalikan tanpa tema. */
    public static synchronized File ensureInstalled(Context context, File imageFsRoot) {
        File icons = iconsDir(imageFsRoot);
        File marker = new File(icons, ".dmz-version");
        try {
            long size;
            try (InputStream in = context.getAssets().open(ASSET)) { size = in.available(); }
            String want = String.valueOf(size);
            String have = marker.isFile() ? FileUtils.readString(marker).trim() : "";
            if (!cursorFile(imageFsRoot, "left_ptr").isFile() || !want.equals(have)) {
                icons.mkdirs();
                FileUtils.delete(new File(icons, THEME));
                if (TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, ASSET, icons))
                    FileUtils.writeString(marker, want);
                else
                    Log.w(TAG, "gagal mengekstrak " + ASSET);
            }
        } catch (Exception e) {
            Log.w(TAG, "asset " + ASSET + " tidak tersedia: " + e);
        }
        return icons;
    }
}
