package com.prismarine.launcher;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.zip.*;

/** Ambil libminecraftpe.so dari Minecraft asli yang terinstal, lalu pasang ke classloader. */
public final class MinecraftLoader {
    public static final String MC_PKG = "com.mojang.minecraftpe";
    private static final String[] LIBS = {"libc++_shared.so", "libfmod.so", "libminecraftpe.so"};

    public static boolean processIs64() {
        return Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit();
    }

    /** ABI yang dipakai proses ini (bukan ABI utama device). */
    public static String abi() {
        String[] a = processIs64() ? Build.SUPPORTED_64_BIT_ABIS : Build.SUPPORTED_32_BIT_ABIS;
        return a.length > 0 ? a[0] : Build.SUPPORTED_ABIS[0];
    }

    public static ApplicationInfo mcInfo(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getApplicationInfo(MC_PKG, 0);
    }

    /** Salin lib dari Minecraft ke filesDir/mclibs. Return folder tujuan. */
    public static File extract(Context c) throws Exception {
        ApplicationInfo ai = mcInfo(c);
        String abi = abi();
        Log.i("Proses " + (processIs64() ? "64" : "32") + "-bit, ABI dipakai: " + abi);
        Log.i("MC sourceDir=" + ai.sourceDir);
        Log.i("MC splits=" + Arrays.toString(ai.splitSourceDirs));
        Log.i("MC nativeLibraryDir=" + ai.nativeLibraryDir + " isi=" + Arrays.toString(new File(ai.nativeLibraryDir).list()));

        File out = new File(c.getFilesDir(), "mclibs");
        out.mkdirs();

        for (String name : LIBS) {
            File dst = new File(out, name);
            File src = new File(ai.nativeLibraryDir, name);
            if (src.exists()) {
                if (dst.exists() && dst.length() == src.length() && dst.lastModified() == src.lastModified()) {
                    Log.i("skip (sudah sama): " + name);
                    continue;
                }
                copy(new FileInputStream(src), dst);
                dst.setLastModified(src.lastModified());
                Log.i("disalin dari nativeLibraryDir: " + name + " (" + dst.length() + " byte)");
                continue;
            }
            if (fromApks(ai, "lib/" + abi + "/" + name, dst)) {
                Log.i("diambil dari APK: " + name + " (" + dst.length() + " byte)");
                continue;
            }
            if (name.equals("libc++_shared.so")) {
                Log.i("opsional, tidak ada: " + name);
                continue;
            }
            throw new FileNotFoundException(name + " tidak ketemu untuk ABI " + abi
                    + ". Pastikan Minecraft terinstal dan punya versi " + abi);
        }

        File mc = new File(out, "libminecraftpe.so");
        if (!mc.exists()) throw new FileNotFoundException("libminecraftpe.so tidak ada");
        int bits = elfBits(mc);
        Log.i("libminecraftpe.so: ELF " + bits + "-bit, " + mc.length() + " byte");
        if (bits != 0 && (bits == 64) != processIs64()) {
            throw new IllegalStateException("libminecraftpe.so " + bits + "-bit tapi proses launcher "
                    + (processIs64() ? 64 : 32) + "-bit, tidak bisa di-load bersama");
        }
        return out;
    }

    private static int elfBits(File f) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] h = new byte[5];
            if (in.read(h) < 5) return 0;
            if (h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') return 0;
            return h[4] == 1 ? 32 : h[4] == 2 ? 64 : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    private static boolean fromApks(ApplicationInfo ai, String entry, File dst) throws IOException {
        List<String> apks = new ArrayList<>();
        apks.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) apks.addAll(Arrays.asList(ai.splitSourceDirs));
        for (String apk : apks) {
            try (ZipFile z = new ZipFile(apk)) {
                ZipEntry e = z.getEntry(entry);
                if (e != null) {
                    Log.i("ketemu " + entry + " di " + apk);
                    copy(z.getInputStream(e), dst);
                    return true;
                }
            } catch (IOException ex) {
                Log.e("gagal buka " + apk, ex);
            }
        }
        return false;
    }

    private static void copy(InputStream in, File dst) throws IOException {
        try (InputStream i = in; OutputStream o = new FileOutputStream(dst)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = i.read(b)) > 0) o.write(b, 0, n);
        }
        dst.setReadable(true, false);
    }

    /** Tambahkan folder lib ke native library path classloader (dibutuhkan NativeActivity). */
    @SuppressWarnings("unchecked")
    public static void addNativePath(ClassLoader cl, File dir) throws Exception {
        Field plF = Class.forName("dalvik.system.BaseDexClassLoader").getDeclaredField("pathList");
        plF.setAccessible(true);
        Object pathList = plF.get(cl);
        Field ndF = pathList.getClass().getDeclaredField("nativeLibraryDirectories");
        ndF.setAccessible(true);
        List<File> dirs = new ArrayList<>((Collection<File>) ndF.get(pathList));
        dirs.add(0, dir);
        ndF.set(pathList, dirs);
        Method m = pathList.getClass().getDeclaredMethod("makePathElements", List.class);
        m.setAccessible(true);
        Field neF = pathList.getClass().getDeclaredField("nativeLibraryPathElements");
        neF.setAccessible(true);
        List<File> all = new ArrayList<>(dirs);
        Field sysF = pathList.getClass().getDeclaredField("systemNativeLibraryDirectories");
        sysF.setAccessible(true);
        all.addAll((Collection<File>) sysF.get(pathList));
        neF.set(pathList, m.invoke(null, all));
    }

    /**
     * Masukkan dex milik Minecraft (base.apk + split yang punya classes.dex) ke classloader launcher.
     * libfmod / libminecraftpe memanggil class Java seperti org.fmod.FMOD dan
     * com.mojang.minecraftpe.* lewat JNI (FindClass); tanpa ini JNI_OnLoad gagal.
     */
    public static void addMcDex(Context c, ClassLoader cl) throws Exception {
        ApplicationInfo ai = mcInfo(c);
        List<String> apks = new ArrayList<>();
        apks.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) apks.addAll(Arrays.asList(ai.splitSourceDirs));
        StringBuilder dexPath = new StringBuilder();
        for (String apk : apks) {
            try (ZipFile z = new ZipFile(apk)) {
                if (z.getEntry("classes.dex") != null) {
                    if (dexPath.length() > 0) dexPath.append(File.pathSeparator);
                    dexPath.append(apk);
                    Log.i("dex ditemukan di " + apk);
                }
            } catch (IOException ex) {
                Log.e("gagal buka " + apk, ex);
            }
        }
        if (dexPath.length() == 0) throw new FileNotFoundException("tidak ada classes.dex di APK Minecraft");

        Field plF = Class.forName("dalvik.system.BaseDexClassLoader").getDeclaredField("pathList");
        plF.setAccessible(true);
        Object pathList = plF.get(cl);
        boolean done = false;
        for (Method m : pathList.getClass().getDeclaredMethods()) {
            if (!m.getName().equals("addDexPath")) continue;
            Class<?>[] pt = m.getParameterTypes();
            m.setAccessible(true);
            if (pt.length == 2) {
                m.invoke(pathList, dexPath.toString(), null);
                done = true;
            } else if (pt.length == 3) {
                m.invoke(pathList, dexPath.toString(), null, Boolean.FALSE);
                done = true;
            }
            if (done) { Log.i("addDexPath(" + pt.length + " param) OK"); break; }
        }
        if (!done) throw new NoSuchMethodException("DexPathList.addDexPath tidak ketemu");

        for (String cn : new String[]{"org.fmod.FMOD", "com.mojang.minecraftpe.MainActivity"}) {
            try {
                Class.forName(cn, false, cl);
                Log.i("class ketemu: " + cn);
            } catch (Throwable t) {
                Log.e("class TIDAK ketemu: " + cn + " -> " + t);
            }
        }
    }

    /** Load urut: dependensi dulu, baru libminecraftpe. */
    public static void load(File dir) {
        for (String name : LIBS) {
            File f = new File(dir, name);
            if (!f.exists()) {
                Log.i("lewati (tidak ada): " + name);
                continue;
            }
            try {
                Log.i("System.load " + f.getAbsolutePath());
                System.load(f.getAbsolutePath());
                Log.i("OK: " + name);
            } catch (Throwable t) {
                Log.e("GAGAL load " + name, t);
                throw t;
            }
        }
    }
}
