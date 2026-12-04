package com.winlator.cmod.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import com.droiddeck.launcher.wayland.WaylandCompositor;
import com.winlator.cmod.core.WaylandCursorTheme;
import com.winlator.cmod.core.XcursorFile;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Menggambar kursor di atas WaylandView. Kompositor hanya menyediakan gambar kursor klien (wl_pointer.set_cursor)
 * dan posisinya lewat nativeCursorSnapshot/nativeCursorPosition; kursornya sendiri harus digambar oleh aplikasi.
 * Selama klien belum memasang kursor, dipakai DMZ-White (left_ptr) dari tema bawaan.
 * Tidak menangkap sentuhan: input tetap sampai ke TouchpadView di bawahnya/atasnya.
 */
final class WaylandCursorOverlay extends View implements Choreographer.FrameCallback {
    private static final String TAG = "WaylandCursor";

    private final WaylandView host;
    private final int[] snap = new int[WaylandCompositor.CURSOR_BUF_INTS];
    private final int[] pos = new int[2];
    private final int[] scene = new int[2];
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private Bitmap clientBmp, fallbackBmp;
    private int clientHotX, clientHotY, fallbackHotX, fallbackHotY;
    private int clientSerial = -1;
    private boolean clientSet, clientHidden;
    private int posX = Integer.MIN_VALUE, posY, sceneW, sceneH;
    private boolean lastFullscreen, lastVisible, fallbackFailedLogged, running;
    private long nextFallbackTryMs;

    WaylandCursorOverlay(Context context, WaylandView host) {
        super(context);
        this.host = host;
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** Aman dipanggil dari thread mana pun: callback berikutnya berhenti sendiri (doFrame tidak memposting ulang). */
    void stop() { running = false; }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        Choreographer.getInstance().removeFrameCallback(this);
        super.onDetachedFromWindow();
    }

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        if (host.isCompositorReady() && poll()) invalidate();
        Choreographer.getInstance().postFrameCallback(this);
    }

    /** @return true bila ada yang berubah sehingga perlu digambar ulang. */
    private boolean poll() {
        boolean changed = false;

        int serial = WaylandCompositor.nativeCursorSerial();
        if (serial != clientSerial) {
            clientSerial = serial;
            loadClientCursor();
            changed = true;
        }
        if (WaylandCompositor.nativeCursorPosition(pos) >= 2 && (pos[0] != posX || pos[1] != posY)) {
            posX = pos[0];
            posY = pos[1];
            changed = true;
        }
        int sw = 0, sh = 0;
        if (WaylandCompositor.nativeSceneSize(scene) >= 2) { sw = scene[0]; sh = scene[1]; }
        if (sw != sceneW || sh != sceneH) { sceneW = sw; sceneH = sh; changed = true; }

        boolean fullscreen = host.isFullscreen(), visible = host.isCursorVisible();
        if (fullscreen != lastFullscreen || visible != lastVisible) {
            lastFullscreen = fullscreen;
            lastVisible = visible;
            changed = true;
        }
        if (visible && fallbackBmp == null && loadFallbackCursor()) changed = true;
        return changed;
    }

    private void loadClientCursor() {
        clientBmp = null;
        clientSet = false;
        clientHidden = false;
        int n = WaylandCompositor.nativeCursorSnapshot(snap);
        if (n < 6 || snap[0] == 0) return;           // klien belum memasang kursor
        clientSet = true;
        clientHidden = snap[1] != 0;
        int w = snap[2], h = snap[3];
        if (clientHidden || w <= 0 || h <= 0 || w > 256 || h > 256 || n < 6 + w * h) return;
        clientHotX = snap[4];
        clientHotY = snap[5];
        clientBmp = toBitmap(snap, 6, w, h);
    }

    private boolean loadFallbackCursor() {
        long now = SystemClock.uptimeMillis();
        if (now < nextFallbackTryMs) return false;
        nextFallbackTryMs = now + 1000;
        File f = host.getFallbackCursorFile();
        if (f == null || !f.isFile()) return false;
        try {
            XcursorFile c = XcursorFile.load(f, WaylandCursorTheme.DEFAULT_SIZE);
            fallbackBmp = toBitmap(c.pixels, 0, c.width, c.height);
            fallbackHotX = c.hotX;
            fallbackHotY = c.hotY;
            return true;
        } catch (Exception e) {
            if (!fallbackFailedLogged) { fallbackFailedLogged = true; Log.w(TAG, "kursor DMZ gagal dimuat: " + e); }
            return false;
        }
    }

    /** ARGB32 premultiplied (urutan wl_shm/Xcursor) -> Bitmap ARGB_8888 premultiplied, tanpa konversi alfa. */
    private static Bitmap toBitmap(int[] src, int off, int w, int h) {
        ByteBuffer bb = ByteBuffer.allocate(w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < w * h; i++) {
            int c = src[off + i];
            // memori Android RGBA_8888: byte R,G,B,A  == int little-endian A<<24 | B<<16 | G<<8 | R
            bb.putInt((c & 0xFF000000) | ((c & 0xFF) << 16) | (c & 0xFF00) | ((c >> 16) & 0xFF));
        }
        bb.rewind();
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.copyPixelsFromBuffer(bb);
        return bmp;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!host.isCursorVisible() || posX == Integer.MIN_VALUE) return;

        Bitmap bmp = null;
        int hx = 0, hy = 0;
        if (clientSet) {
            if (clientHidden) return;                // klien meminta tanpa kursor
            bmp = clientBmp;
            hx = clientHotX;
            hy = clientHotY;
        }
        if (bmp == null) { bmp = fallbackBmp; hx = fallbackHotX; hy = fallbackHotY; }
        if (bmp == null) return;

        float vw = getWidth(), vh = getHeight();
        float sw = sceneW > 0 ? sceneW : host.getSceneWidth();
        float sh = sceneH > 0 ? sceneH : host.getSceneHeight();
        if (vw <= 0 || vh <= 0 || sw <= 0 || sh <= 0) return;

        // Sama dengan penskalaan kompositor (nativeSetScaleMode): stretch mengisi layar, selain itu letterbox di tengah.
        float sx, sy, ox, oy;
        if (host.isFullscreen()) {
            sx = vw / sw; sy = vh / sh; ox = 0; oy = 0;
        } else {
            float a = Math.min(vw / sw, vh / sh);
            sx = a; sy = a; ox = (vw - sw * a) * 0.5f; oy = (vh - sh * a) * 0.5f;
        }
        float x = ox + (posX / 16f) * sx, y = oy + (posY / 16f) * sy;
        float s = Math.min(sx, sy);                  // kursor tidak ikut melar saat stretch

        canvas.save();
        canvas.translate(x, y);
        canvas.scale(s, s);
        canvas.drawBitmap(bmp, -hx, -hy, paint);
        canvas.restore();
    }
}
