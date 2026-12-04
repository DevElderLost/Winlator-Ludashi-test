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
        xServer.pointer.removeOnPointerMotionListener(this);
        xServer.keyboard.removeOnKeyboardListener(this);
        CompositorHost.INSTANCE.detach(null);
    }

    // ── Input ──
    /**
     * Koordinat input Winlator ada di ruang sesi (screenInfo); kompositor memakai ukuran scene yang sedang digambar
     * (tanpa desktop = jendela terbesar, mis. 960x544), jadi koordinat diskalakan dulu ke ukuran scene.
     */
    private void sendSceneMotion(int x, int y) {
        int sw = xServer.screenInfo.width, sh = xServer.screenInfo.height;
        int[] size = new int[2];
        if (sw > 0 && sh > 0 && WaylandCompositor.nativeSceneSize(size) >= 2 && size[0] > 0 && size[1] > 0
                && (size[0] != sw || size[1] != sh)) {
            x = Math.max(0, Math.min(size[0] - 1, Math.round(x * (size[0] / (float) sw))));
            y = Math.max(0, Math.min(size[1] - 1, Math.round(y * (size[1] / (float) sh))));
        }
        WaylandCompositor.nativeSendSceneInput(SCENE_MOTION, x, y);
    }
    @Override public void onPointerMove(short x, short y) { sendSceneMotion(x, y); }
    public void warpPointer(int x, int y) { sendSceneMotion(x, y); }
    public void moveRelative(int dx, int dy) { WaylandCompositor.sendPointerDelta(dx, dy); }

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
            // Samakan pointer kompositor dengan pointer Java tepat sebelum klik: klik jatuh di posisi kursor,
            // bukan di posisi lama kompositor. Log membantu melacak bila posisinya masih salah.
            short px = xServer.pointer.getX(), py = xServer.pointer.getY();
            android.util.Log.d(TAG, "button press " + b + " at pointer " + px + "," + py +
                    " (screen " + xServer.screenInfo.width + "x" + xServer.screenInfo.height +
                    ", relative=" + xServer.isRelativeMouseMovement() + ")");
            sendSceneMotion(px, py);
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
    @Override public void setUnviewableWMClasses(String... classes) {}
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
