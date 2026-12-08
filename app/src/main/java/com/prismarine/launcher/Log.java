package com.prismarine.launcher;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Log ke 3 tempat sekaligus:
 *  1. Logcat (console)  tag "PrismarineLauncher"
 *  2. File di Download/Prismarine Launcher/logs (kalau izin storage ada)
 *  3. File di Android/data/<package>/files/logs dan filesDir/logs (cadangan)
 */
public final class Log {
    private static final String TAG = "PrismarineLauncher";
    private static final int KEEP_FILES = 12;
    private static final int MAX_BUFFER = 300_000;

    private static final Object LOCK = new Object();
    private static final StringBuilder buffer = new StringBuilder();
    private static final Map<File, Writer> sinks = new LinkedHashMap<>();
    private static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static Context app;
    private static String proc = "launcher";
    private static String fileName;

    private Log() {}

    public static void init(Context c, String process) {
        synchronized (LOCK) {
            if (app != null) return;
            Context a = c.getApplicationContext();
            app = a != null ? a : c;
            proc = process;
            fileName = proc + "-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".log";
            addSinks();
        }
        installCrashHandler();
        i("==== Prismarine Launcher " + versionName() + " (" + proc + ") pid=" + android.os.Process.myPid() + " ====");
        i("Device: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                + " (SDK " + Build.VERSION.SDK_INT + "), ABI " + Arrays.toString(Build.SUPPORTED_ABIS));
        i("File log: " + sinkPaths());
    }

    /** Panggil setelah izin storage diberikan agar log ikut masuk ke folder Download. */
    public static void refresh() {
        synchronized (LOCK) {
            if (app != null) addSinks();
        }
    }

    public static void d(String m) { android.util.Log.d(TAG, m); write("D", m, null); }
    public static void i(String m) { android.util.Log.i(TAG, m); write("I", m, null); }
    public static void e(String m) { android.util.Log.e(TAG, m); write("E", m, null); }
    public static void e(String m, Throwable t) { android.util.Log.e(TAG, m, t); write("E", m, t); }

    // ---------------------------------------------------------------- sinks
    private static String versionName() {
        try { return app.getPackageManager().getPackageInfo(app.getApplicationInfo().packageName, 0).versionName; }
        catch (Throwable t) { return "?"; }
    }

    private static boolean canWritePublic() {
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) return false;
        if (Build.VERSION.SDK_INT < 23) return true;
        return app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Folder log yang dipakai Log (dipakai juga oleh DebugHub). Kosong kalau Log.init() belum dipanggil. */
    public static List<File> logDirs() {
        if (app == null) return new ArrayList<>();
        try {
            return candidateDirs();
        } catch (Throwable t) {
            List<File> l = new ArrayList<>();
            l.add(new File(app.getFilesDir(), "logs"));
            return l;
        }
    }

    private static List<File> candidateDirs() {
        List<File> l = new ArrayList<>();
        if (canWritePublic()) {
            l.add(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "Prismarine Launcher/logs"));
        }
        File ext = app.getExternalFilesDir(null);
        if (ext != null) l.add(new File(ext, "logs"));
        l.add(new File(app.getFilesDir(), "logs"));
        return l;
    }

    private static void addSinks() {
        for (File dir : candidateDirs()) {
            File f = new File(dir, fileName);
            if (sinks.containsKey(f)) continue;
            try {
                dir.mkdirs();
                if (!dir.isDirectory()) continue;
                Writer w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8"));
                w.write(buffer.toString());
                w.flush();
                sinks.put(f, w);
                prune(dir);
            } catch (Throwable ignored) { }
        }
    }

    private static String sinkPaths() {
        synchronized (LOCK) {
            StringBuilder sb = new StringBuilder();
            for (File f : sinks.keySet()) sb.append(f.getAbsolutePath()).append("  ");
            return sb.toString().trim();
        }
    }

    private static void prune(File dir) {
        File[] fs = dir.listFiles((d, n) -> n.startsWith(proc + "-") && n.endsWith(".log"));
        if (fs == null || fs.length <= KEEP_FILES) return;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int k = KEEP_FILES; k < fs.length; k++) fs[k].delete();
    }

    private static void write(String level, String msg, Throwable t) {
        synchronized (LOCK) {
            String line = TS.format(new Date()) + " " + level + "/" + proc + ": " + msg + "\n";
            if (t != null) line += stack(t);
            if (buffer.length() < MAX_BUFFER) buffer.append(line);
            for (Writer w : sinks.values()) {
                try { w.write(line); w.flush(); } catch (Throwable ignored) { }
            }
        }
    }

    private static String stack(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((th, ex) -> {
            e("FATAL: exception tak tertangani di thread '" + th.getName() + "'", ex);
            if (ex instanceof IllegalStateException) {
                String msg = ex.getMessage();
                if (msg != null && msg.contains("FirebaseApp")) return;
            }
            // V0.0.123: launcher tidak membawa komponen Firebase Messaging, jadi thread token notifikasi
            // Minecraft (NotificationListenerService.retrieveDeviceToken) melempar NPE dan membunuh game
            // ~25 detik setelah dibuka. Notifikasi push tidak dipakai; biarkan thread itu mati saja.
            if (ex instanceof NullPointerException) {
                String msg = ex.getMessage();
                if (msg != null && msg.contains("Firebase Messaging")) return;
            }
            if (prev != null) prev.uncaughtException(th, ex);
        });
    }

    /** Tulis file sampingan (mis. maps-last.log) ke semua folder log. Dipakai untuk diagnosa crash native. */
    public static void side(String name, byte[] data) {
        List<File> dirs = new ArrayList<>();
        synchronized (LOCK) {
            for (File f : sinks.keySet()) dirs.add(f.getParentFile());
        }
        for (File dir : dirs) {
            try (FileOutputStream fo = new FileOutputStream(new File(dir, name))) {
                fo.write(data);
            } catch (Throwable ignored) { }
        }
    }

    /**
     * V0.0.83: catat daftar file di filesDir + shared_prefs (nama, ukuran, waktu) ke launcher log,
     * supaya kelihatan file XAL apa yang dibuat game dan di folder mana. Isi token TIDAK dicatat.
     */
    public static void dumpAppFiles() {
        new Thread(() -> {
            try {
                if (app == null) return;
                SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.US);
                File fd = app.getFilesDir();
                i("== files tree: " + fd + " ==");
                walkTree(fd, fd, 0, f);
                File sp = new File(app.getApplicationInfo().dataDir, "shared_prefs");
                i("== shared_prefs: " + sp + " ==");
                File[] ps = sp.listFiles();
                if (ps != null) for (File p : ps) {
                    if (!p.getName().toLowerCase(Locale.US).contains("xal")) continue;
                    i("  " + p.getName() + " " + p.length() + "B " + f.format(new Date(p.lastModified())));
                    try {
                        String x = new String(java.nio.file.Files.readAllBytes(p.toPath()), "UTF-8");
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("name=\"([^\"]+)\"[^>]*>([^<]*)<").matcher(x);
                        while (m.find()) i("    key=" + m.group(1) + " len=" + m.group(2).length());
                    } catch (Throwable ignored) { }
                }
            } catch (Throwable t) {
                e("dump files gagal", t);
            }
        }, "files-dump").start();
    }

    private static void walkTree(File root, File dir, int depth, SimpleDateFormat f) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        for (File x : fs) {
            String rel = x.getAbsolutePath().substring(root.getAbsolutePath().length());
            String n = x.getName();
            if (x.isDirectory()) {
                i("  [dir] " + rel);
                if (depth < 4 && !n.equals("mclibs") && !n.startsWith("mclibs_") && !n.equals("logs")
                        && !n.equals("crash")) walkTree(root, x, depth + 1, f);
            } else {
                i("  " + rel + " " + x.length() + "B " + f.format(new Date(x.lastModified())));
            }
        }
    }

    // ---------------------------------------------------------------- xal live
    private static volatile boolean xalStreaming;
    private static final List<Writer> XAL_WS = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** V0.0.125: catat satu baris status ke log game DAN xal-live.log (logcat tidak punya log XAL native). */
    public static void xal(String msg) {
        i(msg);
        String ln = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(new java.util.Date())
                + " XALNET " + msg + "\n";
        for (Writer w : XAL_WS) {
            try { synchronized (w) { w.write(ln); w.flush(); } } catch (Throwable ignored) { }
        }
    }

    /**
     * V0.0.115: stream logcat baris XAL/login ke xal-live.log SECARA LIVE selama game jalan,
     * jadi tidak kena batas ring buffer logcat / batas 30000 baris. Dipanggil di proses :game.
     * File ditimpa tiap game dibuka. Kirim file ini kalau Sign in gagal.
     */
    public static void startXalStream() {
        if (xalStreaming) return;
        xalStreaming = true;
        final List<File> dirs = new ArrayList<>();
        synchronized (LOCK) {
            for (File f : sinks.keySet()) dirs.add(f.getParentFile());
        }
        new Thread(() -> {
            List<Writer> ws = XAL_WS;
            Process p = null;
            try {
                for (File dir : dirs) {
                    try {
                        ws.add(new OutputStreamWriter(new FileOutputStream(new File(dir, "xal-live.log")), "UTF-8"));
                    } catch (Throwable ignored) { }
                }
                java.util.regex.Pattern xp = java.util.regex.Pattern.compile(
                        "(?i)xal|xbl|xsts|mooshroom|BrowserLaunch|WebKitWebView|IntentHandler|ms-xal|NetworkObserver|libHttpClient|HCTrace|xboxlive"
                        + "|sign.?in|device token|title token|SecurityException|ActivityNotFound|Permission Denial");
                p = new ProcessBuilder("logcat", "-v", "threadtime", "-T", "1")
                        .redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
                    String ln;
                    while ((ln = r.readLine()) != null) {
                        if (ln.contains("Braze") || ln.contains("PrismarineLauncher")) continue;
                        if (!xp.matcher(ln).find()) continue;
                        for (Writer w : ws) {
                            try { w.write(ln); w.write('\n'); w.flush(); } catch (Throwable ignored) { }
                        }
                    }
                }
            } catch (Throwable t) {
                e("xal stream gagal", t);
            } finally {
                if (p != null) p.destroy();
                for (Writer w : ws) { try { w.close(); } catch (Throwable ignored) { } }
            }
        }, "xal-live-log").start();
    }

    // ---------------------------------------------------------------- logcat
    /** Simpan isi logcat (termasuk "Fatal signal" dari crash native) ke logcat-last.log. */
    public static void dumpLogcat() {
        new Thread(() -> {
            try {
                Process p = new ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "30000")
                        .redirectErrorStream(true).start();
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                try (InputStream in = p.getInputStream()) {
                    byte[] b = new byte[8192];
                    int n;
                    while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                }
                p.waitFor();
                byte[] data = bo.toByteArray();
                List<File> dirs = new ArrayList<>();
                synchronized (LOCK) {
                    for (File f : sinks.keySet()) dirs.add(f.getParentFile());
                }
                for (File dir : dirs) {
                    try (FileOutputStream fo = new FileOutputStream(new File(dir, "logcat-last.log"))) {
                        fo.write(data);
                    } catch (Throwable ignored) { }
                }
                // V0.0.102: logcat dibanjiri spam Braze, jadi simpan baris XAL/login terpisah ke xal-last.log
                String all = new String(data, "UTF-8");
                StringBuilder xb = new StringBuilder();
                java.util.regex.Pattern xp = java.util.regex.Pattern.compile(
                        "(?i)xal|xbl|xsts|mooshroom|BrowserLaunch|WebKitWebView|IntentHandler|msa|sign.?in|login|auth|device token|title token|ecdsa");
                for (String ln : all.split("\n")) {
                    if (ln.contains("Braze")) continue;
                    if (xp.matcher(ln).find()) xb.append(ln).append('\n');
                }
                for (File dir : dirs) {
                    try (FileOutputStream fo = new FileOutputStream(new File(dir, "xal-last.log"))) {
                        fo.write(xb.toString().getBytes("UTF-8"));
                    } catch (Throwable ignored) { }
                }
                String crash = extractCrash(all);
                crash = crash + exportCrashDumps(dirs);
                for (File dir : dirs) {
                    try (FileOutputStream fo = new FileOutputStream(new File(dir, "crash-last.log"))) {
                        fo.write(crash.getBytes("UTF-8"));
                    } catch (Throwable ignored) { }
                }
                android.util.Log.i(TAG, "logcat disimpan (" + data.length + " byte)");
            } catch (Throwable t) {
                e("dump logcat gagal", t);
            }
        }, "logcat-dump").start();
    }

    /**
     * V0.0.80: Breakpad di Minecraft menangkap sinyal sendiri, jadi logcat tidak punya "Fatal signal".
     * Salin dump terbaru dari <data>/crash ke folder log dan baca sinyal + modul penyebabnya.
     */
    private static String exportCrashDumps(List<File> dirs) {
        StringBuilder sb = new StringBuilder();
        try {
            if (app == null) return "";
            File cdir = new File(app.getApplicationInfo().dataDir, "crash");
            File[] fs = cdir.listFiles((d, n) -> n.endsWith(".dmp"));
            if (fs == null || fs.length == 0) return "";
            Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (int k = 0; k < Math.min(fs.length, 3); k++) {
                File f = fs[k];
                byte[] d = new byte[(int) Math.min(f.length(), 64L * 1024 * 1024)];
                try (DataInputStream in = new DataInputStream(new FileInputStream(f))) { in.readFully(d); }
                for (File dir : dirs) {
                    try (FileOutputStream fo = new FileOutputStream(new File(dir, "crash-" + f.getName()))) {
                        fo.write(d);
                    } catch (Throwable ignored) { }
                }
                sb.append("\n== dump ").append(f.getName()).append(" (")
                  .append(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(f.lastModified())))
                  .append(", ").append(f.length()).append(" byte) ==\n").append(parseMinidump(d));
            }
        } catch (Throwable t) {
            sb.append("\n(export dump gagal: ").append(t).append(")\n");
        }
        return sb.toString();
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 255) | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24;
    }
    private static long le64(byte[] b, int o) {
        return (le32(b, o) & 0xffffffffL) | ((long) le32(b, o + 4) << 32);
    }

    /** Parser minidump minimal: sinyal, alamat crash, dan modul yang memuat alamat itu. */
    private static String parseMinidump(byte[] b) {
        try {
            if (b.length < 32 || le32(b, 0) != 0x504d444d) return "(bukan minidump)\n";
            int n = le32(b, 8), dir = le32(b, 12);
            long code = -1, addr = 0; int excTid = 0;
            int modRva = -1;
            for (int i = 0; i < n; i++) {
                int e = dir + i * 12;
                int type = le32(b, e), rva = le32(b, e + 8);
                if (type == 6) { excTid = le32(b, rva); code = le32(b, rva + 8) & 0xffffffffL; addr = le64(b, rva + 24); }
                if (type == 4) modRva = rva;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("sinyal/kode=").append(code).append(" (11=SIGSEGV, 6=SIGABRT, 7=SIGBUS, 4=SIGILL)")
              .append(" thread=").append(excTid).append(" alamat=0x").append(Long.toHexString(addr)).append('\n');
            if (modRva > 0) {
                int cnt = le32(b, modRva);
                for (int i = 0; i < cnt; i++) {
                    int m = modRva + 4 + i * 108;
                    long base = le64(b, m); long size = le32(b, m + 8) & 0xffffffffL;
                    if (addr >= base && addr < base + size) {
                        int nr = le32(b, m + 20); int len = le32(b, nr);
                        String name = new String(b, nr + 4, len, "UTF-16LE");
                        sb.append("modul=").append(name).append(" offset=0x")
                          .append(Long.toHexString(addr - base)).append('\n');
                    }
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "(parse dump gagal: " + t + ")\n";
        }
    }

    /** Ambil crash native terakhir: baris "Fatal signal" + semua baris tag DEBUG (backtrace). */
    private static String extractCrash(String text) {
        String[] lines = text.split("\n");
        int last = -1;
        for (int i = 0; i < lines.length; i++) if (lines[i].contains("Fatal signal")) last = i;
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(last, 0); i < lines.length; i++) {
            String l = lines[i];
            if (i == last || l.contains(" F DEBUG ")) sb.append(l).append('\n');
        }
        return sb.length() == 0 ? "(tidak ada crash native di logcat)\n" : sb.toString();
    }

    // ---------------------------------------------------------------- baca log
    public static String readForDisplay(int maxChars) {
        File dir = null;
        synchronized (LOCK) {
            for (File f : sinks.keySet()) { dir = f.getParentFile(); break; }
        }
        if (dir == null) return "(log belum ada)";
        StringBuilder sb = new StringBuilder("Folder: " + dir + "\n\n");
        appendTail(sb, new File(dir, "crash-last.log"), maxChars / 4);
        appendTail(sb, newest(dir, "game-"), maxChars / 4);
        appendTail(sb, newest(dir, "launcher-"), maxChars / 4);
        appendTail(sb, new File(dir, "logcat-last.log"), maxChars / 4);
        return sb.toString();
    }

    private static void appendTail(StringBuilder sb, File f, int max) {
        if (f == null || !f.exists()) return;
        sb.append("== ").append(f.getName()).append(" ==\n").append(tail(f, max)).append("\n\n");
    }

    private static File newest(File dir, String prefix) {
        File[] fs = dir.listFiles((d, n) -> n.startsWith(prefix) && n.endsWith(".log"));
        if (fs == null || fs.length == 0) return null;
        File best = fs[0];
        for (File f : fs) if (f.lastModified() > best.lastModified()) best = f;
        return best;
    }

    private static String tail(File f, int max) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length();
            int n = (int) Math.min(len, max);
            byte[] b = new byte[n];
            r.seek(len - n);
            r.readFully(b);
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "(gagal baca: " + t + ")";
        }
    }
}
