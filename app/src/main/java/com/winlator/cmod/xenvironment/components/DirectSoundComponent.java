package com.winlator.cmod.xenvironment.components;

import android.content.Context;
import android.util.Log;

import com.winlator.cmod.audio.DirectSound;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.xconnector.UnixSocketConfig;
import com.winlator.cmod.xenvironment.EnvironmentComponent;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * Driver audio "Direct Sound (Android)". Wine tetap memakai winealsa.drv, tetapi perangkat ALSA "default"-nya adalah
 * plugin tinyaudio (asset directsound/libasound_module_pcm_tinyaudio.so, dibuild di CI) yang mengirim PCM ke server
 * AAudio di aplikasi ini. Konfigurasi ALSA khusus ditulis ke filesDir/directsound dan dipasang lewat ALSA_CONFIG_PATH,
 * sehingga imagefs tidak perlu diubah.
 */
public class DirectSoundComponent extends EnvironmentComponent {
    private static final String TAG = "DirectSound";
    public static final String PLUGIN_ASSET = "directsound/libasound_module_pcm_tinyaudio.so";
    public static final String PLUGIN_NAME = "libasound_module_pcm_tinyaudio.so";

    private final UnixSocketConfig socketConfig;
    private final UnixSocketConfig micSocketConfig;
    private final int bufferMs;

    public DirectSoundComponent(UnixSocketConfig socketConfig, UnixSocketConfig micSocketConfig, int bufferMs) {
        this.socketConfig = socketConfig;
        this.micSocketConfig = micSocketConfig;
        this.bufferMs = bufferMs;
    }

    /**
     * Mengekstrak plugin dan menulis asound.conf. Mengembalikan berkas konfigurasi, atau null bila Direct Sound tidak bisa
     * dipakai (asset plugin tidak ada / libdirectsound.so tidak termuat) sehingga pemanggil harus jatuh ke ALSA biasa.
     */
    public static File prepare(Context context, String socketPath, String micSocketPath) {
        if (!DirectSound.AVAILABLE) {
            Log.e(TAG, "libdirectsound.so tidak termuat");
            return null;
        }
        File dir = new File(context.getFilesDir(), "directsound");
        dir.mkdirs();
        File plugin = new File(dir, PLUGIN_NAME);
        try (InputStream input = context.getAssets().open(PLUGIN_ASSET)) {
            File tmp = new File(dir, PLUGIN_NAME + ".tmp");
            Files.copy(input, tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            FileUtils.chmod(tmp, 0755);
            Files.move(tmp.toPath(), plugin.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            Log.e(TAG, "Plugin ALSA tinyaudio tidak ada di APK (" + PLUGIN_ASSET + "): " + error.getMessage());
            return null;
        }

        File conf = new File(dir, "asound.conf");
        FileUtils.writeString(conf, String.join("\n",
                "# Dibuat otomatis oleh Winlator (Direct Sound / Android). Jangan diedit.",
                "defaults.namehint.showall off",
                "defaults.namehint.basic on",
                "defaults.namehint.extended off",
                "pcm_type.tinyaudio {",
                "    lib \"" + plugin.getAbsolutePath() + "\"",
                "}",
                "pcm.winlator_direct_raw {",
                "    type tinyaudio",
                "    socket \"" + socketPath + "\"",
                "}",
                "pcm_type.tinymic {",
                "    lib \"" + plugin.getAbsolutePath() + "\"",
                "}",
                "pcm.winlator_mic_raw {",
                "    type tinymic",
                "    socket \"" + micSocketPath + "\"",
                "}",
                // plug: konversi rate/channel/format. Mik asli: S16 mono 48 kHz.
                "pcm.winlator_mic_in {",
                "    type plug",
                "    slave.pcm \"winlator_mic_raw\"",
                "}",
                "pcm.winlator_direct_out {",
                "    type plug",
                "    slave.pcm \"winlator_direct_raw\"",
                "}",
                // JANGAN memakai pcm "null" untuk salah satu arah: plugin null membuka /dev/full yang ditolak Android (EACCES).
                "pcm.!default {",
                "    type asym",
                "    playback.pcm \"winlator_direct_out\"",
                "    capture.pcm \"winlator_mic_in\"",
                "    hint { description \"Android Direct Sound\" }",
                "}",
                ""));
        return conf;
    }

    @Override
    public void start() {
        boolean ok = DirectSound.start(socketConfig.path, bufferMs);
        if (!ok) Log.e(TAG, "Server Direct Sound gagal dimulai di " + socketConfig.path);
        if (!DirectSound.startMic(micSocketConfig.path)) Log.e(TAG, "Server mik gagal dimulai di " + micSocketConfig.path);
    }

    @Override
    public void stop() {
        DirectSound.stop();
    }
}
