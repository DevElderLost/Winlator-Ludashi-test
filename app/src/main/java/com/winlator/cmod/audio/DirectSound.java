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

    private static native boolean nativeMicStart(String path);
    private static native void nativeMicStop();
    private static native boolean nativeMicSetEnabled(boolean on);
    private static native boolean nativeMicSetMonitor(boolean on);
    private static native long[] nativeMicStats();

    public static synchronized boolean start(String socketPath, int bufferMs) {
        if (!AVAILABLE) return false;
        if (nativeRunning()) nativeStop();
        int buffer = Math.max(10, Math.min(200, bufferMs));
        boolean ok = nativeStart(socketPath, Math.min(30, buffer), buffer);
        Log.i(TAG, "start(" + socketPath + ", buffer " + buffer + " ms) -> " + ok);
        return ok;
    }

    public static synchronized void stop() {
        if (!AVAILABLE) return;
        nativeMicStop();
        if (nativeRunning()) nativeStop();
    }

    /** Server mikrofon (soket yang disambungi plugin ALSA tinymic di Wine). */
    public static synchronized boolean startMic(String socketPath) {
        if (!AVAILABLE) return false;
        boolean ok = nativeMicStart(socketPath);
        Log.i(TAG, "startMic(" + socketPath + ") -> " + ok);
        return ok;
    }

    /** Hidupkan/matikan perekam Android. false bila gagal (mis. izin RECORD_AUDIO belum diberikan). */
    public static synchronized boolean setMicEnabled(boolean on) {
        if (!AVAILABLE) return false;
        try {
            return nativeMicSetEnabled(on);
        } catch (Throwable error) {
            Log.w(TAG, "nativeMicSetEnabled gagal: " + error);
            return false;
        }
    }

    /** Monitor realtime (mik -> speaker/headphone). Hanya bisa saat mik hidup. */
    public static synchronized boolean setMicMonitor(boolean on) {
        if (!AVAILABLE) return false;
        try {
            return nativeMicSetMonitor(on);
        } catch (Throwable error) {
            Log.w(TAG, "nativeMicSetMonitor gagal: " + error);
            return false;
        }
    }

    /** [klien Wine tersambung, mik hidup 0/1, monitor hidup 0/1] */
    public static long[] micStats() {
        if (!AVAILABLE) return new long[3];
        try {
            long[] stats = nativeMicStats();
            return stats != null && stats.length >= 3 ? stats : new long[3];
        } catch (Throwable error) {
            Log.w(TAG, "micStats gagal: " + error);
            return new long[3];
        }
    }

    public static boolean isRunning() {
        return AVAILABLE && nativeRunning();
    }

    /** [klien, underrun server, xrun AAudio, buffer (frame), stream terbuka 0/1] */
    public static long[] stats() {
        return isRunning() ? nativeStats() : new long[5];
    }
}
