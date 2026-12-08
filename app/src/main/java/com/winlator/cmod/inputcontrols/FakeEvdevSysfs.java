package com.winlator.cmod.inputcontrols;

import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Locale;

/**
 * Pohon sysfs palsu untuk /dev/input/eventN buatan FakeInputWriter, sama konsepnya dengan pohon hidraw16 di DDDeck.
 *
 * Tanpa ini winebus memanggil realpath("/sys/class/input/eventN") dan mendapat sysfs ASLI HP
 * (event0 asli = qcom,power-on, tombol power), lalu libudev gagal membuat udev_device dari sana.
 * libfakeinput (FAKE_EVDEV_SYSFS_DIR) mengalihkan jalur berikut ke pohon ini:
 *   /sys/class/input/eventN, /sys/devices/droidinput/..., /sys/dev/char/13:(64+N), /run/udev/data/c13:(64+N)
 */
public final class FakeEvdevSysfs {
    private static final String TAG = "FakeEvdevSysfs";
    public static final int SLOTS = 4;            // sama dengan MAX_CONTROLLERS di WinHandler dan EVDEV_SLOTS di fakeinput.cpp
    private static final int MAJOR = 13, MINOR_BASE = 64;
    private static final int VERSION = 2;         // naikkan bila tata letak pohon berubah

    private FakeEvdevSysfs() {}

    /** Membuat (atau memakai ulang) pohonnya; mengembalikan path akar, atau null bila gagal. */
    public static synchronized String prepare(File filesDir) {
        File root = new File(filesDir, "evdev_sysfs/root");
        try {
            File marker = new File(root, "sys/.version");
            if (marker.isFile() && readLine(marker).equals(String.valueOf(VERSION))
                    && new File(root, "sys/devices/droidinput/input" + (SLOTS - 1) + "/event" + (SLOTS - 1) + "/dev").isFile()) {
                return root.getAbsolutePath();
            }
            deleteTree(root);
            File classInput = dir(root, "sys/class/input");
            for (int n = 0; n < SLOTS; n++) buildSlot(root, classInput, n);
            write(root, "sys", ".version", String.valueOf(VERSION));
            return root.getAbsolutePath();
        } catch (Exception e) {
            Log.w(TAG, "Pohon sysfs evdev tidak bisa dibuat: " + e);
            return null;
        }
    }

    private static void buildSlot(File root, File classInput, int n) throws Exception {
        int minor = MINOR_BASE + n;
        int vendor = 0x1234 + n, product = 0x5678 + n;
        String name = "Generic HID Gamepad " + n;  // sama dengan evdev_copy_name() di fakeinput.cpp
        String inputPath = "sys/devices/droidinput/input" + n;
        String eventPath = inputPath + "/event" + n;
        String ev = mask(0, 1, 3);                                   // EV_SYN, EV_KEY, EV_ABS
        String key = mask(0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x138, 0x139, 0x13a, 0x13b, 0x13c, 0x13d, 0x13e);
        String abs = mask(0x00, 0x01, 0x03, 0x04, 0x09, 0x0a, 0x10, 0x11);
        String product4 = String.format(Locale.US, "3/%x/%x/110", vendor, product);

        // Perangkat input (induk): sub-sistem "input", atribut yang dibaca udev/SDL.
        write(root, inputPath, "name", name + "\n");
        write(root, inputPath, "phys", "droidinput/input" + n + "\n");
        write(root, inputPath, "uniq", "\n");
        write(root, inputPath, "uevent", "PRODUCT=" + product4 + "\nNAME=\"" + name + "\"\nPHYS=\"droidinput/input" + n + "\"\nUNIQ=\"\"\n"
                + "PROP=0\nEV=" + ev + "\nKEY=" + key + "\nABS=" + abs + "\nMODALIAS=input:b0003v"
                + String.format(Locale.US, "%04Xp%04Xe0110", vendor, product) + "\n");
        write(root, inputPath + "/id", "bustype", "0003\n");
        write(root, inputPath + "/id", "vendor", String.format(Locale.US, "%04x\n", vendor));
        write(root, inputPath + "/id", "product", String.format(Locale.US, "%04x\n", product));
        write(root, inputPath + "/id", "version", "0110\n");
        write(root, inputPath + "/capabilities", "ev", ev + "\n");
        write(root, inputPath + "/capabilities", "key", key + "\n");
        write(root, inputPath + "/capabilities", "abs", abs + "\n");
        write(root, inputPath + "/capabilities", "rel", "0\n");
        write(root, inputPath + "/capabilities", "ff", "0\n");
        write(root, inputPath + "/capabilities", "prop", "0\n");
        link(new File(dir(root, inputPath), "subsystem"), classInput);

        // Node eventN (anak): MAJOR:MINOR, DEVNAME, sub-sistem "input", device -> perangkat input.
        write(root, eventPath, "uevent", "MAJOR=" + MAJOR + "\nMINOR=" + minor + "\nDEVNAME=input/event" + n + "\n");
        write(root, eventPath, "dev", MAJOR + ":" + minor + "\n");
        link(new File(dir(root, eventPath), "subsystem"), classInput);
        link(new File(dir(root, eventPath), "device"), dir(root, inputPath));

        link(new File(classInput, "event" + n), dir(root, eventPath));
        link(new File(classInput, "input" + n), dir(root, inputPath));
        link(new File(dir(root, "sys/dev/char"), MAJOR + ":" + minor), dir(root, eventPath));
        // Basis data udev (dibaca libudev untuk properti perangkat): dikenali sebagai joystick.
        // SDL (udev_device_new_from_devnum -> ID_VENDOR_ID/ID_MODEL_ID/ID_REVISION) dan udev umumnya membaca VID/PID dari sini;
        // tanpa properti ini pad tampil sebagai vid 0000 / pid 0000 di winebus (sdl_add_device) dan di game.
        write(root, "run/udev/data", "c" + MAJOR + ":" + minor,
                "I:1\nE:ID_INPUT=1\nE:ID_INPUT_JOYSTICK=1\nE:ID_BUS=usb\n"
                + String.format(Locale.US, "E:ID_VENDOR_ID=%04x\nE:ID_MODEL_ID=%04x\nE:ID_REVISION=0110\n", vendor, product)
                + "E:ID_VENDOR=Generic\nE:ID_MODEL=Generic_HID_Gamepad_" + n + "\n");
    }

    /** Bitmask format sysfs capabilities: kata 64-bit heksa, tertinggi dulu; kata berikutnya diisi nol sampai 16 digit. */
    private static String mask(int... bits) {
        int max = 0;
        for (int b : bits) max = Math.max(max, b);
        long[] words = new long[max / 64 + 1];
        for (int b : bits) words[b / 64] |= 1L << (b % 64);
        StringBuilder sb = new StringBuilder();
        for (int i = words.length - 1; i >= 0; i--) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(i == words.length - 1 ? Long.toHexString(words[i]) : String.format(Locale.US, "%016x", words[i]));
        }
        return sb.toString();
    }

    private static File dir(File root, String path) {
        File f = new File(root, path);
        f.mkdirs();
        return f;
    }

    private static void write(File root, String path, String name, String text) throws IOException {
        try (FileWriter w = new FileWriter(new File(dir(root, path), name))) { w.write(text); }
    }

    private static String readLine(File f) throws IOException {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String line = r.readLine();
            return line == null ? "" : line.trim();
        }
    }

    /** Symlink relatif, agar penelusurannya tetap di dalam pohon (sama dengan DDDeck.link). */
    private static void link(File link, File target) throws Exception {
        link.getParentFile().mkdirs();
        link.delete();
        String[] from = link.getParentFile().getAbsolutePath().split("/");
        String[] to = target.getAbsolutePath().split("/");
        int i = 0;
        while (i < from.length && i < to.length && from[i].equals(to[i])) i++;
        StringBuilder rel = new StringBuilder();
        for (int k = i; k < from.length; k++) rel.append("../");
        for (int k = i; k < to.length; k++) { rel.append(to[k]); if (k < to.length - 1) rel.append('/'); }
        Os.symlink(rel.toString(), link.getPath());
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
