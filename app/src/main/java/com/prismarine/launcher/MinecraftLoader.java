package com.prismarine.launcher;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.zip.*;

/** Ambil libminecraftpe.so dari Minecraft asli yang terinstal, lalu pasang ke classloader. */
public final class MinecraftLoader {
    public static final String MC_PKG = "com.mojang.minecraftpe";

    /**
     * V0.0.46: diimplementasikan native di libpairipcore_stub.c (dipanggil libpairipcore.so,
     * sudah di-load lebih dulu di loadDirect()). Baca .init_array dari file ELF libSoPath,
     * cari base load-nya di memori, lalu panggil tiap pointer constructor satu-satu dengan
     * signal handler supaya yang crash (SIGSEGV/SIGILL/SIGBUS) di-skip, bukan membatalkan semua.
     * Return jumlah constructor yang berhasil jalan tanpa crash.
     */
    public static native int runCtorsSafe(String libSoPath);
    public static native int runPairipInit(String maesdkPath, String realPairipPath);

    /**
     * V0.0.47: load .so lewat dlopen() mentah (libpairipcore_stub.c), BUKAN
     * System.load/Runtime.nativeLoad. ART otomatis cari+panggil JNI_OnLoad
     * setiap lib di-load lewat nativeLoad, terlepas dari .init_array sudah
     * dinetralkan atau belum — kalau JNI_OnLoad lib itu sendiri crash (misal
     * libPlayFabMultiplayer.so), dlopen() polos tidak memicu itu sama sekali.
     * Return 1 kalau berhasil, 0 kalau gagal.
     */
    public static native int dlopenOnly(String libSoPath);
    public static native int callJniOnLoadSafe(String libSoPath, String symbol);
    public static native String jniFaultInfo();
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
            for (String xn : new String[]{"libpairipcore.so", "libPlayFabMultiplayer.so", "libminecraftpe.so"}) {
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


    /**
     * V0.0.48: libminecraftpe.so TIDAK export ANativeActivity_onCreate (dicek lewat
     * readelf --dyn-syms: yang ada cuma JNI_OnLoad). Artinya Minecraft ini TIDAK didesain
     * jalan lewat android.app.NativeActivity sama sekali — dia pakai com.mojang.minecraftpe.MainActivity
     * (Activity Java biasa) yang manggil native method (Java_com_mojang_minecraftpe_*) manual.
     * Jadi GameActivity custom kita gak akan pernah bisa niru logic itu dengan benar.
     * Solusi: hijack Instrumentation.newActivity supaya begitu Android mau instantiate
     * GameActivity (sesuai manifest), yang beneran dibikin adalah MainActivity ASLI dari
     * dex Minecraft (classloader "direct"). Libs & dex harus sudah disiapkan oleh
     * prepareGame() SEBELUM ini, karena MainActivity.onCreate() langsung manggil native
     * method begitu dibuat.
     */
    private static volatile boolean mainCreated = false;

    public static void installActivityRedirect(Context base) {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentAT = atClass.getDeclaredMethod("currentActivityThread");
            currentAT.setAccessible(true);
            Object activityThread = currentAT.invoke(null);
            Field instrF = atClass.getDeclaredField("mInstrumentation");
            instrF.setAccessible(true);
            android.app.Instrumentation proxy = new android.app.Instrumentation() {
                @Override
                public android.app.Activity newActivity(ClassLoader cl, String className,
                                                          android.content.Intent intent)
                        throws InstantiationException, IllegalAccessException, ClassNotFoundException {
                    if ("com.prismarine.launcher.GameActivity".equals(className)) {
                        Log.i("redirect activity: GameActivity -> com.mojang.minecraftpe.MainActivity");
                        if (mainCreated) {
                            Log.i("MainActivity sudah ada, instance kedua diblok");
                            return super.newActivity(cl, className, intent);
                        }
                        if (intent != null) {
                            intent.putExtra("MINECRAFT_FIREBASE_APP_ID", "1:486187589451:android:b2331110821fe2304bd2ce");
                            intent.putExtra("MINECRAFT_FIREBASE_API_KEY", "AIzaSyC-QelK5mHbkAkFa-4s_enjDuIGAtNXyB4");
                            intent.putExtra("MINECRAFT_FIREBASE_PROJECT_ID", "minecraft-bedrock-57580");
                            intent.putExtra("MINECRAFT_FIREBASE_SENDER_ID", "486187589451");
                        }
                        GameFirebase.init(GameFirebase.ctx, cl);
                        try {
                            mainCreated = true;
                            return (android.app.Activity) cl.loadClass("com.mojang.minecraftpe.MainActivity")
                                    .newInstance();
                        } catch (Throwable t) {
                            Log.e("redirect ke MainActivity gagal, fallback GameActivity", t);
                        }
                    }
                    return super.newActivity(cl, className, intent);
                }

                // V0.0.53: MainActivity asli extends AppCompatActivity -> wajib tema Theme.AppCompat
                // (crash V0.0.52: "You need to use a Theme.AppCompat theme"). Manifest launcher tidak
                // punya tema itu, jadi pakai tema MILIK Minecraft (resource id dari APK MC).
                @Override
                public void callActivityOnCreate(android.app.Activity a, android.os.Bundle b) {
                    if (a instanceof com.prismarine.launcher.GameActivity) { a.finish(); return; }
                    applyMcTheme(a);
                    super.callActivityOnCreate(a, b);
                }

                @Override
                public void callActivityOnCreate(android.app.Activity a, android.os.Bundle b,
                                                 android.os.PersistableBundle pb) {
                    if (a instanceof com.prismarine.launcher.GameActivity) { a.finish(); return; }
                    applyMcTheme(a);
                    super.callActivityOnCreate(a, b, pb);
                }
            };
            instrF.set(activityThread, proxy);
            Log.i("installActivityRedirect OK");
        } catch (Throwable t) {
            Log.e("installActivityRedirect gagal", t);
        }
    }

    /**
     * V0.0.55: Activity.getPackageName() MainActivity asli mengembalikan "com.prismarine.launcher"
     * (yang spoof cuma Application). Kode MC memakai getResources().getIdentifier(nama, "layout",
     * getPackageName()) -> 0 -> "Resource ID #0x0" (crash V0.0.54 di initAccessibilityDisclosurePopup).
     * Solusi: bungkus base context activity supaya getPackageName() mengembalikan com.mojang.minecraftpe.
     * Hanya getPackageName() yang diubah; semua hal lain (service, prefs, file) tetap lewat ContextImpl asli.
     */
    static class McPkgContext extends android.content.ContextWrapper {
        McPkgContext(Context base) { super(base); }
        @Override public String getPackageName() { return spoofedPkg(getBaseContext().getPackageName()); }
    }

    private static int realPkgHits;

    /**
     * V0.0.115: nama paket yang dilihat game = com.mojang.minecraftpe (utk resource/identitas), TAPI
     * untuk membangun target intent paket aslinya harus dipakai. Kode XAL (BrowserLaunchActivity.showUrl,
     * startWebView) memanggil new Intent(context, XxxActivity.class) -> ComponentName(context, cls) ->
     * context.getPackageName(). Kalau dapat com.mojang.minecraftpe, intent nyasar ke app MC asli
     * (activity exported=false -> SecurityException / ActivityNotFound) dan jendela login Microsoft
     * tidak pernah muncul. Jadi: kalau pemanggilnya ComponentName.<init> / Intent.<init> /
     * PendingIntent, kembalikan paket asli launcher. Selain itu tetap MC_PKG.
     */
    static String spoofedPkg(String real) {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            int n = Math.min(st.length, 10);
            for (int i = 0; i < n; i++) {
                String c = st[i].getClassName();
                if (c.equals("android.content.ComponentName") || c.equals("android.app.PendingIntent")
                        || (c.equals("android.content.Intent") && "<init>".equals(st[i].getMethodName()))) {
                    if (realPkgHits < 8) {
                        realPkgHits++;
                        Log.i("getPackageName -> paket asli (" + real + ") utk " + c + "." + st[i].getMethodName()
                                + " dipanggil dari " + (i + 1 < st.length ? st[i + 1] : "?"));
                    }
                    return real;
                }
            }
        } catch (Throwable ignored) { }
        return MC_PKG;
    }

    static void spoofActivityPackage(android.app.Activity a) {
        try {
            Log.i("activity.getPackageName sebelum = " + a.getPackageName());
            Field f = android.content.ContextWrapper.class.getDeclaredField("mBase");
            f.setAccessible(true);
            Context orig = (Context) f.get(a);
            if (!(orig instanceof McPkgContext)) f.set(a, new McPkgContext(orig));
            Log.i("activity.getPackageName sesudah = " + a.getPackageName());
        } catch (Throwable t) {
            Log.e("spoofActivityPackage gagal", t);
        }
    }

    /** V0.0.53: pasang tema Minecraft ke MainActivity sebelum onCreate (dan pastikan asset MC ikut di AssetManager activity). */
    static void applyMcTheme(android.app.Activity a) {
        try {
            if (!"com.mojang.minecraftpe.MainActivity".equals(a.getClass().getName())) return;
            spoofActivityPackage(a);
            addMcAssets(a); // AssetManager milik activity bisa beda dgn milik Application
            int theme = 0;
            try {
                android.content.pm.ActivityInfo ai = a.getPackageManager().getActivityInfo(
                        new android.content.ComponentName(MC_PKG, a.getClass().getName()), 0);
                theme = ai.getThemeResource();
                Log.i("tema MainActivity dari manifest MC: 0x" + Integer.toHexString(theme));
            } catch (Throwable t) {
                Log.e("getActivityInfo MC gagal", t);
            }
            if (theme == 0) {
                theme = mcInfo(a).theme;
                Log.i("tema dari ApplicationInfo MC: 0x" + Integer.toHexString(theme));
            }
            if (theme != 0) {
                a.setTheme(theme);
                String nm;
                try { nm = a.getResources().getResourceName(theme); } catch (Throwable t) { nm = "(nama tak terbaca: " + t + ")"; }
                Log.i("setTheme(0x" + Integer.toHexString(theme) + ") = " + nm);
            } else {
                Log.i("tema MC tidak ditemukan (0)");
            }
        } catch (Throwable t) {
            Log.e("applyMcTheme gagal", t);
        }
    }

    /**
     * V0.0.48: siapkan dex + asset + lib SEBELUM MainActivity asli di-instantiate
     * (dipindah dari GameActivity.onCreate yang sekarang sudah tidak pernah jalan
     * karena di-redirect oleh installActivityRedirect()).
     */
    public static void prepareGame(Context c) throws Exception {
        ClassLoader cl = c.getClassLoader();
        // V0.0.58: inject patched dex selalu, terlepas dari pairipDone/unified
        injectPatchedDex(c, cl);
        boolean dexDone = false, ok = false;
        if (direct != null && cl == direct) {
            try {
                if (!pairipDone) addMcDex(c, cl);
                dexDone = true;
                addMcAssets(c);
                logPairip(c);
                pairipInit(c, cl);
                loadDirect(cl, mcInfo(c), c);
                ok = true;
                Log.i("load langsung dari lib Minecraft asli OK");
            } catch (Throwable t) {
                Log.e("load langsung gagal, pakai salinan mclibs", t);
            }
        } else {
            Log.i("classloader langsung tidak aktif: " + directErr);
        }
        if (!ok) {
            File dir = new File(c.getFilesDir(), "mclibs");
            if (!dexDone) addMcDex(c, cl);
            addNativePath(cl, dir);
            Log.i("addNativePath OK");
            load(dir);
        }
        Log.i("semua lib ter-load");
        try {
            Method m = android.content.res.AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
            m.setAccessible(true);
            Object r = m.invoke(c.getAssets(), mcInfo(c).sourceDir);
            Log.i("addAssetPath -> " + r);
        } catch (Throwable t) {
            Log.e("addAssetPath gagal", t);
        }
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
    public static void loadDirect(ClassLoader cl, ApplicationInfo mc, android.content.Context c) throws Exception {
        File dir = new File(mc.nativeLibraryDir);
        Log.i("load langsung dari " + dir);
        if (unified && strategy != 5) {
            Set<String> done = new HashSet<>();
            try { preloadNeeded(cl, dir, "libminecraftpe.so", done, 0); }
            catch (Throwable t) { Log.e("preloadNeeded gagal", t); }
        }
        // V0.0.37: load stub libpairipcore sebelum libminecraftpe supaya linker
        // tidak load libpairipcore.so asli (yang crash saat cek lisensi lewat launcher).
        try {
            String stubDir = c.getApplicationInfo().nativeLibraryDir;
            File stub = new File(stubDir, "libpairipcore.so");
            if (stub.exists()) {
                Log.i("load stub pairipcore dari " + stub);
                nativeLoadFrom(cl, stub.getAbsolutePath());
                Log.i("OK: libpairipcore.so (stub)");
            } else {
                Log.i("stub pairipcore tidak ada di " + stubDir + ", skip");
            }
        } catch (Throwable t) {
            Log.e("load stub pairipcore gagal (lanjut saja)", t);
        }
        // V0.0.120: Conscrypt TIDAK dipasang di sini lagi (Minecraft asli hanya memasangnya di SDK < 29, lewat Ecdsa).
        // V0.0.44: load libmaesdk.so (prebuilt patched binary) sebelum preload dependencies.
        // Binary asli dari MC di-patch: DT_INIT, DT_INIT_ARRAY, DT_FINI_ARRAY dihapus dari dynamic section
        // supaya linker tidak panggil constructor sama sekali (cegah SIGILL), tapi semua symbol
        // (termasuk _ZTVN9Microsoft12Applications6Events16DebugEventSourceE dll.) tetap
        // tersedia sehingga libminecraftpe.so bisa resolve symbol saat di-load langsung.
        try {
            String stubDir = c.getApplicationInfo().nativeLibraryDir;
            File stub = new File(stubDir, "libmaesdk.so");
            if (stub.exists()) {
                Log.i("load stub maesdk dari " + stub);
                nativeLoadFrom(cl, stub.getAbsolutePath());
                Log.i("OK: libmaesdk.so (stub)");
                // V0.0.46: dynamic section .init_array/.fini_array dihapus dari libmaesdk
                // ini supaya linker TIDAK otomatis panggil constructor-nya (cegah SIGILL),
                // tapi relokasi tetap jalan normal jadi pointer constructor yang sudah
                // ter-relokasi masih ada di memori. Jalankan satu-satu lewat native helper
                // (libpairipcore_stub.c), skip yang crash, supaya state yang di-set
                // constructor yang AMAN tetap terpasang untuk dipakai libPlayFabMultiplayer.
                try {
                    try { String rp = new File(c.getFilesDir(), "mclibs/libpairipcore.so").getAbsolutePath(); Log.i("V0.0.114: runPairipInit -> " + runPairipInit(stub.getAbsolutePath(), rp)); } catch (Throwable t2) { Log.e("runPairipInit gagal (lanjut saja)", t2); }
                    int ok = runCtorsSafe(stub.getAbsolutePath());
                    Log.i("runCtorsSafe libmaesdk -> " + ok + " constructor berhasil jalan");
                } catch (Throwable t) {
                    Log.e("runCtorsSafe libmaesdk gagal (lanjut saja)", t);
                }
            } else {
                Log.i("stub maesdk tidak ada di " + stubDir + ", skip");
            }
        } catch (Throwable t) {
            Log.e("load stub maesdk gagal (lanjut saja)", t);
        }
        // V0.0.51: MainActivity.<clinit> memanggil System.loadLibrary("maesdk") / ("pairipcore").
        // Tanpa ini findLibrary() mengembalikan lib ASLI di folder Minecraft -> constructor-nya
        // jalan lagi -> SIGILL di libmaesdk.so. Dengan folder lib launcher (isi: stub) ditaruh
        // PALING DEPAN di native path classloader, loadLibrary menemukan path stub yang SAMA
        // dengan yang sudah di-nativeLoad di atas, jadi ART menganggapnya sudah ter-load (no-op).
        // lib lain (fmod, c++_shared, minecraftpe) tidak ada di folder launcher -> tetap ke folder MC.
        try {
            addNativePath(cl, new File(c.getApplicationInfo().nativeLibraryDir));
            Log.i("V0.0.51: native path depan = " + c.getApplicationInfo().nativeLibraryDir);
        } catch (Throwable t) {
            Log.e("V0.0.51: addNativePath stub gagal", t);
        }
        // V0.0.45: preload libPlayFabMultiplayer.so dari MC asli setelah maesdk stub siap.
        // Constructor libPlayFabMultiplayer memanggil function pointer di libmaesdk; kalau
        // linker load dia otomatis (DT_NEEDED dari libminecraftpe) SEBELUM maesdk stub
        // terdaftar, dia akan jump ke alamat yang belum ter-map -> SIGSEGV 0x001b5780.
        try {
            File pfm = new File(dir, "libPlayFabMultiplayer.so");
            if (pfm.exists()) {
                File patchedDir = new File(c.getFilesDir(), "mclibs_patched52");
                patchedDir.mkdirs();
                File patched = stripInitArray(pfm, patchedDir);
                Log.i("preload libPlayFabMultiplayer.so (patched) dari " + patched);
                // V0.0.47: dlopen() mentah, BUKAN nativeLoadFrom/System.load — supaya
                // ART tidak otomatis panggil JNI_OnLoad lib ini (itu yang crash, bukan
                // constructor-nya; constructor sudah dinetralkan oleh stripInitArray).
                int opened = dlopenOnly(patched.getAbsolutePath());
                if (opened == 0) throw new IOException("dlopen libPlayFabMultiplayer.so gagal");
                Log.i("OK (preload): libPlayFabMultiplayer.so (dlopen tanpa auto JNI_OnLoad)");
                try {
                    int ok = runCtorsSafe(patched.getAbsolutePath());
                    Log.i("runCtorsSafe libPlayFabMultiplayer -> " + ok + " constructor berhasil jalan");
                } catch (Throwable t) {
                    Log.e("runCtorsSafe libPlayFabMultiplayer gagal (lanjut saja)", t);
                }
                try {
                    int r = callJniOnLoadSafe(patched.getAbsolutePath(), "JNI_OnLoaX");
                    Log.i("V0.0.104: PlayFab JNI_OnLoad manual -> " + r + " " + jniFaultInfo());
                } catch (Throwable t) {
                    Log.e("V0.0.104: PlayFab JNI_OnLoad manual gagal", t);
                }
                // V0.0.52: MainActivity.<clinit> memanggil System.loadLibrary("PlayFabMultiplayer").
                // Tanpa ini findLibrary() mengembalikan lib ASLI di folder MC -> constructor +
                // JNI_OnLoad jalan lagi -> SIGSEGV 0x001b5780 (crash V0.0.51). Taruh folder salinan
                // patched di depan native path: path-nya sama dgn yang sudah di-dlopen, constructor
                // sudah dinetralkan, dan JNI_OnLoad-nya dinetralkan juga oleh stripInitArray().
                try {
                    addNativePath(cl, patchedDir);
                    Log.i("V0.0.52: native path depan += " + patchedDir);
                } catch (Throwable t) {
                    Log.e("V0.0.52: addNativePath patched gagal", t);
                }
            }
        } catch (Throwable t) {
            Log.e("preload libPlayFabMultiplayer.so gagal (lanjut saja)", t);
        }
        // V0.0.39: preload semua dependency via ELF DT_NEEDED traversal (post-order)
        // supaya setiap constructor jalan setelah semua depnya siap.
        // Ini meniru cara MC asli di-load oleh Android linker.
        {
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
        // V0.0.40: skip lib yang sudah ditangani stub (pairipcore, maesdk) supaya
        // path absolut MC tidak di-load ulang dan menimpa stub yang sudah terdaftar.
        // V0.0.47: skip juga libPlayFabMultiplayer.so — sudah di-dlopen manual di atas
        // (loadDirect) lewat dlopenOnly() supaya JNI_OnLoad-nya tidak dipanggil otomatis;
        // kalau di-preload lagi di sini lewat nativeLoadFrom, JNI_OnLoad tetap kepanggil
        // dan crash lagi.
        if (name.equals("libminecraftpe.so") || name.equals("libpairipcore.so")
                || name.equals("libmaesdk.so") || name.equals("libPlayFabMultiplayer.so")) return;
        try {
            Log.i("preload dependensi: " + name);
            nativeLoadFrom(cl, f.getAbsolutePath());
            Log.i("OK (preload): " + name);
        } catch (Throwable t) {
            Log.e("preload gagal: " + name, t);
        }
    }

    /**
     * V0.0.47: salin .so dan netralkan tag DT_INIT / DT_INIT_ARRAY di dynamic section
     * (ganti jadi tag tak dikenal supaya linker skip), persis seperti libmaesdk.so yang
     * sudah dipatch offline. libPlayFabMultiplayer.so diambil runtime dari device (bukan
     * di-bundle), jadi dipatch di sini saat dipakai, lalu constructor-nya dijalankan satu
     * per satu lewat runCtorsSafe() supaya yang crash di-skip, bukan nge-crash semua proses.
     */
    private static File stripInitArray(File src, File dstDir) throws IOException {
        File dst = new File(dstDir, src.getName());
        if (dst.exists() && dst.length() == src.length() && dst.lastModified() == src.lastModified()) {
            return dst;
        }
        copy(new FileInputStream(src), dst);
        try (RandomAccessFile raf = new RandomAccessFile(dst, "rw")) {
            byte[] h = new byte[64];
            raf.readFully(h);
            if (h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F' || h[4] != 1) {
                return dst; // hanya handle ELF32
            }
            ByteBuffer hb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            long phoff = hb.getInt(0x1C) & 0xFFFFFFFFL;
            int phentsize = hb.getShort(0x2A) & 0xFFFF;
            int phnum = hb.getShort(0x2C) & 0xFFFF;
            byte[] pt = new byte[phentsize * phnum];
            raf.seek(phoff);
            raf.readFully(pt);
            ByteBuffer pb = ByteBuffer.wrap(pt).order(ByteOrder.LITTLE_ENDIAN);
            long dynOff = -1, dynSz = 0;
            for (int i = 0; i < phnum; i++) {
                int o = i * phentsize;
                if (pb.getInt(o) == 2) { // PT_DYNAMIC
                    dynOff = pb.getInt(o + 4) & 0xFFFFFFFFL;
                    dynSz = pb.getInt(o + 16) & 0xFFFFFFFFL;
                    break;
                }
            }
            if (dynOff < 0) {
                Log.i("stripInitArray " + src.getName() + ": PT_DYNAMIC tidak ketemu");
                return dst;
            }
            int patched = 0;
            for (long o = 0; o + 8 <= dynSz; o += 8) {
                raf.seek(dynOff + o);
                byte[] e = new byte[8];
                raf.readFully(e);
                int tag = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
                if (tag == 0) break; // DT_NULL, selesai
                if (tag == 12 || tag == 25) { // DT_INIT, DT_INIT_ARRAY
                    raf.seek(dynOff + o);
                    byte[] neu = new byte[4];
                    ByteBuffer.wrap(neu).order(ByteOrder.LITTLE_ENDIAN).putInt(0x6ffffffa);
                    raf.write(neu);
                    patched++;
                }
            }
            Log.i("stripInitArray " + src.getName() + ": " + patched + " tag dinetralkan");
            // V0.0.52: ganti nama simbol "JNI_OnLoad" jadi "JNI_OnLoaX" (panjang sama) di semua
            // string table, supaya ART (dlsym "JNI_OnLoad") menganggap lib ini tidak punya
            // JNI_OnLoad dan tidak memanggilnya saat System.loadLibrary(). JNI_OnLoad lib ini
            // memang yang crash (lihat V0.0.47), dan sebelumnya juga tidak pernah dipanggil.
            byte[] all = new byte[(int) raf.length()];
            raf.seek(0);
            raf.readFully(all);
            byte[] key = "\0JNI_OnLoad\0".getBytes("ISO-8859-1");
            int hits = 0;
            for (int i = 0; i + key.length <= all.length; i++) {
                boolean m = true;
                for (int k = 0; k < key.length; k++) if (all[i + k] != key[k]) { m = false; break; }
                if (m) {
                    raf.seek(i + key.length - 2);
                    raf.write('X');
                    hits++;
                    i += key.length - 2;
                }
            }
            Log.i("stripInitArray " + src.getName() + ": JNI_OnLoad dinetralkan di " + hits + " tempat");
        }
        dst.setLastModified(src.lastModified());
        return dst;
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
            // V0.0.36: skip pairipInit sepenuhnya.
            // pairip VM (VMRunner) crash di strlen(0x7de5a84c) setelah startActivity
            // dicegat - native executeVM tidak cek Java exception pending, langsung
            // lanjut ke instruksi berikutnya dgn pointer invalid.
            // Biarkan native pairip (libpairipcore JNI_OnLoad via DT_NEEDED) jalan sendiri
            // tanpa Java-side VMRunner.
            //
            // V0.0.56 (dicoba, lalu DIBATALKAN): sempat jalanin realApplicationInit() di sini
            // dengan dugaan "License Error" datang dari PairIP (LicenseClientV3). Ternyata
            // "License Error" itu dari sistem licensing Minecraft SENDIRI (Play Licensing/
            // Billing API bawaan MC), bukan dari PairIP sama sekali -- jadi realApplicationInit
            // tidak menyelesaikan apa pun di sisi itu, dan malah membuat LicenseClient PairIP
            // (yang sekarang jadi ter-init) mencoba menampilkan LicenseActivity miliknya sendiri
            // lewat startActivity(), yang diblokir oleh spyContext() -> ActivityNotFoundException
            // tak tertangkap -> crash total (lebih parah dari sekadar dialog License Error).
            // Balik ke skip total: aman dari SIGSEGV VMRunner, dan tidak menambah crash baru.
            pairipDone = true;
            Log.i("earlyPairip: pairipInit dilewati (V0.0.36 - cegah VMRunner crash)");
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
     * Buat wrapper PackageManager yang:
     * 1. getPackageInfo(MC_PKG, GET_SIGNATURES / GET_SIGNING_CERTIFICATES) → return info + signature MC asli
     * 2. getInstallerPackageName(MC_PKG) → return "com.android.vending" (pura-pura dari Play Store)
     * Menggunakan subclass konkret karena PackageManager adalah abstract class, bukan interface.
     */
    private static PackageManager spoofPm(final PackageManager real) {
        return new android.content.pm.PackageManager() {
            // ===== method yang di-spoof =====
            @Override
            public PackageInfo getPackageInfo(String packageName, int flags)
                    throws NameNotFoundException {
                PackageInfo pi = real.getPackageInfo(packageName, flags);
                if (MC_PKG.equals(packageName)) {
                    if ((flags & 64) != 0) {
                        try { PackageInfo mc = real.getPackageInfo(MC_PKG, 64); pi.signatures = mc.signatures; } catch (Throwable ignored) {}
                    }
                    if (Build.VERSION.SDK_INT >= 28 && (flags & 134217728) != 0) {
                        try {
                            PackageInfo mc = real.getPackageInfo(MC_PKG, 134217728);
                            java.lang.reflect.Field sf = PackageInfo.class.getField("signingInfo");
                            sf.set(pi, sf.get(mc));
                        } catch (Throwable ignored) {}
                    }
                }
                return pi;
            }
            @Override
            public String getInstallerPackageName(String packageName) {
                if (MC_PKG.equals(packageName)) return "com.android.vending";
                return real.getInstallerPackageName(packageName);
            }

            // ===== semua abstract method lain → delegate ke real =====
            @Override public android.content.pm.ActivityInfo getActivityInfo(android.content.ComponentName component, int flags) throws NameNotFoundException { return real.getActivityInfo(component, flags); }
            @Override public android.graphics.drawable.Drawable getActivityIcon(android.content.ComponentName activityName) throws NameNotFoundException { return real.getActivityIcon(activityName); }
            @Override public android.graphics.drawable.Drawable getActivityIcon(android.content.Intent intent) throws NameNotFoundException { return real.getActivityIcon(intent); }
            @Override public android.graphics.drawable.Drawable getActivityBanner(android.content.ComponentName activityName) throws NameNotFoundException { return real.getActivityBanner(activityName); }
            @Override public android.graphics.drawable.Drawable getActivityBanner(android.content.Intent intent) throws NameNotFoundException { return real.getActivityBanner(intent); }
            @Override public android.graphics.drawable.Drawable getDefaultActivityIcon() { return real.getDefaultActivityIcon(); }
            @Override public android.graphics.drawable.Drawable getApplicationIcon(android.content.pm.ApplicationInfo info) { return real.getApplicationIcon(info); }
            @Override public android.graphics.drawable.Drawable getApplicationIcon(String packageName) throws NameNotFoundException { return real.getApplicationIcon(packageName); }
            @Override public android.graphics.drawable.Drawable getApplicationBanner(android.content.pm.ApplicationInfo info) { return real.getApplicationBanner(info); }
            @Override public android.graphics.drawable.Drawable getApplicationBanner(String packageName) throws NameNotFoundException { return real.getApplicationBanner(packageName); }
            @Override public android.graphics.drawable.Drawable getActivityLogo(android.content.ComponentName activityName) throws NameNotFoundException { return real.getActivityLogo(activityName); }
            @Override public android.graphics.drawable.Drawable getActivityLogo(android.content.Intent intent) throws NameNotFoundException { return real.getActivityLogo(intent); }
            @Override public android.graphics.drawable.Drawable getApplicationLogo(android.content.pm.ApplicationInfo info) { return real.getApplicationLogo(info); }
            @Override public android.graphics.drawable.Drawable getApplicationLogo(String packageName) throws NameNotFoundException { return real.getApplicationLogo(packageName); }
            @Override public android.graphics.drawable.Drawable getUserBadgedIcon(android.graphics.drawable.Drawable drawable, android.os.UserHandle user) { return real.getUserBadgedIcon(drawable, user); }
            @Override public android.graphics.drawable.Drawable getUserBadgedDrawableForDensity(android.graphics.drawable.Drawable drawable, android.os.UserHandle user, android.graphics.Rect badgeLocation, int badgeDensity) { return real.getUserBadgedDrawableForDensity(drawable, user, badgeLocation, badgeDensity); }
            @Override public CharSequence getUserBadgedLabel(CharSequence label, android.os.UserHandle user) { return real.getUserBadgedLabel(label, user); }
            @Override public CharSequence getText(String packageName, int resid, android.content.pm.ApplicationInfo appInfo) { return real.getText(packageName, resid, appInfo); }
            @Override public android.content.res.XmlResourceParser getXml(String packageName, int resid, android.content.pm.ApplicationInfo appInfo) { return real.getXml(packageName, resid, appInfo); }
            @Override public CharSequence getApplicationLabel(android.content.pm.ApplicationInfo info) { return real.getApplicationLabel(info); }
            @Override public android.content.pm.ApplicationInfo getApplicationInfo(String packageName, int flags) throws NameNotFoundException { return real.getApplicationInfo(packageName, flags); }
            @Override public android.content.pm.ActivityInfo getReceiverInfo(android.content.ComponentName component, int flags) throws NameNotFoundException { return real.getReceiverInfo(component, flags); }
            @Override public android.content.pm.ServiceInfo getServiceInfo(android.content.ComponentName component, int flags) throws NameNotFoundException { return real.getServiceInfo(component, flags); }
            @Override public android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName component, int flags) throws NameNotFoundException { return real.getProviderInfo(component, flags); }
            @Override public java.util.List<PackageInfo> getInstalledPackages(int flags) { return real.getInstalledPackages(flags); }
            @Override public java.util.List<PackageInfo> getPackagesHoldingPermissions(String[] permissions, int flags) { return real.getPackagesHoldingPermissions(permissions, flags); }
            @Override public int checkPermission(String permName, String packageName) { return real.checkPermission(permName, packageName); }
            @Override public boolean isPermissionRevokedByPolicy(String permName, String packageName) { return real.isPermissionRevokedByPolicy(permName, packageName); }
            @Override public boolean addPermission(android.content.pm.PermissionInfo info) { return real.addPermission(info); }
            @Override public boolean addPermissionAsync(android.content.pm.PermissionInfo info) { return real.addPermissionAsync(info); }
            @Override public void removePermission(String permName) { real.removePermission(permName); }
            @Override public int checkSignatures(String pkg1, String pkg2) { return real.checkSignatures(pkg1, pkg2); }
            @Override public int checkSignatures(int uid1, int uid2) { return real.checkSignatures(uid1, uid2); }
            @Override public String[] getPackagesForUid(int uid) { return real.getPackagesForUid(uid); }
            @Override public String getNameForUid(int uid) { return real.getNameForUid(uid); }
            @Override public java.util.List<android.content.pm.ApplicationInfo> getInstalledApplications(int flags) { return real.getInstalledApplications(flags); }
            @Override public boolean isInstantApp() { return real.isInstantApp(); }
            @Override public boolean isInstantApp(String packageName) { return real.isInstantApp(packageName); }
            @Override public int getInstantAppCookieMaxBytes() { return real.getInstantAppCookieMaxBytes(); }
            @Override public byte[] getInstantAppCookie() { return real.getInstantAppCookie(); }
            @Override public void clearInstantAppCookie() { real.clearInstantAppCookie(); }
            @Override public void updateInstantAppCookie(byte[] cookie) { real.updateInstantAppCookie(cookie); }
            @Override public String[] getSystemSharedLibraryNames() { return real.getSystemSharedLibraryNames(); }
            @Override public java.util.List<android.content.pm.SharedLibraryInfo> getSharedLibraries(int flags) { return real.getSharedLibraries(flags); }
            @Override public android.content.pm.ChangedPackages getChangedPackages(int sequenceNumber) { return real.getChangedPackages(sequenceNumber); }
            @Override public android.content.pm.FeatureInfo[] getSystemAvailableFeatures() { return real.getSystemAvailableFeatures(); }
            @Override public boolean hasSystemFeature(String featureName) { return real.hasSystemFeature(featureName); }
            @Override public boolean hasSystemFeature(String featureName, int version) { return real.hasSystemFeature(featureName, version); }
            @Override public android.content.pm.ResolveInfo resolveActivity(android.content.Intent intent, int flags) { return real.resolveActivity(intent, flags); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentActivities(android.content.Intent intent, int flags) { return real.queryIntentActivities(intent, flags); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentActivityOptions(android.content.ComponentName caller, android.content.Intent[] specifics, android.content.Intent intent, int flags) { return real.queryIntentActivityOptions(caller, specifics, intent, flags); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryBroadcastReceivers(android.content.Intent intent, int flags) { return real.queryBroadcastReceivers(intent, flags); }
            @Override public android.content.pm.ResolveInfo resolveService(android.content.Intent intent, int flags) { return real.resolveService(intent, flags); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentServices(android.content.Intent intent, int flags) { return real.queryIntentServices(intent, flags); }
            @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentContentProviders(android.content.Intent intent, int flags) { return real.queryIntentContentProviders(intent, flags); }
            @Override public android.content.pm.ProviderInfo resolveContentProvider(String name, int flags) { return real.resolveContentProvider(name, flags); }
            @Override public java.util.List<android.content.pm.ProviderInfo> queryContentProviders(String processName, int uid, int flags) { return real.queryContentProviders(processName, uid, flags); }
            @Override public android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName className, int flags) throws NameNotFoundException { return real.getInstrumentationInfo(className, flags); }
            @Override public java.util.List<android.content.pm.InstrumentationInfo> queryInstrumentation(String targetPackage, int flags) { return real.queryInstrumentation(targetPackage, flags); }
            @Override public android.content.res.Resources getResourcesForActivity(android.content.ComponentName activityName) throws NameNotFoundException { return real.getResourcesForActivity(activityName); }
            @Override public android.content.res.Resources getResourcesForApplication(android.content.pm.ApplicationInfo app) throws NameNotFoundException { return real.getResourcesForApplication(app); }
            @Override public android.content.res.Resources getResourcesForApplication(String appPackageName) throws NameNotFoundException { return real.getResourcesForApplication(appPackageName); }
            @Override public android.content.pm.PackageInfo getPackageArchiveInfo(String archiveFilePath, int flags) { return real.getPackageArchiveInfo(archiveFilePath, flags); }
            @Override public void verifyPendingInstall(int id, int verificationCode) { real.verifyPendingInstall(id, verificationCode); }
            @Override public void extendVerificationTimeout(int id, int verificationCodeAtTimeout, long millisecondsToDelay) { real.extendVerificationTimeout(id, verificationCodeAtTimeout, millisecondsToDelay); }
            @Override public android.content.pm.PermissionInfo getPermissionInfo(String permName, int flags) throws NameNotFoundException { return real.getPermissionInfo(permName, flags); }
            @Override public java.util.List<android.content.pm.PermissionInfo> queryPermissionsByGroup(String group, int flags) throws NameNotFoundException { return real.queryPermissionsByGroup(group, flags); }
            @Override public android.content.pm.PermissionGroupInfo getPermissionGroupInfo(String name, int flags) throws NameNotFoundException { return real.getPermissionGroupInfo(name, flags); }
            @Override public java.util.List<android.content.pm.PermissionGroupInfo> getAllPermissionGroups(int flags) { return real.getAllPermissionGroups(flags); }
            @Override public void setApplicationCategoryHint(String packageName, int categoryHint) { real.setApplicationCategoryHint(packageName, categoryHint); }
            @Override public boolean isSafeMode() { return real.isSafeMode(); }
            @Override public boolean canRequestPackageInstalls() { return real.canRequestPackageInstalls(); }
            @Override public void setApplicationEnabledSetting(String packageName, int newState, int flags) { real.setApplicationEnabledSetting(packageName, newState, flags); }
            @Override public int getApplicationEnabledSetting(String packageName) { return real.getApplicationEnabledSetting(packageName); }
            @Override public void setComponentEnabledSetting(android.content.ComponentName componentName, int newState, int flags) { real.setComponentEnabledSetting(componentName, newState, flags); }
            @Override public int getComponentEnabledSetting(android.content.ComponentName componentName) { return real.getComponentEnabledSetting(componentName); }
            @Override public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage versionedPackage, int flags) throws NameNotFoundException { return real.getPackageInfo(versionedPackage, flags); }

            // ===== V0.0.30: abstract method yang sebelumnya belum di-override =====
            @Override public android.content.Intent getLaunchIntentForPackage(String packageName) { return real.getLaunchIntentForPackage(packageName); }
            @Override public android.content.Intent getLeanbackLaunchIntentForPackage(String packageName) { return real.getLeanbackLaunchIntentForPackage(packageName); }
            @Override public android.content.pm.PackageInstaller getPackageInstaller() { return real.getPackageInstaller(); }
            @Override public String[] canonicalToCurrentPackageNames(String[] names) { return real.canonicalToCurrentPackageNames(names); }
            @Override public String[] currentToCanonicalPackageNames(String[] names) { return real.currentToCanonicalPackageNames(names); }
            @Override public int[] getPackageGids(String packageName) throws NameNotFoundException { return real.getPackageGids(packageName); }
            @Override public int[] getPackageGids(String packageName, int flags) throws NameNotFoundException { return real.getPackageGids(packageName, flags); }
            @Override public int getPackageUid(String packageName, int flags) throws NameNotFoundException { return real.getPackageUid(packageName, flags); }
            @Override public android.graphics.drawable.Drawable getDrawable(String packageName, int resid, ApplicationInfo appInfo) { return real.getDrawable(packageName, resid, appInfo); }
            @Override public void setInstallerPackageName(String targetPackage, String installerPackageName) { real.setInstallerPackageName(targetPackage, installerPackageName); }
            @Override public void addPackageToPreferred(String packageName) { real.addPackageToPreferred(packageName); }
            @Override public void removePackageFromPreferred(String packageName) { real.removePackageFromPreferred(packageName); }
            @Override public java.util.List<PackageInfo> getPreferredPackages(int flags) { return real.getPreferredPackages(flags); }
            @Override public void addPreferredActivity(android.content.IntentFilter filter, int match, android.content.ComponentName[] set, android.content.ComponentName activity) { real.addPreferredActivity(filter, match, set, activity); }
            @Override public void clearPackagePreferredActivities(String packageName) { real.clearPackagePreferredActivities(packageName); }
            @Override public int getPreferredActivities(java.util.List<android.content.IntentFilter> outFilters, java.util.List<android.content.ComponentName> outActivities, String packageName) { return real.getPreferredActivities(outFilters, outActivities, packageName); }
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
                // V0.0.35: lempar ActivityNotFoundException supaya native executeVM dapat exception
                // yang expected (bukan silent void return) -> cegah SIGSEGV di strlen.
                throw new android.content.ActivityNotFoundException(
                        "Prismarine: play.google.com diblokir");
            }
            @Override public void startActivity(android.content.Intent intent, android.os.Bundle opts) {
                Log.e("!!! PAIRIP memanggil startActivity(opts): " + intent,
                        new Throwable("stack trace pemanggil startActivity(opts)"));
                throw new android.content.ActivityNotFoundException(
                        "Prismarine: play.google.com diblokir (opts)");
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
        // V0.0.33: tunggu thread internal libpairipcore selesai.
        // VMRunner.job selesai tidak berarti semua thread pairipcore selesai
        // (ada thread async lain di pairipcore yang bisa crash di strlen saat
        //  libminecraftpe di-load terlalu cepat).
        try {
            long extra = 2500;
            Log.i("waitPairip extra: " + extra + " ms");
            Thread.sleep(extra);
            Log.i("waitPairip extra selesai");
        } catch (InterruptedException ignored) {}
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
    /**
     * V0.0.65: Patch license via static field GooglePlayStore.
     *
     * Dari hasil decompile base.apk (jadx), GooglePlayStore punya dua static field:
     *   - mReceivedLicenseResponse (default false) — MC nunggu ini true sebelum lanjut
     *   - mVerifiedLicense (default true) — kalau false → License Error
     *
     * Kalau checkAccess() dapat dontAllow/applicationError, callback set:
     *   updateLicenseStatus(true, false) → mReceivedLicenseResponse=true, mVerifiedLicense=false
     * → License Error dialog muncul.
     *
     * Solusi: set kedua field ke true secepat mungkin (polling 50ms) sebelum/sesaat
     * setelah callback sempat set mVerifiedLicense=false. Class baru loaded saat
     * GooglePlayStore dibuat di MainActivity, jadi window-nya sempit — interval 50ms
     * cukup untuk selalu menang.
     */
    public static void startLicensePatcher(final ClassLoader cl) {
        Thread t = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 120000; // V0.0.85: 120 detik // 60 detik
            int attempts = 0;
            boolean patched = false;
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(20);
                    patched = tryPatchLicense(cl);
                    attempts++;
                    if (patched) {
                        if (attempts == 1 || attempts % 100 == 0) Log.i("licensePatcher: OK setelah " + attempts + " percobaan"); // V0.0.85: tidak break, terus jaga sampai game selesai load
                        
                    }
                } catch (InterruptedException e) {
                    break;
                } catch (Throwable e) {
                    // terus coba
                }
            }
            Log.i("licensePatcher: selesai");
        }, "license-patcher");
        t.setDaemon(true);
        t.start();
        Log.i("licensePatcher: thread dimulai");
    }

    private static boolean tryPatchLicense(ClassLoader cl) throws Exception {
        // V0.0.65: patch dua static field di GooglePlayStore langsung.
        // mReceivedLicenseResponse dan mVerifiedLicense keduanya static boolean,
        // tidak perlu instance sama sekali.
        Class<?> storeClass;
        try {
            storeClass = Class.forName(
                "com.mojang.minecraftpe.store.googleplay.GooglePlayStore", false, cl);
        } catch (ClassNotFoundException e) {
            return false; // belum loaded, coba lagi
        }

        try {
            Field received = storeClass.getDeclaredField("mReceivedLicenseResponse");
            Field verified  = storeClass.getDeclaredField("mVerifiedLicense");
            received.setAccessible(true);
            verified.setAccessible(true);
            received.set(null, true);
            verified.set(null, true);
            return true;
        } catch (Throwable e) {
            Log.i("licensePatcher: set static field gagal: " + e);
            return false;
        }
    }

    /**
     * V0.0.62: injectPatchedDex — tetap extract file untuk kompatibilitas,
     * tapi tidak lagi inject ke dexElements (tidak efektif di Android 14).
     * Patch license sekarang dilakukan via startLicensePatcher().
     */
    public static void injectPatchedDex(Context c, ClassLoader cl) {
        // Extract patched dex ke disk (untuk referensi / debug)
        try {
            File patchedDir = new File(c.getFilesDir(), "mcpatched");
            patchedDir.mkdirs();
            File patchedDex = new File(patchedDir, "classes3.dex");
            try (java.io.InputStream assetIn = c.getAssets().open("classes3.patched.dex")) {
                byte[] buf = new byte[65536];
                int n;
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                while ((n = assetIn.read(buf)) > 0) baos.write(buf, 0, n);
                byte[] data = baos.toByteArray();
                if (!patchedDex.exists() || patchedDex.length() != data.length) {
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(patchedDex)) {
                        fos.write(data);
                    }
                    Log.i("patched dex disalin ke " + patchedDex + " (" + data.length + " byte)");
                } else {
                    Log.i("patched dex sudah ada: " + patchedDex);
                }
            }
        } catch (Throwable t) {
            Log.e("injectPatchedDex: extract gagal", t);
        }

        // V0.0.62: gunakan runtime reflection patch instead
        startLicensePatcher(cl);
    }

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

    public static void startXalDiag(final Context c) {
        new Thread(() -> {
            try { Thread.sleep(8000); } catch (InterruptedException e) { return; }
            ClassLoader cl = c.getClassLoader();
            File dir = c.getFilesDir();
            // V0.0.123: catat asal + API class Java XAL yang dipakai game (harus dari dex Minecraft, bukan launcher)
            for (String cn : new String[]{"com.microsoft.xal.androidjava.Storage", "com.microsoft.xal.crypto.Ecdsa",
                    "com.microsoft.xal.crypto.EccPubKey", "com.microsoft.xal.crypto.ShaHasher",
                    "com.microsoft.xal.browser.BrowserSelector", "com.microsoft.xal.browser.BrowserLaunchActivity",
                    "com.microsoft.xal.browser.WebKitWebViewController", "com.microsoft.xal.browser.IntentHandler"}) {
                try {
                    Class<?> k = Class.forName(cn, false, cl);
                    StringBuilder sb = new StringBuilder();
                    for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                        if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) sb.append("static ");
                        sb.append(m.getName()).append(java.util.Arrays.toString(m.getParameterTypes()).replace("class ", "")).append("; ");
                    }
                    Log.i("xalDiag: " + cn + " loader=" + k.getClassLoader() + " api=" + sb);
                } catch (Throwable t) { Log.e("xalDiag: class " + cn + " tidak bisa dimuat", t); }
            }
            try {
                Class<?> st = Class.forName("com.microsoft.xal.androidjava.Storage", false, cl);
                Object p = st.getMethod("getStoragePath", Context.class).invoke(null, c);
                Log.i("xalDiag: Storage.getStoragePath = " + p);
                dir = new File(String.valueOf(p));
                String[] l = dir.list();
                Log.i("xalDiag: isi path = " + (l == null ? "null" : java.util.Arrays.toString(l)));
            } catch (Throwable t) { Log.e("xalDiag: Storage gagal", t); }
            try {
                Class<?> ec = Class.forName("com.microsoft.xal.crypto.Ecdsa", false, cl);
                Object e = ec.getMethod("restoreKeyAndId", Context.class).invoke(null, c);
                Log.i("xalDiag: Ecdsa.restoreKeyAndId = " + (e == null ? "NULL (prefs kosong/rusak)" : "OK id=" + ec.getMethod("getUniqueId").invoke(e)));
            } catch (Throwable t) { Log.e("xalDiag: Ecdsa gagal", t); }
            try { Class<?> ec2 = Class.forName("com.microsoft.xal.crypto.Ecdsa", true, cl); Object e2 = ec2.getDeclaredConstructor().newInstance(); ec2.getMethod("generateKey", String.class).invoke(e2, "diag"); Log.i("xalDiag: generateKey OK, provider SC=" + java.security.Security.getProvider("SC")); } catch (Throwable t) { Log.e("xalDiag: generateKey GAGAL (cek provider SC)", t); }
            try {
                File[] fs = dir.listFiles();
                if (fs != null) for (File f : fs) {
                    if (!f.getName().contains(".RETAIL.User.")) continue;
                    byte[] buf = new byte[(int) f.length()];
                    try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { in.read(buf); }
                    org.json.JSONArray arr = new org.json.JSONObject(new String(buf, "UTF-8")).getJSONArray("tokens");
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject o = arr.getJSONObject(i);
                        org.json.JSONObject td = o.getJSONObject("TokenData");
                        Log.i("xalDiag: token " + o.optString("RelyingParty") + " type=" + o.optString("IdentityType")
                                + " issue=" + td.optString("IssueInstant") + " notAfter=" + td.optString("NotAfter")
                                + " user=" + o.optString("MsaUserId"));
                    }
                }
                java.text.SimpleDateFormat u = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
                u.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                Log.i("xalDiag: sekarang UTC = " + u.format(new java.util.Date()));
                if (fs != null) for (File f : fs) {
                    String n = f.getName();
                    if (!n.startsWith("Xal.") || n.contains(".RETAIL.User.")) continue;
                    byte[] b = new byte[(int) f.length()];
                    try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { in.read(b); }
                    org.json.JSONObject j = new org.json.JSONObject(new String(b, "UTF-8"));
                    java.util.Iterator<String> it = j.keys();
                    StringBuilder sb = new StringBuilder();
                    while (it.hasNext()) { String k = it.next(); sb.append(k).append(' '); }
                    Log.i("xalDiag: " + n + " keys=[" + sb.toString().trim() + "]"
                            + (j.has("access_tokens") ? " msa_xal_expires=" + j.getJSONArray("access_tokens").getJSONObject(0).optString("xal_expires") : ""));
                }
            } catch (Throwable t) { Log.e("xalDiag: baca token gagal", t); }
            try {
                java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL("https://user.auth.xboxlive.com/").openConnection();
                h.setConnectTimeout(8000); h.setReadTimeout(8000);
                Log.i("xalDiag: HTTPS xbox code=" + h.getResponseCode());
            } catch (Throwable t) { Log.e("xalDiag: HTTPS gagal", t); }
            java.util.Map<String, Long> seen = new java.util.HashMap<>();
            File[] first = dir.listFiles();
            if (first != null) for (File f : first) if (f.getName().startsWith("Xal.")) seen.put(f.getName(), f.lastModified());
            for (int i = 0; i < 12; i++) {
                try { Thread.sleep(10000); } catch (InterruptedException e) { return; }
                File[] now = dir.listFiles();
                java.util.Set<String> alive = new java.util.HashSet<>();
                if (now != null) for (File f : now) {
                    String n = f.getName();
                    if (!n.startsWith("Xal.")) continue;
                    alive.add(n);
                    Long old = seen.get(n);
                    if (old == null) { Log.i("xalWatch: file BARU " + n + " " + f.length() + "B"); seen.put(n, f.lastModified()); }
                    else if (old != f.lastModified()) { Log.i("xalWatch: file DIUBAH oleh XAL " + n + " " + f.length() + "B"); seen.put(n, f.lastModified()); }
                }
                for (String n : new java.util.ArrayList<>(seen.keySet())) {
                    if (!alive.contains(n)) { Log.i("xalWatch: file DIHAPUS oleh XAL " + n); seen.remove(n); }
                }
            }
            Log.i("xalWatch: selesai (2 menit)");
        }, "xal-diag").start();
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
