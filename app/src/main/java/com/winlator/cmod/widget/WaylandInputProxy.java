package com.winlator.cmod.widget;

import com.winlator.cmod.core.KeyValueSet;
import com.winlator.cmod.xserver.ScreenInfo;
import com.winlator.cmod.xserver.XServer;

/** Status input UI saja untuk Display Server Wayland; tidak ada konektor X11 Java. Input diteruskan ke kompositor oleh WaylandView. */
public final class WaylandInputProxy extends XServer {
    public WaylandInputProxy(ScreenInfo info, KeyValueSet config) {
        super(info, "egl", config);
    }

    @Override public void setRelativeMouseMovement(boolean enabled) {
        super.setRelativeMouseMovement(enabled);
        cursorLocker.setEnabled(false);
    }

    @Override public void injectPointerMoveDelta(int dx, int dy) {
        if (isMouseDisabled()) return;
        // Pointer Java dijepit ke layar (dulu tidak dijepit sehingga bisa jauh di luar layar dan klik berikutnya
        // melompat ke tepi scene). Delta penuh tetap dikirim ke kompositor: game dengan pointer lock butuh itu.
        pointer.setX(Math.max(0, Math.min(screenInfo.width - 1, pointer.getX() + dx)));
        pointer.setY(Math.max(0, Math.min(screenInfo.height - 1, pointer.getY() + dy)));
        if (getXServerView() instanceof WaylandView)
            ((WaylandView) getXServerView()).moveRelative(dx, dy);
    }
}
