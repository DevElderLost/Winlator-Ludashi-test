package com.winlator.cmod.audio;

import android.util.Log;

/**
 * Server audio native "Direct Sound (Android)": menerima PCM dari plugin ALSA tinyaudio di dalam Wine lewat soket unix
 * lalu memutarnya lewat AAudio, tanpa PulseAudio. Implementasi ada di cpp/directsound (diport dari tiny_computer).
 */
public final class DirectSound {
    private static final String TAG = "DirectSound";

    public static final boolean AVAILABLE = load();

    private static boolean load() {
        try {
            System.loadLibrary("directsound");
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "libdirectsound.so tidak termuat: " + error.getMessage());
            return false;
        }
    }

    private DirectSound() {}

    private static native boolean nativeStart(String path, int prefillMs, int bufferMs);
    private static native void nativeStop();
    private static native boolean nativeRunning();
    private static native long[] nativeStats();

    public static synchronized boolean start(String socketPath, int bufferMs) {
        if (!AVAILABLE) return false;
        if (nativeRunning()) nativeStop();
        int buffer = Math.max(10, Math.min(200, bufferMs));
        boolean ok = nativeStart(socketPath, Math.min(30, buffer), buffer);
        Log.i(TAG, "start(" + socketPath + ", buffer " + buffer + " ms) -> " + ok);
        return ok;
    }

    public static synchronized void stop() {
        if (AVAILABLE && nativeRunning()) nativeStop();
    }

    public static boolean isRunning() {
        return AVAILABLE && nativeRunning();
    }

    /** [klien, underrun server, xrun AAudio, buffer (frame), stream terbuka 0/1] */
    public static long[] stats() {
        return isRunning() ? nativeStats() : new long[5];
    }
}
