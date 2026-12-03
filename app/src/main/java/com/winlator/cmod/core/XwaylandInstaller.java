package com.winlator.cmod.core;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Menyediakan Xwayland bionic (build CI: extra/xwayland-bionic). Urutan pencarian:
 * 1) imagefs/usr/bin/Xwayland, 2) filesDir/xwayland/bin/Xwayland (diekstrak dari asset xwayland-bionic.tzst).
 */
public final class XwaylandInstaller {
    public static final String ASSET = "xwayland-bionic.tzst";

    private XwaylandInstaller() {}

    public static File installDir(Context context) { return new File(context.getFilesDir(), "xwayland"); }

    /** @return berkas Xwayland yang bisa dieksekusi, atau null bila tidak ada. */
    public static synchronized File ensure(Context context, File imageFsRoot) {
        File inRootfs = new File(imageFsRoot, "usr/bin/Xwayland");
        if (inRootfs.isFile()) { inRootfs.setExecutable(true, false); return inRootfs; }
        File dir = installDir(context);
        File bin = new File(dir, "bin/Xwayland");
        try {
            String[] assets = context.getAssets().list("");
            boolean hasAsset = false;
            if (assets != null) for (String a : assets) if (ASSET.equals(a)) hasAsset = true;
            if (hasAsset) {
                File marker = new File(dir, ".version");
                long size = 0;
                try (InputStream in = context.getAssets().open(ASSET)) { size = in.available(); } catch (Exception ignored) {}
                String want = String.valueOf(size);
                String have = marker.isFile() ? FileUtils.readString(marker).trim() : "";
                if (!bin.isFile() || !want.equals(have)) {
                    FileUtils.delete(dir);
                    dir.mkdirs();
                    boolean ok = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, ASSET, dir);
                    if (ok) FileUtils.writeString(marker, want);
                }
            }
        } catch (Exception e) {
            android.util.Log.e("XwaylandInstaller", "extract failed", e);
        }
        if (bin.isFile()) {
            bin.setExecutable(true, false);
            File xkbcomp = new File(dir, "bin/xkbcomp");
            if (xkbcomp.isFile()) xkbcomp.setExecutable(true, false);
            return bin;
        }
        return null;
    }
}
