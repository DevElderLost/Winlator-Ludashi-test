package com.winlator.cmod.xenvironment.components;

import android.util.Log;

import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.WaylandCursorTheme;
import com.winlator.cmod.core.XwaylandInstaller;
import com.winlator.cmod.widget.WaylandView;
import com.winlator.cmod.xenvironment.EnvironmentComponent;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Menjalankan Xwayland (bionic) yang terhubung ke kompositor Wayland tertanam, sehingga Wine (winex11) memakai DISPLAY=:0.
 * Harus ditambahkan sebelum GuestProgramLauncherComponent; start() menunggu soket X0 siap.
 */
public final class WaylandComponent extends EnvironmentComponent {
    private static final String TAG = "WaylandComponent";
    private final WaylandView view;
    private final String geometry;
    private final boolean nativeWayland;
    private volatile Process process;

    public WaylandComponent(WaylandView view, String geometry) {
        this(view, geometry, false);
    }

    /**
     * @param nativeWayland true = Wine memakai winewayland.drv langsung ke kompositor (tanpa Xwayland).
     *                      Xwayland bionic dibuild tanpa glamor/DRI3 dan tanpa MIT-SHM, sehingga WSI X11 milik
     *                      wrapper Vulkan (DXVK/VKD3D) tidak punya jalur present: swapchain terbentuk lalu game macet.
     */
    public WaylandComponent(WaylandView view, String geometry, boolean nativeWayland) {
        this.view = view;
        this.geometry = geometry;
        this.nativeWayland = nativeWayland;
    }

    /** True bila build Wine/Proton punya winewayland (unix .so), syarat untuk jalur Wayland native. */
    public static boolean wineHasWaylandDriver(String winePath) {
        if (winePath == null || winePath.isEmpty()) return false;
        String[] dirs = {"aarch64-unix", "x86_64-unix"};
        for (String dir : dirs) {
            if (new File(winePath, "lib/wine/" + dir + "/winewayland.so").isFile()) return true;
        }
        return false;
    }

    /** Folder lib milik Wine/Proton yang harus ikut dicari pemuat Android (pustaka NEEDED yang dibundel di dalam paket). */
    public static String[] wineLibDirs(String winePath) {
        return new String[] { winePath + "/lib", winePath + "/lib/wine/aarch64-unix" };
    }

    private static File findWaylandSo(String winePath) {
        for (String dir : new String[] {"aarch64-unix", "x86_64-unix"}) {
            File so = new File(winePath, "lib/wine/" + dir + "/winewayland.so");
            if (so.isFile()) return so;
        }
        return null;
    }

    private static final Map<String, List<String>> MISSING_CACHE = new HashMap<>();

    /**
     * Pustaka NEEDED milik winewayland.so (rekursif) yang tidak ditemukan pemuat Android.
     * winewayland.so yang ADA belum tentu bisa DIMUAT: bila libxkbcommon.so dkk tidak ikut paket, dlopen gagal,
     * winewayland.drv tidak aktif, Wine tidak punya driver display ("no driver could be loaded") dan explorer mati.
     * Pencarian meniru pemuat: RUNPATH ($ORIGIN) milik pustaka itu, LD_LIBRARY_PATH Winlator (usr/lib, /system/lib64,
     * folder lib Wine), lalu folder sistem.
     * @return daftar kosong = aman; null = tidak bisa dinilai (berkas tidak terbaca), anggap aman.
     */
    public static synchronized List<String> findMissingWaylandLibs(String winePath, File imageFsRoot) {
        if (winePath == null || winePath.isEmpty()) return null;
        File so = findWaylandSo(winePath);
        if (so == null) return null;
        String key = so.getPath() + "|" + so.lastModified() + "|" + so.length();
        if (MISSING_CACHE.containsKey(key)) return MISSING_CACHE.get(key);

        List<File> common = new ArrayList<>();
        if (imageFsRoot != null) common.add(new File(imageFsRoot, "usr/lib"));
        common.add(new File("/system/lib64"));
        for (String d : wineLibDirs(winePath)) common.add(new File(d));
        common.add(so.getParentFile());   // ntdll.so / win32u.so
        common.add(new File("/apex/com.android.runtime/lib64/bionic"));
        common.add(new File("/vendor/lib64"));
        common.add(new File("/system_ext/lib64"));

        List<String> missing = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        List<File> queue = new ArrayList<>();
        queue.add(so);
        try {
            while (!queue.isEmpty()) {
                File item = queue.remove(0);
                String[] info = readElfDeps(item);   // [0] = RUNPATH/RPATH, [1..] = NEEDED
                if (info == null) { if (item == so) return null; continue; }
                List<File> dirs = new ArrayList<>();
                if (!info[0].isEmpty()) {
                    for (String r : info[0].split(":")) {
                        if (r.isEmpty()) continue;
                        dirs.add(new File(r.replace("${ORIGIN}", item.getParent()).replace("$ORIGIN", item.getParent())));
                    }
                }
                dirs.addAll(common);
                for (int i = 1; i < info.length; i++) {
                    String name = info[i];
                    if (seen.contains(name)) continue;
                    seen.add(name);
                    if (name.equals("libc.so") || name.equals("libm.so") || name.equals("libdl.so")) continue;
                    File found = null;
                    for (File d : dirs) {
                        File c = new File(d, name);
                        if (c.exists()) { found = c; break; }
                    }
                    if (found == null) missing.add(name + " (dibutuhkan " + item.getName() + ")");
                    else if (!found.getParentFile().getPath().startsWith("/system") && !found.getParentFile().getPath().startsWith("/apex")
                            && !found.getParentFile().getPath().startsWith("/vendor")) queue.add(found);
                }
            }
        }
        catch (Exception e) {
            Log.w(TAG, "Gagal memeriksa NEEDED winewayland.so", e);
            return null;
        }
        MISSING_CACHE.put(key, missing);
        return missing;
    }

    /** Baca RUNPATH/RPATH dan daftar NEEDED dari ELF64 little-endian. Hasil: [0] = rpath (boleh kosong), sisanya NEEDED. */
    private static String[] readElfDeps(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] hdr = new byte[64];
            raf.readFully(hdr);
            if (hdr[0] != 0x7f || hdr[1] != 'E' || hdr[2] != 'L' || hdr[3] != 'F' || hdr[4] != 2 || hdr[5] != 1) return null;
            ByteBuffer h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
            long phoff = h.getLong(32);
            int phentsize = h.getShort(54) & 0xffff, phnum = h.getShort(56) & 0xffff;
            byte[] ph = new byte[phentsize * phnum];
            raf.seek(phoff);
            raf.readFully(ph);
            ByteBuffer p = ByteBuffer.wrap(ph).order(ByteOrder.LITTLE_ENDIAN);
            long dynOff = -1, dynSize = 0;
            List<long[]> loads = new ArrayList<>();   // {vaddr, offset, filesz}
            for (int i = 0; i < phnum; i++) {
                int base = i * phentsize;
                int type = p.getInt(base);
                long offset = p.getLong(base + 8), vaddr = p.getLong(base + 16), filesz = p.getLong(base + 32);
                if (type == 1) loads.add(new long[] {vaddr, offset, filesz});
                else if (type == 2) { dynOff = offset; dynSize = filesz; }
            }
            if (dynOff < 0 || dynSize <= 0 || dynSize > (4 << 20)) return null;
            byte[] dyn = new byte[(int) dynSize];
            raf.seek(dynOff);
            raf.readFully(dyn);
            ByteBuffer d = ByteBuffer.wrap(dyn).order(ByteOrder.LITTLE_ENDIAN);
            long strtab = -1, runpath = -1, rpath = -1;
            List<Long> needed = new ArrayList<>();
            for (int i = 0; i + 16 <= dyn.length; i += 16) {
                long tag = d.getLong(i), val = d.getLong(i + 8);
                if (tag == 0) break;
                if (tag == 1) needed.add(val);
                else if (tag == 5) strtab = val;
                else if (tag == 15) rpath = val;
                else if (tag == 29) runpath = val;
            }
            if (strtab < 0) return null;
            long strOff = -1;
            for (long[] l : loads) if (strtab >= l[0] && strtab < l[0] + l[2]) { strOff = l[1] + (strtab - l[0]); break; }
            if (strOff < 0) return null;
            List<String> out = new ArrayList<>();
            long rp = runpath >= 0 ? runpath : rpath;
            out.add(rp >= 0 ? readCString(raf, strOff + rp) : "");
            for (long n : needed) out.add(readCString(raf, strOff + n));
            return out.toArray(new String[0]);
        }
        catch (Exception e) {
            return null;
        }
    }

    private static String readCString(RandomAccessFile raf, long pos) throws java.io.IOException {
        raf.seek(pos);
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = raf.read()) > 0 && sb.length() < 512) sb.append((char) c);
        return sb.toString();
    }

    @Override public void start() {
        File root = environment.getImageFs().getRootDir();
        File tmp = new File(root, "usr/tmp");
        File x11 = new File(tmp, ".X11-unix");
        x11.mkdirs();
        if (!view.awaitCompositor(20000)) throw new IllegalStateException("Kompositor Wayland tidak menyala (Surface tidak valid)");

        if (nativeWayland) {
            // Tema kursor tetap dipasang (XCURSOR_PATH dipakai Wine); Xwayland tidak dijalankan.
            File nativeIcons = WaylandCursorTheme.ensureInstalled(environment.getContext(), root);
            view.setFallbackCursorFile(WaylandCursorTheme.cursorFile(root, "left_ptr"));
            Log.i(TAG, "Wayland native (winewayland.drv): Xwayland dilewati, soket " + new File(tmp, "wayland-0") + " (icons " + nativeIcons + ")");
            return;
        }

        File xwayland = XwaylandInstaller.ensure(environment.getContext(), root);
        if (xwayland == null)
            throw new IllegalStateException("Xwayland bionic tidak ditemukan. Pasang asset xwayland-bionic.tzst (lihat extra/xwayland-bionic)");
        File binDir = xwayland.getParentFile();
        File xkbDir = new File(root, "usr/share/X11/xkb");
        // Tema kursor bawaan (DMZ-White): Winlator tidak membawa tema kursor, tanpa ini Xwayland tidak punya kursor.
        File iconsDir = WaylandCursorTheme.ensureInstalled(environment.getContext(), root);
        view.setFallbackCursorFile(WaylandCursorTheme.cursorFile(root, "left_ptr"));
        new File(x11, "X0").delete();
        new File(tmp, ".X0-lock").delete();

        EnvVars env = new EnvVars();
        env.put("XDG_RUNTIME_DIR", tmp.getPath());
        env.put("WAYLAND_DISPLAY", "wayland-0");
        env.put("TMPDIR", tmp.getPath());
        env.put("HOME", environment.getImageFs().home_path);
        env.put("XKB_BIN_DIR", binDir.getPath());
        env.put("XCURSOR_PATH", iconsDir.getPath());
        env.put("XCURSOR_THEME", WaylandCursorTheme.THEME);
        env.put("XCURSOR_SIZE", String.valueOf(WaylandCursorTheme.DEFAULT_SIZE));
        env.put("PATH", binDir.getPath() + ":" + root.getPath() + "/usr/bin:/system/bin");
        env.put("LD_LIBRARY_PATH", new File(binDir.getParentFile(), "lib").getPath() + ":" + root.getPath() + "/usr/lib:/system/lib64");
        env.put("FONTCONFIG_PATH", root.getPath() + "/usr/etc/fonts");

        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add(xwayland.getPath());
        cmd.add(":0");
        cmd.add("-fullscreen");
        cmd.add("-geometry"); cmd.add(geometry);
        cmd.add("-noreset");
        cmd.add("-ac");
        cmd.add("-nolock");
        cmd.add("-nolisten"); cmd.add("tcp");
        // Diagnosa: daftar ekstensi (DRI3/Present/MIT-SHM/GLX) yang benar-benar aktif muncul di usr/tmp/xwayland.log.
        cmd.add("-verbose"); cmd.add("7");
        cmd.add("-xkbdir"); cmd.add(xkbDir.getPath());
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(tmp);  // xtrans memakai path relatif ".X11-unix/X0" (lihat build.sh)
            for (String kv : env.toStringArray()) {
                int i = kv.indexOf('=');
                if (i > 0) pb.environment().put(kv.substring(0, i), kv.substring(i + 1));
            }
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File(tmp, "xwayland.log"));
            process = pb.start();
        } catch (Exception e) {
            throw new IllegalStateException("Gagal menjalankan Xwayland: " + e.getMessage(), e);
        }
        File sock = new File(x11, "X0");
        long deadline = System.currentTimeMillis() + 15000;
        while (!sock.exists() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            try { process.exitValue(); throw new IllegalStateException("Xwayland berhenti: " + tailLog(new File(tmp, "xwayland.log"))); }
            catch (IllegalThreadStateException running) { /* masih jalan */ }
        }
        if (!sock.exists()) throw new IllegalStateException("Soket X0 Xwayland tidak muncul (usr/tmp/xwayland.log)");
        Log.i(TAG, "Xwayland siap: " + sock);
    }

    private static String tailLog(File log) {
        try {
            String t = new String(java.nio.file.Files.readAllBytes(log.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (t.isEmpty()) return "(xwayland.log kosong)";
            return t.length() > 300 ? t.substring(t.length() - 300) : t;
        } catch (Exception e) {
            return "lihat usr/tmp/xwayland.log";
        }
    }

    @Override public void stop() {
        Process p = process;
        process = null;
        if (p != null) p.destroy();
    }
}
