package com.winlator.cmod.widget;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

import com.droiddeck.launcher.session.SessionState;
import com.droiddeck.launcher.wayland.CompositorHost;
import com.droiddeck.launcher.wayland.WaylandCompositor;
import com.winlator.cmod.renderer.GPUImage;
import com.winlator.cmod.xserver.Drawable;
import com.winlator.cmod.xserver.Keyboard;
import com.winlator.cmod.xserver.Pointer;
import com.winlator.cmod.xserver.Window;
import com.winlator.cmod.xserver.XServer;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Display Server "Wayland": kompositor Wayland tertanam (port tiny_computer) menampilkan Xwayland ke Surface.
 * Input Winlator (sentuh/touchpad/mouse/keyboard/gamepad-ke-keyboard) diteruskan ke kompositor dalam piksel scene.
 */
public final class WaylandView extends XServerRendererView implements SurfaceHolder.Callback,
        Pointer.OnPointerMotionListener, Keyboard.OnKeyboardListener {
    private static final String TAG = "WaylandView";
    private static final int SCENE_MOTION = 2, SCENE_BUTTON = 3, SCENE_WHEEL = 4;
    private static final int BTN_LEFT = 0x110, BTN_RIGHT = 0x111, BTN_MIDDLE = 0x112;

    private final String xdgRuntimeDir;
    private final String driverPath, libraryName, nativeLibDir;
    private final CountDownLatch compositorReady = new CountDownLatch(1);
    private volatile boolean destroyed, firstFrame;
    // Mode skala kompositor (Container.FULLSCREEN_*): OFF=0, FIT=1, STRETCH=2; perataan tengah=0.
    private static final int FS_FIT = 1, FS_STRETCH = 2, ALIGN_CENTER = 0;
    private boolean fullscreen;
    private volatile boolean cursorVisible;
    private WaylandCursorOverlay cursorOverlay;
    private volatile File fallbackCursorFile;
    private int fpsLimit;
    private float zoom = 1f;
    private Runnable readyCallback;
    private final Runnable firstFrameListener;
    // Saat program mengunci pointer lalu melepasnya, pointer Java disamakan ke posisi kompositor (tanpa mengirim gerakan).
    private final WaylandCompositor.PointerLockListener pointerLockListener = (locked, x, y) -> {
        if (locked || destroyed) return;
        float[] p = new float[2];
        if (!sceneToScreen(x, y, p)) return;
        final int sx = Math.round(p[0]), sy = Math.round(p[1]);
        post(() -> {
            xServer.pointer.setX(sx);
            xServer.pointer.setY(sy);
        });
    };

    public WaylandView(Context context, XServer inputProxy, String xdgRuntimeDir,
                       String driverPath, String libraryName, String nativeLibDir) {
        super(context, inputProxy);
        this.xdgRuntimeDir = xdgRuntimeDir;
        this.driverPath = driverPath == null ? "" : driverPath;
        this.libraryName = libraryName == null ? "" : libraryName;
        this.nativeLibDir = nativeLibDir;
        inputProxy.setXServerView(this);
        inputProxy.cursorLocker.setEnabled(false);
        inputProxy.pointer.addOnPointerMotionListener(this);
        inputProxy.keyboard.addOnKeyboardListener(this);
        setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        extractKeymap(context);
        firstFrameListener = () -> post(() -> {
            firstFrame = true;
            if (readyCallback != null) readyCallback.run();
        });
        WaylandCompositor.setFirstFrameListener(firstFrameListener);
        WaylandCompositor.setPointerLockListener(pointerLockListener);
        getHolder().addCallback(this);
    }

    private void extractKeymap(Context context) {
        try {
            File dir = new File(xdgRuntimeDir);
            dir.mkdirs();
            try (InputStream in = context.getAssets().open("wayland/keymap.xkb");
                 OutputStream out = new java.io.FileOutputStream(new File(dir, "keymap.xkb"))) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } catch (Exception e) {
            android.util.Log.e(TAG, "keymap.xkb", e);
        }
    }

    /** Menunggu kompositor menyala (butuh Surface valid); dipanggil dari thread lingkungan sebelum Xwayland dijalankan. */
    public boolean awaitCompositor(long timeoutMs) {
        try { return compositorReady.await(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    public synchronized void setReadyCallback(Runnable cb) {
        readyCallback = cb;
        if (firstFrame && cb != null) cb.run();
    }

    private float refreshRate() {
        Display d = getDisplay();
        if (d == null) {
            DisplayManager dm = (DisplayManager) getContext().getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) d = dm.getDisplay(Display.DEFAULT_DISPLAY);
        }
        return d != null ? d.getRefreshRate() : 60f;
    }

    // ── Surface ──
    @Override public void surfaceCreated(SurfaceHolder holder) {}
    @Override public synchronized void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        viewTransformation.update(w, h, xServer.screenInfo.width, xServer.screenInfo.height);
        if (destroyed) return;
        Surface surface = holder.getSurface();
        if (!surface.isValid()) return;
        SessionState.running = false;  // ukuran output sesi baru ditetapkan dari screenInfo
        boolean started = CompositorHost.INSTANCE.startOrAttach(surface, xdgRuntimeDir, driverPath, libraryName,
                nativeLibDir, xServer.screenInfo.width, xServer.screenInfo.height, refreshRate(), fpsLimit);
        SessionState.running = true;
        android.util.Log.i(TAG, "compositor " + (started ? "started" : "attached") + " " +
                xServer.screenInfo.width + "x" + xServer.screenInfo.height);
        compositorReady.countDown();
        applyScaleMode();
    }
    @Override public synchronized void surfaceDestroyed(SurfaceHolder holder) {
        CompositorHost.INSTANCE.detach(holder.getSurface());
    }

    @Override public void onPause() {}
    @Override public void onResume() {}
    @Override public void onDestroy() { close(); }
    @Override public void forceCleanup() { close(); }
    public synchronized void close() {
        if (destroyed) return;
        destroyed = true;
        SessionState.running = false;
        if (cursorOverlay != null) cursorOverlay.stop();
        WaylandCompositor.clearFirstFrameListener(firstFrameListener);
        WaylandCompositor.clearPointerLockListener(pointerLockListener);
        xServer.pointer.removeOnPointerMotionListener(this);
        xServer.keyboard.removeOnKeyboardListener(this);
        CompositorHost.INSTANCE.detach(null);
    }

    // ── Input ──
    /**
     * Geometri pemetaan: g = {view W, view H, screenInfo W, screenInfo H, scene W, scene H}.
     * screenInfo = ruang koordinat input Winlator; scene = ukuran yang sedang digambar kompositor
     * (tanpa desktop = jendela terbesar, mis. 960x544). Keduanya bisa beda ukuran DAN beda rasio.
     */
    private boolean geometry(float[] g) {
        int sw = xServer.screenInfo.width, sh = xServer.screenInfo.height;
        float vw = getWidth(), vh = getHeight();
        if (sw <= 0 || sh <= 0 || vw <= 0 || vh <= 0) return false;
        int[] size = new int[2];
        int cw = sw, ch = sh;
        if (WaylandCompositor.nativeSceneSize(size) >= 2 && size[0] > 0 && size[1] > 0) { cw = size[0]; ch = size[1]; }
        g[0] = vw; g[1] = vh; g[2] = sw; g[3] = sh; g[4] = cw; g[5] = ch;
        return true;
    }

    /**
     * screenInfo -> piksel scene. Dua langkah yang sama persis dengan yang dipakai di layar:
     * (1) screenInfo -> piksel view (TouchpadView.updateXform), (2) piksel view -> scene (kebalikan skala
     * kompositor / WaylandCursorOverlay). Dengan begitu titik yang disentuh = titik tempat kursor digambar,
     * walaupun rasio scene beda dengan rasio screenInfo (sebelumnya hanya diskalakan per sumbu).
     */
    private boolean screenToScene(float x, float y, float[] out) {
        float[] g = new float[6];
        if (!geometry(g)) return false;
        float vw = g[0], vh = g[1], sw = g[2], sh = g[3], cw = g[4], ch = g[5];
        float vx, vy;
        if (fullscreen) { vx = x * vw / sw; vy = y * vh / sh; }
        else {
            float a = Math.min(vw / sw, vh / sh);
            vx = (vw - sw * a) * 0.5f + x * a;
            vy = (vh - sh * a) * 0.5f + y * a;
        }
        float cx, cy;
        if (fullscreen) { cx = vx * cw / vw; cy = vy * ch / vh; }
        else {
            float a = Math.min(vw / cw, vh / ch);
            cx = (vx - (vw - cw * a) * 0.5f) / a;
            cy = (vy - (vh - ch * a) * 0.5f) / a;
        }
        out[0] = Math.max(0f, Math.min(cw - 1, cx));
        out[1] = Math.max(0f, Math.min(ch - 1, cy));
        return true;
    }

    /** Kebalikan {@link #screenToScene}: piksel scene -> screenInfo (dipakai saat pointer lock berakhir). */
    private boolean sceneToScreen(float cx, float cy, float[] out) {
        float[] g = new float[6];
        if (!geometry(g)) return false;
        float vw = g[0], vh = g[1], sw = g[2], sh = g[3], cw = g[4], ch = g[5];
        float vx, vy;
        if (fullscreen) { vx = cx * vw / cw; vy = cy * vh / ch; }
        else {
            float a = Math.min(vw / cw, vh / ch);
            vx = (vw - cw * a) * 0.5f + cx * a;
            vy = (vh - ch * a) * 0.5f + cy * a;
        }
        float x, y;
        if (fullscreen) { x = vx * sw / vw; y = vy * sh / vh; }
        else {
            float a = Math.min(vw / sw, vh / sh);
            x = (vx - (vw - sw * a) * 0.5f) / a;
            y = (vy - (vh - sh * a) * 0.5f) / a;
        }
        out[0] = Math.max(0f, Math.min(sw - 1, x));
        out[1] = Math.max(0f, Math.min(sh - 1, y));
        return true;
    }

    private void sendSceneMotion(int x, int y) {
        float[] p = new float[2];
        if (screenToScene(x, y, p)) WaylandCompositor.nativeSendSceneInput(SCENE_MOTION, Math.round(p[0]), Math.round(p[1]));
        else WaylandCompositor.nativeSendSceneInput(SCENE_MOTION, x, y);
    }
    @Override public void onPointerMove(short x, short y) { sendSceneMotion(x, y); }
    public void warpPointer(int x, int y) { sendSceneMotion(x, y); }

    /**
     * Delta trackpad/relative dalam piksel screenInfo -> piksel scene (faktor skala yang sama dengan
     * screenToScene), supaya kursor kompositor bergerak sejauh yang digerakkan jari. Sebelumnya delta
     * dikirim mentah (1:1) sementara posisi absolut diskalakan, sehingga keduanya makin menyimpang.
     */
    public void moveRelative(int dx, int dy) {
        float[] g = new float[6];
        float kx = 1f, ky = 1f;
        if (geometry(g)) {
            float vw = g[0], vh = g[1], sw = g[2], sh = g[3], cw = g[4], ch = g[5];
            if (fullscreen) { kx = cw / sw; ky = ch / sh; }
            else {
                float k = Math.min(vw / sw, vh / sh) / Math.min(vw / cw, vh / ch);
                kx = k; ky = k;
            }
        }
        WaylandCompositor.sendPointerDelta(dx * kx, dy * ky);
    }

    private static int evdevButton(Pointer.Button b) {
        switch (b) {
            case BUTTON_LEFT: return BTN_LEFT;
            case BUTTON_RIGHT: return BTN_RIGHT;
            case BUTTON_MIDDLE: return BTN_MIDDLE;
            default: return 0;
        }
    }
    @Override public void onPointerButtonPress(Pointer.Button b) {
        int code = evdevButton(b);
        if (code != 0) {
            // Klik jatuh di posisi pointer kompositor SAAT INI. Pointer itu sudah disinkronkan oleh jalur
            // absolut (onPointerMove) dan jalur delta (moveRelative), jadi tidak ada lagi warp ke pointer Java
            // di sini: pointer Java (ruang screenInfo, bisa menyimpang) dulu di-warp ke kompositor tepat sebelum
            // klik, yang membuat kursor melompat dan, saat pointer lock aktif, menjadi gerakan relatif palsu.
            android.util.Log.d(TAG, "button press " + b + " (screen " + xServer.screenInfo.width + "x" +
                    xServer.screenInfo.height + ", relative=" + xServer.isRelativeMouseMovement() + ")");
            WaylandCompositor.nativeSendSceneInput(SCENE_BUTTON, code, 1);
        }
        else if (b == Pointer.Button.BUTTON_SCROLL_UP) WaylandCompositor.nativeSendSceneInput(SCENE_WHEEL, -1, 0);
        else if (b == Pointer.Button.BUTTON_SCROLL_DOWN) WaylandCompositor.nativeSendSceneInput(SCENE_WHEEL, 1, 0);
    }
    @Override public void onPointerButtonRelease(Pointer.Button b) {
        int code = evdevButton(b);
        if (code != 0) WaylandCompositor.nativeSendSceneInput(SCENE_BUTTON, code, 0);
    }
    // Keycode X11 = evdev + 8
    @Override public void onKeyPress(byte code, int keysym) { WaylandCompositor.nativeSendKey((code & 255) - 8, 1); }
    @Override public void onKeyRelease(byte code) { WaylandCompositor.nativeSendKey((code & 255) - 8, 0); }

    // ── XServerRendererView ──
    @Override public void toggleFullscreen() {
        fullscreen = !fullscreen;
        applyScaleMode();
    }
    @Override public boolean isFullscreen() { return fullscreen; }
    @Override public void setCursorVisible(boolean v) { cursorVisible = v; }
    boolean isCursorVisible() { return cursorVisible; }
    boolean isCompositorReady() { return compositorReady.getCount() == 0; }
    int getSceneWidth() { return xServer.screenInfo.width; }
    int getSceneHeight() { return xServer.screenInfo.height; }
    File getFallbackCursorFile() { return fallbackCursorFile; }
    public void setFallbackCursorFile(File f) { fallbackCursorFile = f; }

    /** Kompositor secara bawaan men-stretch scene ke seluruh layar; ikuti setelan Winlator: stretch hanya bila "fullscreen stretched" aktif, selain itu fit (letterbox). */
    private void applyScaleMode() {
        if (!isCompositorReady()) return;   // surfaceChanged memanggilnya lagi setelah kompositor menyala
        WaylandCompositor.nativeSetScaleMode(fullscreen ? FS_STRETCH : FS_FIT, ALIGN_CENTER);
    }

    // Overlay kursor ditempel tepat di atas view ini (di bawah TouchpadView dan kontrol lain).
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(this::attachCursorOverlay);
    }
    private void attachCursorOverlay() {
        if (destroyed) return;
        ViewParent parent = getParent();
        if (!(parent instanceof ViewGroup)) return;
        if (cursorOverlay == null) cursorOverlay = new WaylandCursorOverlay(getContext(), this);
        if (cursorOverlay.getParent() != null) return;
        ViewGroup group = (ViewGroup) parent;
        group.addView(cursorOverlay, group.indexOfChild(this) + 1, new FrameLayout.LayoutParams(-1, -1));
    }
    @Override public void setScreenOffsetYRelativeToCursor(boolean r) {}
    @Override public void setMagnifierZoom(float z) { zoom = Float.isFinite(z) ? Math.max(1f, Math.min(3f, z)) : 1f; }
    @Override public float getMagnifierZoom() { return zoom; }
    /**
     * The X11 renderers skip every window whose WM class contains one of these names; XServerDisplayActivity
     * passes "explorer.exe" for a game launched from a Shortcut, so only the game's own window is drawn - no
     * desktop wallpaper, no taskbar. Wayland has no WM class: the compositor tells Wine's shell by the
     * client's process name (explorer.exe) and, with the hide switch on, draws none of its windows nor the
     * wallpaper (compositor.c, g_hide_shell). An empty list (or none naming explorer.exe) shows the shell again.
     */
    @Override public void setUnviewableWMClasses(String... classes) {
        boolean hide = false;
        if (classes != null) {
            for (String c : classes) {
                if (c != null && c.contains("explorer.exe")) { hide = true; break; }
            }
        }
        try {
            WaylandCompositor.nativeSetHideShell(hide);
        } catch (UnsatisfiedLinkError e) {
            android.util.Log.w("WaylandView", "nativeSetHideShell unavailable: " + e.getMessage());
        }
    }
    @Override public void addDirectContent(int w, Drawable d, GPUImage i) {}
    @Override public void nativeRemoveDirectContent(int w, int p) {}
    @Override public void nativeSetCompositeRedirected(int w, boolean r) {}
    @Override public void nativeCompositeRedirect(int s, int d, short x, short y) {}
    @Override public void onUpdateWindowContentDirect(Window w, Drawable d) {}
    @Override public void onUpdateWindowContentDirect(Window w, Drawable d, short x, short y) {}
    @Override public void requestRender() {}
    @Override public void queueEvent(Runnable action) { post(action); }
    @Override public void onSurfaceChanged(int w, int h) {
        viewTransformation.update(w, h, xServer.screenInfo.width, xServer.screenInfo.height);
    }
    @Override public void setFpsWindowId(int id) {}
    @Override public void setPipMode(boolean pip) {}
    @Override public void setFrameRating(Object rating) {}
    @Override public void setFpsLimit(int fps) {
        fpsLimit = Math.max(0, fps);
        WaylandCompositor.nativeSetFpsLimit(fpsLimit);
    }
    @Override public int getFpsLimit() { return fpsLimit; }
}
