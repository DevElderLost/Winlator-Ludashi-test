package com.winlator.cmod.xenvironment.components;

import android.util.Log;

import com.winlator.cmod.core.EnvVars;
import com.winlator.cmod.core.WaylandCursorTheme;
import com.winlator.cmod.core.XwaylandInstaller;
import com.winlator.cmod.widget.WaylandView;
import com.winlator.cmod.xenvironment.EnvironmentComponent;

import java.io.File;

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
