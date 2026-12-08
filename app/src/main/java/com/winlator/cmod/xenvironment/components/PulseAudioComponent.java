package com.winlator.cmod.xenvironment.components;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.ProcessHelper;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.xconnector.UnixSocketConfig;
import com.winlator.cmod.xenvironment.EnvironmentComponent;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;

public class PulseAudioComponent extends EnvironmentComponent {
    private static final String[] LIBRARY_NAMES = {
            "libltdl.so",
            "libpulseaudio.so",
            "libpulse.so",
            "libpulsecommon-13.0.so",
            "libpulsecore-13.0.so",
            "libsndfile.so"
    };
    private static final String[] GN_LIBRARY_NAMES = {
            "libgn_ltdl.so",
            "libgn_pulseaudio.so",
            "libgn_pulse.so",
            "libgn_pulsecommon-13.0.so",
            "libgn_pulsecore-13.0.so",
            "libgn_sndfile.so"
    };

    private static final String TAG = "PulseAudioComponent";
    /** Folder pustaka klien PulseAudio untuk Wine (ditambahkan ke LD_LIBRARY_PATH guest oleh GuestProgramLauncherComponent). */
    public static final String CLIENT_LIB_DIR = "pulse-client";
    private static final long SOCKET_WAIT_MS = 4000;

    private final UnixSocketConfig socketConfig;
    private final boolean gameNative;
    private static int pid = -1;
    private static final Object lock = new Object();

    public PulseAudioComponent(UnixSocketConfig socketConfig) {
        this(socketConfig, false);
    }

    public PulseAudioComponent(UnixSocketConfig socketConfig, boolean gameNative) {
        this.socketConfig = socketConfig;
        this.gameNative = gameNative;
    }

    @Override
    public void start() {
        synchronized (lock) {
            stop();
            pid = execPulseAudio();
            waitForSocket();
        }
    }

    /**
     * Daemon dijalankan asinkron; soketnya baru ada beberapa ratus ms kemudian. Wine (winepulse.drv) mencoba tersambung
     * saat pertama kali mendaftar perangkat audio dan TIDAK mencoba lagi bila gagal -> game senyap seumur sesi. Tunggu
     * sampai soket siap sebelum komponen berikutnya (peluncur Wine) dimulai.
     */
    private void waitForSocket() {
        File socket = new File(socketConfig.path);
        long start = android.os.SystemClock.elapsedRealtime();
        while (!socket.exists() && android.os.SystemClock.elapsedRealtime() - start < SOCKET_WAIT_MS) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        long waited = android.os.SystemClock.elapsedRealtime() - start;
        if (socket.exists()) Log.i(TAG, "Soket PulseAudio siap setelah " + waited + " ms: " + socket);
        else Log.e(TAG, "Soket PulseAudio TIDAK muncul dalam " + waited + " ms (daemon gagal jalan?): " + socket);
    }

    /**
     * Wine (bionic) memuat libpulse lewat dlopen("libpulse.so.0") dari winepulse.so, tetapi pustaka PulseAudio milik aplikasi
     * bernama libpulse.so (SONAME libpulse.so), hanya ada di folder daemon, dan tidak ada di LD_LIBRARY_PATH Wine.
     * Salin pustaka klien (varian yang sama dengan daemon: biasa atau GN) ke folder tersendiri dengan kedua nama itu.
     */
    private void stageClientLibraries(File workingDir) {
        Context context = environment.getContext();
        File clientDir = new File(context.getFilesDir(), CLIENT_LIB_DIR);
        clientDir.mkdirs();
        FileUtils.chmod(clientDir, 0771);
        String[][] copies = {
                {"libpulse.so", "libpulse.so"},
                {"libpulse.so", "libpulse.so.0"},
                {"libpulsecommon-13.0.so", "libpulsecommon-13.0.so"},
                {"libsndfile.so", "libsndfile.so"}
        };
        for (String[] copy : copies) {
            File src = new File(workingDir, copy[0]);
            File dst = new File(clientDir, copy[1]);
            try {
                Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
                FileUtils.chmod(dst, 0771);
            } catch (IOException error) {
                Log.e(TAG, "Gagal menyiapkan pustaka klien " + copy[1] + ": " + error.getMessage());
            }
        }
        Log.i(TAG, "Pustaka klien PulseAudio untuk Wine di " + clientDir + (gameNative ? " (GN)" : ""));
    }

    @Override
    public void stop() {
        synchronized (lock) {
            if (pid != -1) {
                Process.killProcess(pid);
                pid = -1;
            }
        }
    }

    private void copyFromLibraryDir(File dst) {
        String[] sourceNames = gameNative ? GN_LIBRARY_NAMES : LIBRARY_NAMES;
        for (int i = 0; i < LIBRARY_NAMES.length; i++) {
            String path = "lib/arm64-v8a/" + sourceNames[i];
            ClassLoader loader = PulseAudioComponent.class.getClassLoader();
            URL resource = loader != null ? loader.getResource(path) : null;
            Path destination = Paths.get(dst.getAbsolutePath(), LIBRARY_NAMES[i]);
            try (InputStream input = resource != null ? resource.openStream() : null) {
                if (input == null) {
                    throw new IllegalStateException("Missing PulseAudio library: " + sourceNames[i]);
                }
                Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
                FileUtils.chmod(destination.toFile(), 0771);
            } catch (IOException error) {
                throw new RuntimeException(error);
            }
        }
    }

    private int execPulseAudio() {
        Context context = environment.getContext();
        String runtimeName = gameNative ? "pulseaudio-gn" : "pulseaudio";
        String assetName = gameNative
                ? "pulseaudio-gamenative-20260612.tzst"
                : "pulseaudio.tzst";
        String markerName = gameNative
                ? ".gamenative-20260612"
                : ".legacy-runtime";

        File workingDir = new File(context.getFilesDir(), runtimeName);
        File versionMarker = new File(workingDir, markerName);
        if (!versionMarker.isFile()) {
            FileUtils.delete(workingDir);
            workingDir.mkdirs();
            FileUtils.chmod(workingDir, 0771);
            boolean extracted = TarCompressorUtils.extract(
                    TarCompressorUtils.Type.ZSTD,
                    context,
                    assetName,
                    workingDir);
            if (!extracted) {
                throw new IllegalStateException("Unable to extract " + assetName);
            }
            FileUtils.writeString(versionMarker, assetName);
        }

        File configDir = new File(workingDir, ".config");
        if (configDir.exists()) FileUtils.delete(configDir);

        File configFile = new File(workingDir, "default.pa");
        if (gameNative) {
            FileUtils.writeString(configFile, String.join("\n",
                    "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=false socket=\"" + socketConfig.path + "\"",
                    "load-module module-aaudio-sink volume=1.0 performance_mode=1 low_latency=true"
            ));
        } else {
            FileUtils.writeString(configFile, String.join("\n",
                    "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=0 socket=\"" + socketConfig.path + "\"",
                    "load-module module-aaudio-sink",
                    "set-default-sink AAudioSink"
            ));
        }

        String archName = AppUtils.getArchName();
        File modulesDir = gameNative
                ? new File(workingDir, "modules")
                : new File(workingDir, "modules/" + archName);
        String systemLibPath = archName.equals("arm64") ? "/system/lib64" : "/system/lib";

        ArrayList<String> envVars = new ArrayList<>();
        envVars.add("LD_LIBRARY_PATH=" + systemLibPath + ":" + modulesDir + ":" + workingDir.getAbsolutePath());
        envVars.add("HOME=" + workingDir);
        envVars.add("TMPDIR=" + environment.getTmpDir());

        copyFromLibraryDir(workingDir);
        stageClientLibraries(workingDir);

        String command = workingDir.getAbsolutePath() + "/libpulseaudio.so";
        command += " --system=false";
        command += " --disable-shm=true";
        command += " --fail=false";
        command += " -n --file=default.pa";
        command += " --daemonize=false";
        command += " --use-pid-file=false";
        command += " --exit-idle-time=-1";

        return ProcessHelper.exec(command, envVars.toArray(new String[0]), workingDir);
    }
}
