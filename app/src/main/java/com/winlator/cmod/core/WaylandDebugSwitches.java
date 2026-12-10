package com.winlator.cmod.core;

import android.util.Log;

import com.droiddeck.launcher.wayland.WaylandCompositor;

import java.io.File;
import java.io.IOException;

/**
 * The two A/B switches of the Wayland compositor, set per container / shortcut (extras
 * "waylandNoZeroCopy" and "waylandSyncPresent", "1" = on):
 *
 *  - No Zero-Copy: games are drawn through the compositor's own copy instead of on the display layer;
 *  - Sync Present: the frame ring is off, every scene waits for the GPU (the behaviour before the ring).
 *
 * A file dropped by hand into the runtime directory (usr/tmp) does not survive: the activity empties that
 * folder at every launch, and the compositor outlives sessions, so it would only be read once. The
 * switches are therefore applied directly to the running compositor at each launch. The marker files
 * (no-zero-copy, sync-present) are still written or removed to mirror the switches - the compositor
 * reads them when it starts - and the launch code keeps them when it empties usr/tmp.
 */
public final class WaylandDebugSwitches {
    private static final String TAG = "WaylandDebugSwitches";

    public static final String KEY_NO_ZERO_COPY = "waylandNoZeroCopy";
    public static final String KEY_SYNC_PRESENT = "waylandSyncPresent";
    public static final String FILE_NO_ZERO_COPY = "no-zero-copy";
    public static final String FILE_SYNC_PRESENT = "sync-present";

    private WaylandDebugSwitches() {}

    public static boolean isOn(String extra) {
        return "1".equals(extra);
    }

    /** Mirror the switches into the runtime directory and apply them to the running compositor. */
    public static void apply(File runtimeDir, boolean noZeroCopy, boolean syncPresent) {
        if (runtimeDir != null) {
            mirror(new File(runtimeDir, FILE_NO_ZERO_COPY), noZeroCopy);
            mirror(new File(runtimeDir, FILE_SYNC_PRESENT), syncPresent);
        }
        try {
            WaylandCompositor.nativeSetZeroCopy(!noZeroCopy);
            WaylandCompositor.nativeSetSyncPresent(syncPresent);
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "compositor library not loaded, switches not applied: " + e.getMessage());
        }
        Log.i(TAG, "No Zero-Copy " + (noZeroCopy ? "on" : "off") + ", Sync Present " + (syncPresent ? "on" : "off"));
    }

    private static void mirror(File flag, boolean on) {
        try {
            if (on) {
                if (!flag.exists() && !flag.createNewFile()) Log.w(TAG, "cannot create " + flag);
            } else if (flag.exists() && !flag.delete()) {
                Log.w(TAG, "cannot delete " + flag);
            }
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "cannot update " + flag + ": " + e.getMessage());
        }
    }
}
