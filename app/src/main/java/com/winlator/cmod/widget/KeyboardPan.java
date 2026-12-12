package com.winlator.cmod.widget;

import android.view.Choreographer;

import com.winlator.cmod.droiddeck.DDController;
import com.winlator.cmod.xserver.XServer;

/**
 * Menggeser tampilan ke atas selama keyboard PC di layar muncul, lalu mengikuti kursor
 * (port KeyboardPan.kt dari Tiny Computer). Rentang geser 0 .. -tinggi keyboard.
 * Tampilan ditahan selama jari menyentuh langsung, supaya kursor tidak lari dari jari.
 */
public final class KeyboardPan implements Choreographer.FrameCallback {
    private static final float MAX_PAN_FRACTION = 0.8f;
    private static final float SMOOTH = 0.35f;
    private static final float SNAP_PX = 0.5f;

    private final XServerRendererView view;
    private final XServer xServer;
    private final TouchpadView touchpad;
    private boolean running, tracked;
    private float panY, applied, target;
    private int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;

    public KeyboardPan(XServerRendererView view, XServer xServer, TouchpadView touchpad) {
        this.view = view;
        this.xServer = xServer;
        this.touchpad = touchpad;
    }

    public void start() {
        if (running) return;
        running = true;
        Choreographer.getInstance().postFrameCallback(this);
    }

    /** Berhenti dan kembalikan tampilan ke posisi semula. */
    public void stop() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
        tracked = false;
        target = panY = 0f;
        apply();
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) return;
        step();
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void step() {
        float kb = DDController.getKeyboardHeight();
        if (kb <= 0f && panY == 0f && target == 0f) {
            tracked = false;
            return;
        }
        float vw = view.getWidth(), vh = view.getHeight();
        int sw = xServer.screenInfo.width, sh = xServer.screenInfo.height;
        float limit = Math.min(kb, vh * MAX_PAN_FRACTION);
        if (limit <= 0f || vw <= 0f || sw <= 0 || sh <= 0) {
            target = 0f;
            tracked = false;
        } else {
            int x = xServer.pointer.getX(), y = xServer.pointer.getY();
            boolean changed = x != lastX || y != lastY;
            lastX = x;
            lastY = y;
            if (!touchpad.isDirectContact() && (!tracked || changed)) {
                float scale = Math.min(vw / sw, vh / sh);
                float cy = view.isFullscreen() ? y * vh / sh : (vh - sh * scale) / 2f + y * scale;
                // kursor di tengah area di atas keyboard
                target = Math.max(-limit, Math.min(0f, (vh - kb) / 2f - cy));
                tracked = true;
            }
        }
        float d = target - panY;
        panY = Math.abs(d) < SNAP_PX ? target : panY + d * SMOOTH;
        apply();
    }

    private void apply() {
        if (panY == applied) return;
        applied = panY;
        view.setTranslationY(panY);
        touchpad.setPanY(panY);
    }
}
