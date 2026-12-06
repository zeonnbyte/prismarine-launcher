package com.prismarine.launcher;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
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

    /** Semua .so yang dipakai Minecraft: nativeLibraryDir + lib/<abi>/ di APK (base & split). */
    private static Set<String> libNames(ApplicationInfo ai, String abi) {
        Set<String> names = new LinkedHashSet<>(Arrays.asList(LIBS));
        String[] ls = new File(ai.nativeLibraryDir).list();
        if (ls != null) for (String n : ls) if (n.endsWith(".so")) names.add(n);
        List<String> apks = new ArrayList<>();
        apks.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) apks.addAll(Arrays.asList(ai.splitSourceDirs));
        String prefix = "lib/" + abi + "/";
        for (String apk : apks) {
            try (ZipFile z = new ZipFile(apk)) {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    String n = en.nextElement().getName();
                    if (n.startsWith(prefix) && n.endsWith(".so")) names.add(n.substring(prefix.length()));
                }
            } catch (IOException ignored) { }
        }
        Log.i("daftar lib Minecraft: " + names);
        return names;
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

        for (String name : libNames(ai, abi)) {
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
            if (!name.equals("libfmod.so") && !name.equals("libminecraftpe.so")) {
                Log.i("opsional, tidak ada: " + name);
                continue;
            }
            throw new FileNotFoundException(name + " tidak ketemu untuk ABI " + abi
                    + ". Pastikan Minecraft terinstal dan punya versi " + abi);
        }

        // V0.0.17: salin libpairipcore.so ke folder Download supaya bisa dianalisis (disassembly).
        try {
            File pub = new File(android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS), "Prismarine Launcher");
            pub.mkdirs();
            for (String xn : new String[]{"libpairipcore.so", "libPlayFabMultiplayer.so"}) {
                File src = new File(out, xn);
                if (src.exists()) {
                    copy(new FileInputStream(src), new File(pub, xn));
                    Log.i(xn + " diekspor ke " + pub + " (" + src.length() + " byte)");
                }
            }
        } catch (Throwable t) {
            Log.e("ekspor libpairipcore.so gagal", t);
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


    /** ClassLoader yang namespace-nya mencakup folder lib Minecraft asli (diisi di App, proses :game). */
    public static ClassLoader direct;
    public static String directErr;

    /**
     * Ganti classloader LoadedApk dengan PathClassLoader yang library path-nya = nativeLibraryDir
     * Minecraft asli, supaya lib bisa di-load langsung dari lokasi aslinya (bukan salinan mclibs).
     * Dipanggil dari App.attachBaseContext, jadi tidak boleh memakai Log.
     */
    public static void installDirectLoader(Context base) {
        if (strategy == 4 || strategy == 5) {
            try {
                ClassLoader old = base.getClassLoader();
                Context mcCtx = base.createPackageContext(MC_PKG,
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
                ClassLoader mcCl = mcCtx.getClassLoader();
                Field par = ClassLoader.class.getDeclaredField("parent");
                par.setAccessible(true);
                par.set(mcCl, old);
                Field pi = base.getClass().getDeclaredField("mPackageInfo");
                pi.setAccessible(true);
                Object pkg = pi.get(base);
                Field cl = pkg.getClass().getDeclaredField("mClassLoader");
                cl.setAccessible(true);
                cl.set(pkg, mcCl);
                direct = mcCl;
                unified = true;
                return;
            } catch (Throwable t) {
                directErr = "S" + strategy + " gagal: " + t;
            }
        }
        try {
            ApplicationInfo mc = mcInfo(base);
            ClassLoader old = base.getClassLoader();
            String lib = mc.nativeLibraryDir + File.pathSeparator + base.getApplicationInfo().nativeLibraryDir;
            ClassLoader nl = new dalvik.system.PathClassLoader(base.getApplicationInfo().sourceDir, lib, old);
            Field pi = base.getClass().getDeclaredField("mPackageInfo");
            pi.setAccessible(true);
            Object pkg = pi.get(base);
            Field cl = pkg.getClass().getDeclaredField("mClassLoader");
            cl.setAccessible(true);
            cl.set(pkg, nl);
            direct = nl;
        } catch (Throwable t) {
            directErr = String.valueOf(t);
        }
    }

    /** Load lib langsung dari nativeLibraryDir Minecraft asli lewat classloader direct. */
    public static void loadDirect(ClassLoader cl, ApplicationInfo mc) throws Exception {
        File dir = new File(mc.nativeLibraryDir);
        Log.i("load langsung dari " + dir);
        if (unified && strategy != 5) {
            Set<String> done = new HashSet<>();
            try { preloadNeeded(cl, dir, "libminecraftpe.so", done, 0); }
            catch (Throwable t) { Log.e("preloadNeeded gagal", t); }
        }
        for (String n : new String[]{"libc++_shared.so", "libfmod.so", "libminecraftpe.so"}) {
            File f = new File(dir, n);
            if (!f.exists()) { Log.i("lewati (tidak ada): " + n); continue; }
            Log.i("nativeLoad " + f);
            nativeLoadFrom(cl, f.getAbsolutePath());
            Log.i("OK: " + n);
        }
    }

    /** Mode unified: load dependensi libminecraftpe satu per satu (post-order) supaya JNI_OnLoad-nya jalan. */
    private static void preloadNeeded(ClassLoader cl, File dir, String name, Set<String> done, int depth) {
        if (depth > 8 || !done.add(name)) return;
        File f = new File(dir, name);
        if (!f.exists()) return;
        ElfInfo info = ElfInfo.read(f);
        if (info == null) return;
        for (String dep : info.needed) preloadNeeded(cl, dir, dep, done, depth + 1);
        if (name.equals("libminecraftpe.so") || name.equals("libpairipcore.so")
                || name.equals("libPlayFabMultiplayer.so")) return;
        try {
            Log.i("preload dependensi: " + name);
            nativeLoadFrom(cl, f.getAbsolutePath());
            Log.i("OK (preload): " + name);
        } catch (Throwable t) {
            Log.e("preload gagal: " + name, t);
        }
    }

    private static void nativeLoadFrom(ClassLoader cl, String path) throws Exception {
        Method found = null;
        for (Method m : Runtime.class.getDeclaredMethods()) {
            if (m.getName().equals("nativeLoad")) { found = m; break; }
        }
        if (found == null) throw new NoSuchMethodException("Runtime.nativeLoad");
        found.setAccessible(true);
        Class<?>[] pt = found.getParameterTypes();
        Object[] args = new Object[pt.length];
        args[0] = path;
        args[1] = cl;
        if (pt.length > 2) args[2] = pt[2] == Class.class ? (Object) MinecraftLoader.class : null;
        Object err = found.invoke(null, args);
        if (err != null) throw new UnsatisfiedLinkError(String.valueOf(err));
    }

    /** Diagnostik: identitas yang dilihat kode PairIP milik Minecraft. */
    public static void logPairip(Context c) {
        try {
            ApplicationInfo mc = mcInfo(c);
            Log.i("identitas: getPackageName=" + c.getPackageName()
                    + " MC className=" + mc.className
                    + " installer=" + c.getPackageManager().getInstallerPackageName(MC_PKG));
            for (String cn : new String[]{"com.pairip.application.Application", "com.pairip.VMRunner",
                    "com.pairip.SignatureCheck", "com.pairip.licensecheck.LicenseClientV3"}) {
                try {
                    Class.forName(cn, false, c.getClassLoader());
                    Log.i("pairip class ada: " + cn);
                } catch (Throwable t) {
                    Log.i("pairip class tidak ada: " + cn);
                }
            }
        } catch (Throwable t) {
            Log.e("logPairip gagal", t);
        }
    }

    /** Tambahkan APK Minecraft (base + split) ke AssetManager context ini, supaya asset PairIP terbaca. */
    public static void addMcAssets(Context c) {
        try {
            ApplicationInfo ai = mcInfo(c);
            List<String> apks = new ArrayList<>();
            apks.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) apks.addAll(Arrays.asList(ai.splitSourceDirs));
            Method m = android.content.res.AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
            m.setAccessible(true);
            for (String a : apks) {
                Object r = m.invoke(c.getAssets(), a);
                Log.i("addAssetPath " + new File(a).getName() + " -> " + r);
            }
        } catch (Throwable t) {
            Log.e("addMcAssets gagal", t);
        }
    }

    /** Cari entry bernama 'name' di semua APK Minecraft dan catat lokasinya. */
    private static void findInMcApks(Context c, String name) {
        try {
            ApplicationInfo ai = mcInfo(c);
            List<String> apks = new ArrayList<>();
            apks.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) apks.addAll(Arrays.asList(ai.splitSourceDirs));
            boolean any = false;
            for (String apk : apks) {
                try (ZipFile z = new ZipFile(apk)) {
                    Enumeration<? extends ZipEntry> en = z.entries();
                    while (en.hasMoreElements()) {
                        String n = en.nextElement().getName();
                        if (n.equals(name) || n.endsWith("/" + name)) {
                            Log.i("entry '" + name + "' ada: " + n + " di " + new File(apk).getName());
                            any = true;
                        }
                    }
                } catch (IOException ignored) { }
            }
            if (!any) Log.i("entry '" + name + "' tidak ada di APK Minecraft mana pun");
        } catch (Throwable t) {
            Log.e("findInMcApks gagal", t);
        }
    }

    /**
     * Jalankan inisialisasi Java PairIP milik Minecraft (StartupLauncher.launch) sebelum lib native
     * di-load. Di Minecraft asli ini jalan lewat com.pairip.application.Application; di launcher
     * Application itu tidak dipakai, jadi native PairIP belum pernah diinisialisasi.
     */
    public static volatile boolean pairipDone = false;

    /**
     * Seperti Minecraft asli: jalankan PairIP di Application.attachBaseContext, sebelum proses sempat
     * membuka hwbinder dll. Dugaan: hwbinder ter-mmap kalau launch() dipanggil terlambat (dari Activity),
     * dan scan memori PairIP crash (SIGBUS) saat membaca mapping itu.
     */
    /** Strategi, berganti tiap peluncuran (crash -> peluncuran berikutnya coba strategi lain). */
    public static int strategy = -1;
    public static boolean unified = false;
    private static final int[] ORDER = {5, 4, 1};
    private static final String[] STRAT_NAME = {
        "S0: loader launcher (cara lama)",
        "S1: PairIP lewat loader ASLI Minecraft, lib lewat loader launcher",
        "S2: (dihapus)",
        "S3: (dihapus)",
        "S4: loader ASLI Minecraft jadi loader utama game (parent = loader launcher)",
        "S5: seperti S4 tapi TANPA preload manual (linker muat dependensi sendiri, seperti Minecraft asli)"};

    public static void initStrategy(Context c) { strategy = pickStrategy(c); }

    private static int pickStrategy(Context c) {
        try {
            File pin = new File(c.getFilesDir(), "strategy-pin.txt");
            File pin2 = new File(android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS), "Prismarine Launcher/strategy-pin.txt");
            if (!pin.exists() && pin2.exists()) pin = pin2;
            if (pin.exists()) {
                try (BufferedReader r = new BufferedReader(new FileReader(pin))) {
                    return Integer.parseInt(r.readLine().trim());
                }
            }
            File f = new File(c.getFilesDir(), "strategy-count-23.txt");
            int n = 0;
            if (f.exists()) {
                try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                    n = Integer.parseInt(r.readLine().trim());
                } catch (Throwable ignored) { }
            }
            try (FileWriter w = new FileWriter(f)) { w.write(String.valueOf(n + 1)); }
            return ORDER[n % ORDER.length];
        } catch (Throwable t) {
            return 4;
        }
    }

    public static void earlyPairip(Context base) {
        try {
            Log.init(base, "game");
            if (strategy < 0) strategy = 4;
            Log.i("STRATEGI " + strategy + " -> " + STRAT_NAME[strategy] + " unified=" + unified);
            Log.i("earlyPairip: di Application.attachBaseContext, direct=" + (direct != null) + " err=" + directErr);
            if (direct == null) return;
            if (!unified) addMcDex(base, direct);
            logPairip(base);
            ClassLoader pcl = direct;
            if (!unified && strategy == 1) {
                Context mcCtx = base.createPackageContext(MC_PKG,
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
                pcl = mcCtx.getClassLoader();
                Log.i("loader asli Minecraft: " + pcl);
            }
            pairipInit(base, pcl);
            Log.i("earlyPairip selesai (strategi " + strategy + ")");
        } catch (Throwable t) {
            Log.e("earlyPairip gagal", t);
        }
    }

    private static void logBinderMaps(String when) {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String ln;
            boolean any = false;
            while ((ln = r.readLine()) != null) {
                if (ln.contains("binder")) { Log.i("maps " + when + ": " + ln); any = true; }
            }
            if (!any) Log.i("maps " + when + ": TIDAK ada mapping binder");
        } catch (Throwable t) {
            Log.e("baca maps gagal", t);
        }
    }

    /**
     * V0.0.21: dugaan crash SIGBUS (ldrex tidak selaras) di libpairipcore terjadi karena kita cuma
     * meniru sebagian kerja com.pairip.application.Application asli (cuma VMRunner.setContext +
     * StartupLauncher.launch()). Coba jalankan class Application ASLI Minecraft lewat reflection,
     * supaya semua native init (hook, tabel simbol, dst.) yang biasanya jalan di attachBaseContext
     * benar-benar lengkap, bukan reimplementasi manual kita.
     */
    /**
     * V0.0.23: bungkus mcCtx supaya ketahuan kalau Pairip (Application Java-nya) yang memanggil
     * startActivity ke Play Store. Intent TIDAK diteruskan (super.startActivity tidak dipanggil)
     * supaya bisa dipastikan dulu apakah ini sumbernya, sebelum benar-benar diblok permanen.
     */
    /**
     * Buat proxy PackageManager yang:
     * 1. getPackageInfo(MC_PKG, GET_SIGNATURES / GET_SIGNING_CERTIFICATES) → return info + signature MC asli
     * 2. getInstallerPackageName(MC_PKG) → return "com.android.vending" (pura-pura dari Play Store)
     * Ini mencegah PairIP mendeteksi keystore launcher yang berbeda dari Minecraft asli.
     */
    private static PackageManager spoofPm(PackageManager real) {
        return new android.content.pm.PackageManager() {
            // Dua metode kunci yang di-spoof:
            @Override
            public PackageInfo getPackageInfo(String packageName, int flags)
                    throws NameNotFoundException {
                PackageInfo pi = real.getPackageInfo(packageName, flags);
                if (MC_PKG.equals(packageName)) {
                    // Ambil signature dari MC asli, lalu pasang ke info paket ini
                    int sigFlag = 0;
                    try {
                        // GET_SIGNATURES = 64 (deprecated tapi masih jalan di semua versi)
                        sigFlag = android.content.pm.PackageManager.class
                                .getField("GET_SIGNATURES").getInt(null);
                    } catch (Throwable ignored) { sigFlag = 64; }
                    if ((flags & sigFlag) != 0) {
                        try {
                            PackageInfo mcPi = real.getPackageInfo(MC_PKG, sigFlag);
                            pi.signatures = mcPi.signatures;
                        } catch (Throwable ignored) { }
                    }
                    if (Build.VERSION.SDK_INT >= 28) {
                        try {
                            int scFlag = android.content.pm.PackageManager.class
                                    .getField("GET_SIGNING_CERTIFICATES").getInt(null);
                            if ((flags & scFlag) != 0) {
                                try {
                                    PackageInfo mcPi = real.getPackageInfo(MC_PKG, scFlag);
                                    // Copy signingInfo via reflection (field signingInfo, API 28+)
                                    java.lang.reflect.Field sf = PackageInfo.class.getField("signingInfo");
                                    sf.set(pi, sf.get(mcPi));
                                } catch (Throwable ignored) { }
                            }
                        } catch (Throwable ignored) { }
                    }
                }
                return pi;
            }
            @Override
            public String getInstallerPackageName(String packageName) {
                if (MC_PKG.equals(packageName)) return "com.android.vending";
                return real.getInstallerPackageName(packageName);
            }

            // Delegasikan semua metode lainnya ke PackageManager real:
            @Override public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p, int f) throws NameNotFoundException { return real.getPackageInfo(p, f); }
            @Override public String[] currentToCanonicalPackageNames(String[] n) { return real.currentToCanonicalPackageNames(n); }
            @Override public String[] canonicalToCurrentPackageNames(String[] n) { return real.canonicalToCurrentPackageNames(n); }
            @Override public android.content.Intent getLaunchIntentForPackage(String p) { return real.getLaunchIntentForPackage(p); }
            @Override public android.content.Intent getLeanbackLaunchIntentForPackage(String p) { return real.getLeanbackLaunchIntentForPackage(p); }
            @Override public int[] getPackageGids(String p) throws NameNotFoundException { return real.getPackageGids(p); }
            @Override public int[] getPackageGids(String p, int f) throws NameNotFoundException { return real.getPackageGids(p, f); }
            @Override public int getPackageUid(String p, int f) throws NameNotFoundException { return real.getPackageUid(p, f); }
            @Override public android.content.pm.PermissionInfo getPermissionInfo(String n, int f) throws NameNotFoundException { return real.getPermissionInfo(n, f); }
            @Override public java.util.List<android.content.pm.PermissionInfo> queryPermissionsByGroup(String g, int f) throws NameNotFoundException { return real.queryPermissionsByGroup(g, f); }
            @Override public android.content.pm.PermissionGroupInfo getPermissionGroupInfo(String n, int f) throws NameNotFoundException { return real.getPermissionGroupInfo(n, f); }
            @Override public java.util.List<android.content.pm.PermissionGroupInfo> getAllPermissionGroups(int f) { return real.getAllPermissionGroups(f); }
            @Override public ApplicationInfo getApplicationInfo(String p, int f) throws NameNotFoundException { return real.getApplicationInfo(p, f); }
            @Override public android.content.pm.ActivityInfo getActivityInfo(android.content.ComponentName c, int f) throws NameNotFoundException { return real.getActivityInfo(c, f); }
            @Override public android.content.pm.ActivityInfo getReceiverInfo(android.content.ComponentName c, int f) throws NameNotFoundException { return real.getReceiverInfo(c, f); }
            @Override public android.content.pm.ServiceInfo getServiceInfo(android.content.ComponentName c, int f) throws NameNotFoundException { return real.getServiceInfo(c, f); }
            @Override public android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName c, int f) throws NameNotFoundException { return real.getProviderInfo(c, f); }
            @Override public java.util.List<PackageInfo> getInstalledPackages(int f) { return real.getInstalledPackages(f); }
            @Override public java.util.List<PackageInfo> getPackagesHoldingPermissions(String[] p, int f) { return real.getPackagesHoldingPermissions(p, f); }
            @Override public int checkPermission(String perm, String pkg) { return real.checkPermission(perm, pkg); }
            @Override public boolean isPermissionRevokedByPolicy(String perm, String pkg) { return real.isPermissionRevokedByPolicy(perm, pkg); }
            @Override public boolean addPermission(android.content.pm.PermissionInfo info) { return real.addPermission(info); }
            @Override public boolean addPermissionAsync(android.content.pm.PermissionInfo info) { return real.addPermissionAsync(info); }
            @Override public void removePermission(String name) { real.removePermission(name); }
            @Override public int checkSignatures(String p1, String p2) { return real.checkSignatures(p1, p2); }
            @Override public int checkSignatures(int u1, int u2) { return real.checkSignatures(u1, u2); }
            @Override public String[] getPackagesForUid(int uid) { return real.getPackagesForUid(uid); }
            @Override public String getNameForUid(int uid) { return real.getNameForUid(uid); }
            @Override public java.util.List<android.content.pm.ApplicationInfo> getInstalledApplications(int f) { return real.getInstalledApplications(f); }
            @Override public boolean isInstantApp() { return real.isInstantApp(); }
            @Override public boolean isInstantApp(String p) { return real.isInstantApp(p); }
            @Override public int getInstantAppCookieMaxBytes() { return real.getInstantAppCookieMaxBytes(); }
            @Override public byte[] getInstantAppCookie() { return real.getInstantAppCookie(); }
            @Override public void clearInstantAppCookie() { real.clearInstantAppCookie(); }
            @Override public void updateInstantAppCookie(byte[] c) { real.updateInstantAppCookie(c); }
            @Override public String[] getSystemSharedLibraryNames() { return real.getSystemSharedLibraryNames(); }
            @Override public java.util.List<android.content.pm.SharedLibraryInfo> getSharedLibraries(int f) { return real.getSharedLibraries(f); }
            @Override public android.content.pm.ChangedPackages getChangedPackages(int seq) { return real.getChangedPackages(seq); }
            @Override public android.content.pm.FeatureInfo[] getSystemAvailableFeatures() { return real.getSystemAvailableFeatures(); }
            @Override public boolean hasSystemFeature(String f) { return real.hasSystemFeature(f); }
            @Override public boolean hasSystemFeature(String f, int v) { return real.hasSystemFeature(f, v); }
            @Override public android.content.pm.ResolveInfo resolveActivity(android.content.Intent i, int f) { return real.resolveActivity(i, f); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentActivities(android.content.Intent i, int f) { return real.queryIntentActivities(i, f); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentActivityOptions(android.content.ComponentName c, android.content.Intent[] s, android.content.Intent i, int f) { return real.queryIntentActivityOptions(c, s, i, f); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryBroadcastReceivers(android.content.Intent i, int f) { return real.queryBroadcastReceivers(i, f); }
            @Override public android.content.pm.ResolveInfo resolveService(android.content.Intent i, int f) { return real.resolveService(i, f); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentServices(android.content.Intent i, int f) { return real.queryIntentServices(i, f); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentContentProviders(android.content.Intent i, int f) { return real.queryIntentContentProviders(i, f); }
            @Override public android.content.pm.ProviderInfo resolveContentProvider(String n, int f) { return real.resolveContentProvider(n, f); }
            @Override public java.util.List<android.content.pm.ProviderInfo> queryContentProviders(String proc, int uid, int f) { return real.queryContentProviders(proc, uid, f); }
            @Override public android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName c, int f) throws NameNotFoundException { return real.getInstrumentationInfo(c, f); }
            @Override public java.util.List<android.content.pm.InstrumentationInfo> queryInstrumentation(String tp, int f) { return real.queryInstrumentation(tp, f); }
            @Override public android.graphics.drawable.Drawable getDrawable(String p, int i, ApplicationInfo a) { return real.getDrawable(p, i, a); }
            @Override public android.graphics.drawable.Drawable getActivityIcon(android.content.ComponentName c) throws NameNotFoundException { return real.getActivityIcon(c); }
            @Override public android.graphics.drawable.Drawable getActivityIcon(android.content.Intent i) throws NameNotFoundException { return real.getActivityIcon(i); }
            @Override public android.graphics.drawable.Drawable getActivityBanner(android.content.ComponentName c) throws NameNotFoundException { return real.getActivityBanner(c); }
            @Override public android.graphics.drawable.Drawable getActivityBanner(android.content.Intent i) throws NameNotFoundException { return real.getActivityBanner(i); }
            @Override public android.graphics.drawable.Drawable getDefaultActivityIcon() { return real.getDefaultActivityIcon(); }
            @Override public android.graphics.drawable.Drawable getApplicationIcon(ApplicationInfo i) { return real.getApplicationIcon(i); }
            @Override public android.graphics.drawable.Drawable getApplicationIcon(String p) throws NameNotFoundException { return real.getApplicationIcon(p); }
            @Override public android.graphics.drawable.Drawable getApplicationBanner(ApplicationInfo i) { return real.getApplicationBanner(i); }
            @Override public android.graphics.drawable.Drawable getApplicationBanner(String p) throws NameNotFoundException { return real.getApplicationBanner(p); }
            @Override public android.graphics.drawable.Drawable getActivityLogo(android.content.ComponentName c) throws NameNotFoundException { return real.getActivityLogo(c); }
            @Override public android.graphics.drawable.Drawable getActivityLogo(android.content.Intent i) throws NameNotFoundException { return real.getActivityLogo(i); }
            @Override public android.graphics.drawable.Drawable getApplicationLogo(ApplicationInfo i) { return real.getApplicationLogo(i); }
            @Override public android.graphics.drawable.Drawable getApplicationLogo(String p) throws NameNotFoundException { return real.getApplicationLogo(p); }
            @Override public android.graphics.drawable.Drawable getUserBadgedIcon(android.graphics.drawable.Drawable d, android.os.UserHandle u) { return real.getUserBadgedIcon(d, u); }
            @Override public android.graphics.drawable.Drawable getUserBadgedDrawableForDensity(android.graphics.drawable.Drawable d, android.os.UserHandle u, android.graphics.Rect r, int den) { return real.getUserBadgedDrawableForDensity(d, u, r, den); }
            @Override public CharSequence getUserBadgedLabel(CharSequence l, android.os.UserHandle u) { return real.getUserBadgedLabel(l, u); }
            @Override public CharSequence getText(String p, int i, ApplicationInfo a) { return real.getText(p, i, a); }
            @Override public android.content.res.XmlResourceParser getXml(String p, int i, ApplicationInfo a) { return real.getXml(p, i, a); }
            @Override public CharSequence getApplicationLabel(ApplicationInfo i) { return real.getApplicationLabel(i); }
            @Override public android.graphics.drawable.Drawable loadItemIcon(android.content.pm.PackageItemInfo i, ApplicationInfo a) { return real.loadItemIcon(i, a); }
            @Override public android.graphics.drawable.Drawable loadUnbadgedItemIcon(android.content.pm.PackageItemInfo i, ApplicationInfo a) { return real.loadUnbadgedItemIcon(i, a); }
            @Override public android.content.res.Resources getResourcesForActivity(android.content.ComponentName c) throws NameNotFoundException { return real.getResourcesForActivity(c); }
            @Override public android.content.res.Resources getResourcesForApplication(ApplicationInfo a) throws NameNotFoundException { return real.getResourcesForApplication(a); }
            @Override public android.content.res.Resources getResourcesForApplication(String p) throws NameNotFoundException { return real.getResourcesForApplication(p); }
            @Override public void verifyPendingInstall(int id, int rc) { real.verifyPendingInstall(id, rc); }
            @Override public void extendVerificationTimeout(int id, int action, long ms) { real.extendVerificationTimeout(id, action, ms); }
            @Override public void setInstallerPackageName(String tp, String ip) { real.setInstallerPackageName(tp, ip); }
            @Override public void deletePackage(String p, android.content.pm.IPackageDeleteObserver o, int f) { real.deletePackage(p, o, f); }
            @Override public android.content.res.Resources getResourcesForApplication(String p, android.os.Bundle opts) throws NameNotFoundException { return real.getResourcesForApplication(p, opts); }
        };
    }

    private static Context spyContext(Context base) {
        return new android.content.ContextWrapper(base) {
            @Override public String getPackageName() {
                return MC_PKG;
            }
            @Override public android.content.pm.ApplicationInfo getApplicationInfo() {
                try { return getPackageManager().getApplicationInfo(MC_PKG, 0); }
                catch (Throwable t) { return super.getApplicationInfo(); }
            }
            @Override public String getPackageCodePath() {
                try { return getPackageManager().getApplicationInfo(MC_PKG, 0).sourceDir; }
                catch (Throwable t) { return super.getPackageCodePath(); }
            }
            @Override public PackageManager getPackageManager() {
                return spoofPm(super.getPackageManager());
            }
            @Override public void startActivity(android.content.Intent intent) {
                Log.e("!!! PAIRIP memanggil startActivity: " + intent
                        + " extras=" + (intent.getExtras() != null ? intent.getExtras().toString() : "null"),
                        new Throwable("stack trace pemanggil startActivity"));
            }
            @Override public void startActivity(android.content.Intent intent, android.os.Bundle opts) {
                Log.e("!!! PAIRIP memanggil startActivity(opts): " + intent,
                        new Throwable("stack trace pemanggil startActivity(opts)"));
            }
            @Override public android.content.ComponentName startService(android.content.Intent intent) {
                Log.e("!!! PAIRIP memanggil startService: " + intent,
                        new Throwable("stack trace pemanggil startService"));
                return null;
            }
        };
    }

    private static boolean realApplicationInit(Context c, ClassLoader cl) {
        try {
            ApplicationInfo mi = mcInfo(c);
            String appCn = mi.className != null ? mi.className : "com.pairip.application.Application";
            Context mcCtx = spyContext(c.createPackageContext(MC_PKG,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY));
            Class<?> appClass = Class.forName(appCn, true, cl);
            Object app = appClass.newInstance();
            Method attach = null;
            for (Class<?> k = appClass; k != null && attach == null; k = k.getSuperclass()) {
                try { attach = k.getDeclaredMethod("attachBaseContext", Context.class); }
                catch (NoSuchMethodException ignored) { }
            }
            if (attach == null) { Log.i("realApplicationInit: attachBaseContext tidak ketemu"); return false; }
            attach.setAccessible(true);
            Log.i("realApplicationInit: memanggil " + appCn + ".attachBaseContext(mcCtx)");
            attach.invoke(app, mcCtx);
            Log.i("realApplicationInit: attachBaseContext selesai");
            try {
                Method onCreate = null;
                for (Class<?> k = appClass; k != null && onCreate == null; k = k.getSuperclass()) {
                    try { onCreate = k.getDeclaredMethod("onCreate"); }
                    catch (NoSuchMethodException ignored) { }
                }
                if (onCreate != null) {
                    onCreate.setAccessible(true);
                    Log.i("realApplicationInit: memanggil " + appCn + ".onCreate()");
                    onCreate.invoke(app);
                    Log.i("realApplicationInit: onCreate selesai");
                }
            } catch (Throwable t) {
                Throwable e = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
                Log.e("realApplicationInit: onCreate gagal (dilanjutkan)", e);
            }
            return true;
        } catch (Throwable t) {
            Throwable e = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            Log.e("realApplicationInit gagal", e);
            return false;
        }
    }

    public static void pairipInit(Context c, ClassLoader cl) {
        if (pairipDone) { Log.i("pairipInit dilewati (sudah jalan)"); return; }
        pairipDone = true;
        logBinderMaps("sebelum launch");
        try {
            ApplicationInfo mi = mcInfo(c);
            Log.i("ukuran base.apk=" + new File(mi.sourceDir).length() + " byte");
        } catch (Throwable ignored) { }
        boolean real = realApplicationInit(c, cl);
        if (real) {
            Log.i("pairipInit: pakai com.pairip.application.Application ASLI");
        } else {
            Log.i("pairipInit: fallback ke metode manual (VMRunner+StartupLauncher)");
            manualPairipInit(c, cl);
        }
        // V0.0.22: VMRunner.job sepertinya Future async (kerja berat jalan di thread lain).
        // Minecraft asli punya jeda (inflate window dkk.) sebelum native lib di-load, jadi job
        // itu sempat selesai. Kita nyaris langsung load libminecraftpe setelah ini, jadi mungkin
        // job itu BELUM selesai saat linker otomatis meng-init libpairipcore (DT_NEEDED dari
        // libminecraftpe) -> baca tabel internal yang masih setengah terisi -> SIGBUS ldrex.
        waitForPairipJob(cl);
    }

    private static void manualPairipInit(Context c, ClassLoader cl) {
        for (String cn : new String[]{"com.pairip.VMRunner", "com.pairip.StartupLauncher"}) {
            try {
                Class<?> k = Class.forName(cn, false, cl);
                StringBuilder sb = new StringBuilder(cn).append(":");
                for (Field f : k.getDeclaredFields()) sb.append("\n  F ").append(f);
                for (Method m : k.getDeclaredMethods()) sb.append("\n  M ").append(m);
                Log.i(sb.toString());
            } catch (Throwable t) {
                Log.e("dump " + cn + " gagal", t);
            }
        }
        try {
            // Minecraft asli: com.pairip.application.Application memanggil VMRunner.setContext(this).
            // VMRunner mencari APK base lewat context itu, jadi kasih context milik paket Minecraft.
            int cf = Context.CONTEXT_IGNORE_SECURITY;
            if (strategy == 1 || strategy == 3) cf |= Context.CONTEXT_INCLUDE_CODE;
            Context mcCtx = spyContext(c.createPackageContext(MC_PKG, cf));
            Class<?> vr = Class.forName("com.pairip.VMRunner", true, cl);
            Method sc = vr.getDeclaredMethod("setContext", Context.class);
            sc.setAccessible(true);
            sc.invoke(null, mcCtx);
            Log.i("VMRunner.setContext OK, codePath=" + mcCtx.getPackageCodePath()
                    + " pkg=" + mcCtx.getPackageName());
            // V0.0.12: paksa field apkPath ke base.apk Minecraft, lalu cek apa yang dilihat VMRunner.
            try {
                Field ap = vr.getDeclaredField("apkPath");
                ap.setAccessible(true);
                Log.i("VMRunner.apkPath sebelum=" + ap.get(null));
                ap.set(null, mcCtx.getPackageCodePath());
                Log.i("VMRunner.apkPath sesudah=" + ap.get(null));
            } catch (Throwable t) {
                Log.e("set VMRunner.apkPath gagal", t);
            }
            try {
                Field vc = vr.getDeclaredField("versionCode");
                vc.setAccessible(true);
                Log.i("VMRunner.versionCode=" + vc.get(null));
            } catch (Throwable t) {
                Log.e("baca versionCode gagal", t);
            }
            for (String mn : new String[]{"getApkFromContextPath", "openBaseApk"}) {
                try {
                    Method dm = vr.getDeclaredMethod(mn);
                    dm.setAccessible(true);
                    Object zf = dm.invoke(null);
                    String nm = zf instanceof ZipFile ? ((ZipFile) zf).getName() : String.valueOf(zf);
                    Log.i("VMRunner." + mn + "() -> " + nm);
                    if (zf instanceof ZipFile) {
                        Log.i("  entry svqqPIdVwNQQSLMu di zip itu: "
                                + (((ZipFile) zf).getEntry("assets/svqqPIdVwNQQSLMu") != null));
                    }
                } catch (Throwable t) {
                    Throwable e = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
                    Log.e("VMRunner." + mn + " gagal", e);
                }
            }
        } catch (Throwable t) {
            Log.e("VMRunner.setContext gagal", t);
        }
        try {
            Class<?> sl = Class.forName("com.pairip.StartupLauncher", true, cl);
            Method m = sl.getDeclaredMethod("launch");
            m.setAccessible(true);
            Log.i("memanggil StartupLauncher.launch()");
            final boolean[] stop = {false};
            Thread mapsT = new Thread(() -> {
                String last = "";
                Set<String> base = new HashSet<>();
                Set<String> logged = new HashSet<>();
                boolean first = true;
                while (!stop[0]) {
                    try {
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        try (InputStream in = new FileInputStream("/proc/self/maps")) {
                            byte[] b = new byte[16384];
                            int n;
                            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                        }
                        String cur = bo.toString("UTF-8");
                        if (!cur.equals(last)) {
                            last = cur;
                            Log.side("maps-last.log", bo.toByteArray());
                            for (String ln : cur.split("\n")) {
                                if (first) { base.add(ln); continue; }
                                if (base.contains(ln) || !logged.add(ln)) continue;
                                if (ln.contains("dalvik-large") || ln.contains("libc_malloc")
                                        || ln.contains("scudo") || ln.contains("dalvik-allocspace")) continue;
                                Log.i("maps BARU: " + ln);
                            }
                            first = false;
                            for (String ln : cur.split("\n")) {
                                try {
                                    int dash = ln.indexOf('-'), sp = ln.indexOf(' ');
                                    long a = Long.parseLong(ln.substring(0, dash), 16);
                                    long b = Long.parseLong(ln.substring(dash + 1, sp), 16);
                                    if (a <= 0xdf0ef000L + 0x2000L && b >= 0xdf0ef000L - 0x2000L && logged.add("T" + ln))
                                        Log.i("maps dekat fault 0xdf0ef000: " + ln);
                                } catch (Throwable ignored) { }
                            }
                        }
                        Thread.sleep(8);
                    } catch (Throwable ignored) { }
                }
            }, "maps-snap");
            mapsT.setDaemon(true);
            mapsT.start();
            try {
                m.invoke(null);
            } finally {
                stop[0] = true;
            }
            Log.i("StartupLauncher.launch() selesai");
        } catch (Throwable t) {
            Throwable e = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            Log.e("StartupLauncher.launch gagal", e);
            for (Throwable x = e; x != null; x = x.getCause()) {
                String msg = String.valueOf(x.getMessage());
                int sp = msg.indexOf(' ');
                if (x instanceof IOException && sp > 0) findInMcApks(c, msg.substring(0, sp));
            }
        }
    }

    /**
     * V0.0.22: com.pairip.VMRunner.job adalah java.util.concurrent.Future -> kerja berat PairIP
     * (termasuk kemungkinan isi tabel internal yang dibaca saat libminecraftpe di-load) jalan di
     * thread lain secara async. Tunggu Future itu selesai dulu sebelum lanjut, supaya tabelnya
     * sudah terisi penuh saat linker meng-init libpairipcore (dependensi libminecraftpe).
     */
    private static void waitForPairipJob(ClassLoader cl) {
        long start = System.currentTimeMillis();
        try {
            Class<?> vr = Class.forName("com.pairip.VMRunner", false, cl);
            Field jf = vr.getDeclaredField("job");
            jf.setAccessible(true);
            Object job = null;
            for (int i = 0; i < 300 && job == null; i++) {
                job = jf.get(null);
                if (job == null) {
                    try { Thread.sleep(10); } catch (InterruptedException ignored) { }
                }
            }
            if (job == null) {
                Log.i("VMRunner.job: tidak pernah terisi (tunggu " + (System.currentTimeMillis() - start) + " ms)");
                return;
            }
            Log.i("VMRunner.job terisi setelah " + (System.currentTimeMillis() - start) + " ms, menunggu Future selesai...");
            java.util.concurrent.Future<?> f = (java.util.concurrent.Future<?>) job;
            try {
                f.get(30, java.util.concurrent.TimeUnit.SECONDS);
                Log.i("VMRunner.job SELESAI total " + (System.currentTimeMillis() - start) + " ms");
            } catch (java.util.concurrent.TimeoutException te) {
                Log.i("VMRunner.job timeout 30 detik, cancel dan lanjut");
                    try { f.cancel(true); Thread.sleep(300); } catch (Throwable ignored) { }
            } catch (Throwable jt) {
                Throwable e = jt instanceof java.util.concurrent.ExecutionException && jt.getCause() != null ? jt.getCause() : jt;
                Log.e("VMRunner.job gagal (lanjut saja)", e);
            }
        } catch (NoSuchFieldException nsf) {
            Log.i("VMRunner.job: field tidak ada di class ini");
        } catch (Throwable t) {
            Log.e("waitForPairipJob gagal", t);
        }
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

    /**
     * Load lib. libc++_shared dan libfmod dulu, lalu libminecraftpe. Kalau dlopen bilang
     * 'library "X" not found' dan X ada di mclibs (mis. libpairipcore.so), X di-load dulu
     * dengan path absolut (jadi soname-nya terdaftar di namespace), lalu dicoba lagi.
     */
    public static void load(File dir) {
        Set<String> loaded = new HashSet<>();
        for (String name : new String[]{"libc++_shared.so", "libfmod.so"}) {
            File f = new File(dir, name);
            if (f.exists()) loadOne(f, loaded);
            else Log.i("lewati (tidak ada): " + name);
        }
        logElf(dir, "libminecraftpe.so");
        logElf(dir, "libPlayFabMultiplayer.so");
        try {
            loadNeeded(dir, "libminecraftpe.so", loaded, new HashSet<>(), 0);
        } catch (Throwable t) {
            Log.e("urutan DT_NEEDED gagal, lanjut mode lama", t);
        }
        loadWithDeps(dir, "libminecraftpe.so", loaded, 0);
    }

    private static void logElf(File dir, String name) {
        ElfInfo i = ElfInfo.read(new File(dir, name));
        Log.i(name + ": " + (i == null ? "tidak terbaca" : i.summary()));
    }

    /** Load dependensi mengikuti urutan DT_NEEDED (post-order), sama seperti urutan konstruktor linker. */
    private static void loadNeeded(File dir, String name, Set<String> loaded, Set<String> visiting, int depth) {
        if (depth > 8 || loaded.contains(name) || !visiting.add(name)) return;
        File f = new File(dir, name);
        if (!f.exists()) return;
        ElfInfo info = ElfInfo.read(f);
        if (info == null) return;
        for (String dep : info.needed) loadNeeded(dir, dep, loaded, visiting, depth + 1);
        if (!name.equals("libminecraftpe.so")) loadOne(f, loaded);
    }

    private static void loadOne(File f, Set<String> loaded) {
        try {
            Log.i("System.load " + f.getAbsolutePath());
            System.load(f.getAbsolutePath());
            loaded.add(f.getName());
            Log.i("OK: " + f.getName());
        } catch (Throwable t) {
            Log.e("GAGAL load " + f.getName(), t);
            throw t;
        }
    }

    private static void loadWithDeps(File dir, String name, Set<String> loaded, int depth) {
        if (depth > 8) throw new IllegalStateException("rantai dependensi terlalu dalam di " + name);
        File f = new File(dir, name);
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile("library \"([^\"]+)\" not found");
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                Log.i("System.load " + f.getAbsolutePath());
                System.load(f.getAbsolutePath());
                loaded.add(name);
                Log.i("OK: " + name);
                return;
            } catch (UnsatisfiedLinkError e) {
                String msg = String.valueOf(e.getMessage());
                java.util.regex.Matcher m = pat.matcher(msg);
                if (m.find()) {
                    String dep = m.group(1);
                    if (new File(dir, dep).exists() && !loaded.contains(dep)) {
                        Log.i(name + " butuh " + dep + ", load dulu");
                        loadWithDeps(dir, dep, loaded, depth + 1);
                        continue;
                    }
                    Log.e("dependensi " + dep + " tidak ada di mclibs / sudah ter-load tapi masih dianggap hilang");
                }
                Log.e("GAGAL load " + name, e);
                throw e;
            }
        }
        throw new IllegalStateException("terlalu banyak percobaan load " + name);
    }
}
