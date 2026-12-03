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
        pointer.setX(pointer.getX() + dx);
        pointer.setY(pointer.getY() + dy);
        if (getXServerView() instanceof WaylandView)
            ((WaylandView) getXServerView()).moveRelative(dx, dy);
    }
}
