package com.prismarine.launcher;

import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Provider;
import java.security.Security;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * V0.0.119: pusat debug untuk proses :game.
 *  - SEMUA baris logcat UID ini (tanpa filter kata kunci, tanpa batas 30000 baris) + log launcher + event
 *    ditulis LIVE ke all-*.log (tidak ditimpa, tidak dipotong).
 *  - Event: lifecycle activity + intent, touch/key (MOVE dihitung ringkas), file XAL/prefs berubah
 *    (FileObserver permanen), jaringan, urutan provider JCA, tes TLS/crypto Xbox.
 *  - Overlay: tombol LOG melayang (bisa digeser) -> panel log live di dalam game.
 */
public final class DebugHub {
    private static final int MEM_LINES = 60000;
    private static final int SHOW_LINES = 700;
    private static final String[] MODE_NAMES = {"SEMUA", "ERROR", "XAL/NET", "EVENT"};
    private static final Pattern LC_LEVEL = Pattern.compile(
            "^\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d+\\s+\\d+\\s+\\d+\\s+([VDIWEF]) ");
    private static final Pattern XAL = Pattern.compile(
            "(?i)xal|xbl|xsts|mooshroom|login|sign.?in|auth|ecdsa|conscrypt|ssl|tls|https?:|x509"
                    + "|certificate|handshake|token|browserlaunch|webkit|intenthandler|msa");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)([?&#](?:code|token|access_token|refresh_token|id_token|ticket)=)[^&\\s]+");
    private static final int FILE_MASK = FileObserver.CREATE | FileObserver.CLOSE_WRITE | FileObserver.DELETE
            | FileObserver.MOVED_FROM | FileObserver.MOVED_TO;

    private static final Object MLOCK = new Object();
    private static final ArrayDeque<String> mem = new ArrayDeque<>();
    private static final List<Writer> files = new ArrayList<>();
    private static final List<String> paths = new ArrayList<>();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final AtomicBoolean testing = new AtomicBoolean(false);
    private static final List<FileObserver> observers = new ArrayList<>();
    private static final Set<String> watched = new HashSet<>();

    private static volatile boolean started;
    private static Context appCtx;
    private static long ver, total, lastShown = -1;
    private static int mode;
    private static boolean paused;
    private static int moves;

    private DebugHub() {}

    // ------------------------------------------------------------------ inti
    /** Dipanggil dari Log.write dan semua sumber lain. lvl = V/D/I/W/E/F. */
    static void add(char lvl, String text) {
        if (text == null) return;
        synchronized (MLOCK) {
            mem.addLast(lvl + text);
            if (mem.size() > MEM_LINES) mem.removeFirst();
            ver++;
            total++;
            for (Writer w : files) {
                try { w.write(text); w.write('\n'); } catch (Throwable ignored) { }
            }
        }
    }

    private static synchronized String stamp() { return TS.format(new Date()); }

    static void ev(String kind, String msg) {
        add('I', stamp() + " EVT/" + kind + " " + SECRET.matcher(String.valueOf(msg)).replaceAll("$1<disensor>"));
    }

    private static void evErr(String what, Throwable t) {
        StringBuilder sb = new StringBuilder(what + " GAGAL: ");
        int d = 0;
        for (Throwable x = t; x != null && d < 6; x = x.getCause(), d++) {
            sb.append(d > 0 ? " <- " : "").append(x.getClass().getName()).append(": ").append(x.getMessage());
        }
        ev("TEST", sb.toString());
    }

    public static void flush() {
        synchronized (MLOCK) {
            for (Writer w : files) {
                try { w.flush(); } catch (Throwable ignored) { }
            }
        }
    }

    public static void start(Application app) {
        if (started) return;
        started = true;
        appCtx = app;
        try {
            openFiles();
            startFlusher();
            startLogcat();
            registerLifecycle(app);
            watchProviders();
            watchNetwork(app);
            ev("START", "DebugHub aktif pid=" + android.os.Process.myPid() + " sdk=" + Build.VERSION.SDK_INT
                    + " " + Build.MANUFACTURER + " " + Build.MODEL + " patch=" + Build.VERSION.SECURITY_PATCH
                    + " abi=" + Arrays.toString(Build.SUPPORTED_ABIS));
            ev("START", "file log lengkap: " + paths);
            watchDir(app.getFilesDir(), 0);
            watchDir(new File(app.getApplicationInfo().dataDir, "shared_prefs"), 0);
            Thread th = new Thread(() -> {
                try { Thread.sleep(10000); } catch (InterruptedException ex) { return; }
                selfTest();
            }, "dbg-selftest");
            th.setDaemon(true);
            th.start();
        } catch (Throwable ex) {
            ev("START", "DebugHub gagal start: " + ex);
        }
    }

    private static void openFiles() {
        String name = "all-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".log";
        synchronized (MLOCK) {
            for (File dir : Log.logDirs()) {
                try {
                    dir.mkdirs();
                    if (!dir.isDirectory()) continue;
                    File f = new File(dir, name);
                    Writer w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8"), 1 << 16);
                    for (String s : mem) { w.write(s, 1, s.length() - 1); w.write('\n'); }
                    files.add(w);
                    paths.add(f.getAbsolutePath());
                    prune(dir);
                } catch (Throwable ignored) { }
            }
        }
    }

    private static void prune(File dir) {
        File[] fs = dir.listFiles((d, n) -> n.startsWith("all-") && n.endsWith(".log"));
        if (fs == null || fs.length <= 30) return;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int k = 30; k < fs.length; k++) fs[k].delete();
    }

    private static void startFlusher() {
        Thread th = new Thread(() -> {
            while (true) {
                try { Thread.sleep(400); } catch (InterruptedException ex) { return; }
                flush();
            }
        }, "dbg-flush");
        th.setDaemon(true);
        th.start();
    }

    /** Semua logcat tanpa filter. Baris tag PrismarineLauncher dilewati karena sudah masuk lewat Log.write. */
    private static void startLogcat() {
        Thread th = new Thread(() -> {
            boolean first = true;
            while (true) {
                Process p = null;
                try {
                    ProcessBuilder pb = first ? new ProcessBuilder("logcat", "-v", "threadtime")
                            : new ProcessBuilder("logcat", "-v", "threadtime", "-T", "1");
                    first = false;
                    p = pb.redirectErrorStream(true).start();
                    BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String ln;
                    while ((ln = r.readLine()) != null) {
                        if (ln.contains("PrismarineLauncher:")) continue;
                        char lv = 'I';
                        java.util.regex.Matcher m = LC_LEVEL.matcher(ln);
                        if (m.find()) lv = m.group(1).charAt(0);
                        add(lv, "LC " + ln);
                    }
                } catch (Throwable ex) {
                    ev("LOGCAT", "stream error: " + ex);
                } finally {
                    if (p != null) p.destroy();
                }
                ev("LOGCAT", "stream logcat berhenti, mulai ulang");
                try { Thread.sleep(1000); } catch (InterruptedException ex) { return; }
            }
        }, "dbg-logcat");
        th.setDaemon(true);
        th.start();
    }

    // ------------------------------------------------------------------ event
    private static String describe(Intent i) {
        if (i == null) return "intent=null";
        StringBuilder sb = new StringBuilder("intent{act=" + i.getAction() + " data=" + i.getDataString()
                + " cmp=" + i.getComponent() + " flags=0x" + Integer.toHexString(i.getFlags()));
        try {
            Bundle b = i.getExtras();
            if (b != null) {
                sb.append(" extras=[");
                for (String k : b.keySet()) {
                    Object v = b.get(k);
                    sb.append(k).append('(').append(v == null ? "null" : v.getClass().getSimpleName()).append(") ");
                }
                sb.append(']');
            }
        } catch (Throwable ex) { sb.append(" extras=?"); }
        return sb.append('}').toString();
    }

    private static void registerLifecycle(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {
                ev("ACT", a.getClass().getName() + " created saved=" + (b != null) + " " + describe(a.getIntent()));
                wrapWindow(a);
            }
            @Override public void onActivityStarted(Activity a) { ev("ACT", a.getClass().getSimpleName() + " started"); }
            @Override public void onActivityResumed(Activity a) {
                ev("ACT", a.getClass().getSimpleName() + " resumed");
                wrapWindow(a);
                addButton(a);
            }
            @Override public void onActivityPaused(Activity a) { ev("ACT", a.getClass().getSimpleName() + " paused"); }
            @Override public void onActivityStopped(Activity a) { ev("ACT", a.getClass().getSimpleName() + " stopped"); }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { ev("ACT", a.getClass().getSimpleName() + " saveInstanceState"); }
            @Override public void onActivityDestroyed(Activity a) { ev("ACT", a.getClass().getSimpleName() + " destroyed finishing=" + a.isFinishing()); }
        });
    }

    private static void wrapWindow(final Activity a) {
        try {
            Window w = a.getWindow();
            if (w == null) return;
            final Window.Callback cb = w.getCallback();
            if (cb == null || Proxy.isProxyClass(cb.getClass())) return;
            Window.Callback proxy = (Window.Callback) Proxy.newProxyInstance(DebugHub.class.getClassLoader(),
                    new Class<?>[]{Window.Callback.class}, new InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] args) throws Throwable {
                            try { logCall(a, m.getName(), args); } catch (Throwable ignored) { }
                            try {
                                return m.invoke(cb, args);
                            } catch (InvocationTargetException ite) {
                                throw ite.getCause() != null ? ite.getCause() : ite;
                            }
                        }
                    });
            w.setCallback(proxy);
            ev("WIN", a.getClass().getSimpleName() + " window callback dipantau");
        } catch (Throwable ex) {
            ev("WIN", "gagal pantau window: " + ex);
        }
    }

    private static void flushMoves() {
        if (moves > 0) { ev("TOUCH", "MOVE x" + moves); moves = 0; }
    }

    private static void logCall(Activity a, String n, Object[] args) {
        Object a0 = (args != null && args.length > 0) ? args[0] : null;
        if (a0 instanceof MotionEvent && (n.equals("dispatchTouchEvent") || n.equals("dispatchGenericMotionEvent")
                || n.equals("dispatchTrackballEvent"))) {
            MotionEvent e = (MotionEvent) a0;
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_HOVER_MOVE) { moves++; return; }
            flushMoves();
            ev("TOUCH", n.replace("dispatch", "") + " " + MotionEvent.actionToString(act) + " x=" + (int) e.getX()
                    + " y=" + (int) e.getY() + " ptr=" + e.getPointerCount() + " " + a.getClass().getSimpleName());
        } else if (a0 instanceof KeyEvent && (n.equals("dispatchKeyEvent") || n.equals("dispatchKeyShortcutEvent"))) {
            KeyEvent k = (KeyEvent) a0;
            int ac = k.getAction();
            ev("KEY", (ac == KeyEvent.ACTION_DOWN ? "DOWN" : ac == KeyEvent.ACTION_UP ? "UP" : "ACT" + ac)
                    + " " + KeyEvent.keyCodeToString(k.getKeyCode()) + " rep=" + k.getRepeatCount());
        } else if (n.equals("onWindowFocusChanged")) {
            ev("WIN", a.getClass().getSimpleName() + " focus=" + a0);
        } else if (n.equals("hashCode") || n.equals("equals") || n.equals("toString")
                || n.equals("onWindowAttributesChanged")) {
            return;
        } else {
            ev("WIN", a.getClass().getSimpleName() + " " + n);
        }
    }

    private static void watchDir(final File dir, int depth) {
        try {
            if (dir == null || !dir.isDirectory() || depth > 4) return;
            String n = dir.getName();
            if (n.equals("mclibs") || n.startsWith("mclibs_") || n.equals("logs") || n.equals("crash")) return;
            synchronized (observers) {
                if (!watched.add(dir.getAbsolutePath())) return;
                FileObserver o = new FileObserver(dir.getAbsolutePath(), FILE_MASK) {
                    @Override public void onEvent(int event, String name) {
                        if (name == null) return;
                        File f = new File(dir, name);
                        String k = (event & CREATE) != 0 ? "CREATE" : (event & CLOSE_WRITE) != 0 ? "TULIS"
                                : (event & DELETE) != 0 ? "HAPUS" : (event & MOVED_FROM) != 0 ? "PINDAH_DARI"
                                : (event & MOVED_TO) != 0 ? "PINDAH_KE" : "EVENT" + event;
                        ev("FILE", k + " " + f.getAbsolutePath() + (f.isFile() ? " " + f.length() + "B" : ""));
                        if ((event & (CREATE | MOVED_TO)) != 0 && f.isDirectory()) watchDir(f, 1);
                    }
                };
                o.startWatching();
                observers.add(o);
            }
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) if (f.isDirectory()) watchDir(f, depth + 1);
        } catch (Throwable ex) {
            ev("FILE", "gagal pantau " + dir + ": " + ex);
        }
    }

    private static void watchProviders() {
        Thread th = new Thread(() -> {
            String last = "";
            while (true) {
                try {
                    StringBuilder sb = new StringBuilder();
                    for (Provider p : Security.getProviders()) sb.append(p.getName()).append(',');
                    String now = sb.toString();
                    if (!now.equals(last)) { ev("PROV", "urutan provider JCA: " + now); last = now; }
                    Thread.sleep(500);
                } catch (InterruptedException ex) {
                    return;
                } catch (Throwable ignored) { }
            }
        }, "dbg-prov");
        th.setDaemon(true);
        th.start();
    }

    private static void watchNetwork(Application app) {
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) { ev("NET", "available " + n); }
                @Override public void onLost(Network n) { ev("NET", "lost " + n); }
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
                    ev("NET", "caps " + n + " wifi=" + c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            + " cell=" + c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                            + " internet=" + c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            + " validated=" + c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                }
            });
        } catch (Throwable ex) {
            ev("NET", "gagal pantau jaringan: " + ex);
        }
    }

    // ------------------------------------------------------------------ self test
    private static String utc(long t) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(t));
    }

    /** Tes TLS + crypto + jam yang dipakai XAL. Hasil ke log (tag EVT/TEST). Bisa dipanggil dari tombol TES. */
    public static void selfTest() {
        if (!testing.compareAndSet(false, true)) return;
        try {
            ev("TEST", "==== SELF TEST mulai ====");
            ev("TEST", "jam perangkat UTC=" + utc(System.currentTimeMillis()) + " tz=" + TimeZone.getDefault().getID());
            try {
                android.content.ContentResolver cr = appCtx.getContentResolver();
                ev("TEST", "auto_time=" + android.provider.Settings.Global.getInt(cr, "auto_time", -1)
                        + " auto_time_zone=" + android.provider.Settings.Global.getInt(cr, "auto_time_zone", -1));
            } catch (Throwable ex) { evErr("baca auto_time", ex); }
            StringBuilder ps = new StringBuilder();
            for (Provider p : Security.getProviders()) ps.append(p.getName()).append(' ').append(p.getVersion()).append(", ");
            ev("TEST", "provider JCA berurutan: " + ps);
            try { ev("TEST", "CertificateFactory X.509 -> " + java.security.cert.CertificateFactory.getInstance("X.509").getProvider().getName()); } catch (Throwable ex) { evErr("CertificateFactory", ex); }
            try { ev("TEST", "MessageDigest SHA-256 -> " + java.security.MessageDigest.getInstance("SHA-256").getProvider().getName()); } catch (Throwable ex) { evErr("MessageDigest", ex); }
            try { ev("TEST", "Signature SHA256withRSA -> " + Signature.getInstance("SHA256withRSA").getProvider().getName()); } catch (Throwable ex) { evErr("Signature RSA", ex); }
            try { ev("TEST", "KeyFactory EC -> " + java.security.KeyFactory.getInstance("EC").getProvider().getName()); } catch (Throwable ex) { evErr("KeyFactory EC", ex); }
            try { ev("TEST", "SSLContext default -> " + SSLContext.getDefault().getProvider().getName()); } catch (Throwable ex) { evErr("SSLContext", ex); }
            try { ev("TEST", "TrustManagerFactory -> " + TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).getProvider().getName()); } catch (Throwable ex) { evErr("TrustManagerFactory", ex); }
            try {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair kp = g.generateKeyPair();
                Signature s = Signature.getInstance("NONEwithECDSA");
                s.initSign(kp.getPrivate());
                s.update(new byte[32]);
                byte[] sig = s.sign();
                Signature v = Signature.getInstance("NONEwithECDSA");
                v.initVerify(kp.getPublic());
                v.update(new byte[32]);
                ev("TEST", "EC sign/verify ok=" + v.verify(sig) + " keyProv=" + g.getProvider().getName()
                        + " sigProv=" + s.getProvider().getName() + " sigLen=" + sig.length
                        + " pub=" + kp.getPublic().getClass().getName());
            } catch (Throwable ex) { evErr("EC sign/verify", ex); }
            try {
                ClassLoader cl = appCtx.getClassLoader();
                Class<?> st = Class.forName("com.microsoft.xal.androidjava.Storage", true, cl);
                ev("TEST", "kelas XAL Storage dimuat oleh: " + st.getClassLoader());
                Class<?> ec = Class.forName("com.microsoft.xal.crypto.Ecdsa", true, cl);
                ev("TEST", "kelas XAL Ecdsa dimuat oleh: " + ec.getClassLoader());
                Object o = ec.getDeclaredConstructor().newInstance();
                ec.getMethod("generateKey", String.class).invoke(o, "selftest");
                byte[] sig = (byte[]) ec.getMethod("hashAndSign", byte[].class).invoke(o, new byte[]{1, 2, 3});
                Object pk = ec.getMethod("getPublicKey").invoke(o);
                String x = (String) pk.getClass().getMethod("getBase64UrlX").invoke(pk);
                ev("TEST", "Ecdsa XAL OK sigLen=" + sig.length + " xLen=" + x.length());
            } catch (Throwable ex) { evErr("Ecdsa XAL", ex); }
            String[] hosts = {"https://user.auth.xboxlive.com/", "https://device.auth.xboxlive.com/",
                    "https://title.auth.xboxlive.com/", "https://xsts.auth.xboxlive.com/", "https://sisu.xboxlive.com/",
                    "https://login.live.com/", "https://multiplayer.minecraft.net/", "https://api.minecraftservices.com/"};
            for (String h : hosts) probe(h);
            ev("TEST", "==== SELF TEST selesai ====");
        } catch (Throwable ex) {
            evErr("self test", ex);
        } finally {
            testing.set(false);
        }
    }

    private static void probe(String u) {
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            StringBuilder ex = new StringBuilder();
            if (c instanceof HttpsURLConnection) {
                HttpsURLConnection h = (HttpsURLConnection) c;
                ex.append(" cipher=").append(h.getCipherSuite());
                try {
                    Certificate[] cs = h.getServerCertificates();
                    if (cs.length > 0 && cs[0] instanceof X509Certificate) {
                        X509Certificate x = (X509Certificate) cs[0];
                        ex.append(" cert=").append(x.getSubjectX500Principal().getName())
                                .append(" notAfter=").append(x.getNotAfter()).append(" certClass=").append(x.getClass().getName());
                    }
                } catch (Throwable ignored) { }
            }
            String date = c.getHeaderField("Date");
            String skew = "";
            try {
                if (date != null) {
                    long sv = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(date).getTime();
                    skew = " selisih_jam(perangkat-server)=" + (System.currentTimeMillis() - sv) + "ms";
                }
            } catch (Throwable ignored) { }
            ev("TEST", "HTTPS " + u + " -> " + code + " " + (System.currentTimeMillis() - t0) + "ms" + ex + " serverDate=" + date + skew);
        } catch (Throwable ex) {
            evErr("HTTPS " + u + " (" + (System.currentTimeMillis() - t0) + "ms)", ex);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ------------------------------------------------------------------ overlay
    private static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    private static Button btn(Context c, String t, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(t);
        b.setTextSize(11);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(0xFF37474F);
        b.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(dp(c, 34));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 34));
        lp.rightMargin = dp(c, 4);
        b.setLayoutParams(lp);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private static void addButton(final Activity a) {
        ui.post(() -> {
            try {
                View dv = a.getWindow().getDecorView();
                if (!(dv instanceof ViewGroup)) return;
                final ViewGroup decor = (ViewGroup) dv;
                if (decor.findViewWithTag("pl_dbg_btn") != null) return;
                final TextView b = new TextView(a);
                b.setTag("pl_dbg_btn");
                b.setText("LOG");
                b.setTextColor(Color.WHITE);
                b.setTextSize(11);
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setGravity(Gravity.CENTER);
                b.setBackgroundColor(0xB36A1B9A);
                final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(a, 46), dp(a, 30));
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.leftMargin = Math.max(0, a.getResources().getDisplayMetrics().widthPixels - dp(a, 100));
                lp.topMargin = dp(a, 40);
                b.setOnTouchListener(new View.OnTouchListener() {
                    float dx, dy;
                    int sl, st;
                    boolean moved;
                    @Override public boolean onTouch(View v, MotionEvent e) {
                        int act = e.getActionMasked();
                        if (act == MotionEvent.ACTION_DOWN) {
                            dx = e.getRawX(); dy = e.getRawY(); sl = lp.leftMargin; st = lp.topMargin; moved = false;
                        } else if (act == MotionEvent.ACTION_MOVE) {
                            float mx = e.getRawX() - dx, my = e.getRawY() - dy;
                            if (Math.abs(mx) > dp(a, 6) || Math.abs(my) > dp(a, 6)) moved = true;
                            if (moved) {
                                lp.leftMargin = Math.max(0, (int) (sl + mx));
                                lp.topMargin = Math.max(0, (int) (st + my));
                                v.setLayoutParams(lp);
                            }
                        } else if (act == MotionEvent.ACTION_UP) {
                            if (!moved) togglePanel(a);
                        }
                        return true;
                    }
                });
                decor.addView(b, lp);
                ev("DBG", "tombol LOG dipasang di " + a.getClass().getSimpleName());
            } catch (Throwable ex) {
                ev("DBG", "gagal pasang tombol LOG: " + ex);
            }
        });
    }

    private static void togglePanel(Activity a) {
        try {
            ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
            View ex = decor.findViewWithTag("pl_dbg_panel");
            if (ex != null) { decor.removeView(ex); return; }
            buildPanel(a, decor);
        } catch (Throwable ex) {
            ev("DBG", "panel gagal: " + ex);
        }
    }

    private static String render(int m, int max) {
        ArrayList<String> out = new ArrayList<>();
        synchronized (MLOCK) {
            Iterator<String> it = mem.descendingIterator();
            while (it.hasNext() && out.size() < max) {
                String s = it.next();
                if (pass(m, s)) out.add(s.substring(1));
            }
        }
        Collections.reverse(out);
        StringBuilder sb = new StringBuilder();
        for (String s : out) sb.append(s).append('\n');
        return sb.toString();
    }

    private static boolean pass(int m, String s) {
        char l = s.charAt(0);
        switch (m) {
            case 1: return l == 'E' || l == 'F' || l == 'W';
            case 2: return XAL.matcher(s).find();
            case 3: return s.contains(" EVT/");
            default: return true;
        }
    }

    private static void buildPanel(final Activity a, final ViewGroup decor) {
        final LinearLayout root = new LinearLayout(a);
        root.setTag("pl_dbg_panel");
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xEE101010);
        root.setClickable(true);
        root.setPadding(dp(a, 6), dp(a, 26), dp(a, 6), dp(a, 6));

        final TextView status = new TextView(a);
        status.setTextColor(0xFF90CAF9);
        status.setTextSize(10);
        final TextView tv = new TextView(a);
        tv.setTextColor(0xFFDDDDDD);
        tv.setTextSize(9);
        tv.setTypeface(Typeface.MONOSPACE);
        final ScrollView sv = new ScrollView(a);
        sv.addView(tv);

        HorizontalScrollView hs = new HorizontalScrollView(a);
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(bar);

        bar.addView(btn(a, "TUTUP", v -> decor.removeView(root)));
        final Button bPause = btn(a, "JEDA", null);
        bPause.setOnClickListener(v -> {
            paused = !paused;
            bPause.setText(paused ? "LANJUT" : "JEDA");
            lastShown = -1;
        });
        bar.addView(bPause);
        final Button bMode = btn(a, "Filter: " + MODE_NAMES[mode], null);
        bMode.setOnClickListener(v -> {
            mode = (mode + 1) % MODE_NAMES.length;
            bMode.setText("Filter: " + MODE_NAMES[mode]);
            lastShown = -1;
        });
        bar.addView(bMode);
        bar.addView(btn(a, "BERSIH", v -> {
            synchronized (MLOCK) { mem.clear(); ver++; }
            lastShown = -1;
        }));
        bar.addView(btn(a, "SALIN", v -> {
            try {
                String s = render(mode, 2500);
                if (s.length() > 200000) s = s.substring(s.length() - 200000);
                ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("log", s));
                Toast.makeText(a, "Disalin " + s.length() + " karakter", Toast.LENGTH_SHORT).show();
            } catch (Throwable ex) {
                Toast.makeText(a, "Gagal salin: " + ex, Toast.LENGTH_LONG).show();
            }
        }));
        bar.addView(btn(a, "TES XBOX", v -> {
            Toast.makeText(a, "Self test jalan, hasil di filter EVENT", Toast.LENGTH_SHORT).show();
            Thread th = new Thread(DebugHub::selfTest, "dbg-selftest-manual");
            th.setDaemon(true);
            th.start();
        }));
        bar.addView(btn(a, "BAWAH", v -> sv.post(() -> sv.fullScroll(View.FOCUS_DOWN))));

        root.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        decor.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final Runnable[] r = new Runnable[1];
        r[0] = () -> {
            if (root.getParent() == null) return;
            try {
                long v, t;
                int n;
                synchronized (MLOCK) { v = ver; t = total; n = mem.size(); }
                if (!paused && v != lastShown) {
                    tv.setText(render(mode, SHOW_LINES));
                    lastShown = v;
                    sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
                }
                status.setText("total=" + t + " memori=" + n + " | " + MODE_NAMES[mode] + (paused ? " | JEDA" : "")
                        + " | file: " + (paths.isEmpty() ? "-" : paths.get(0)));
            } catch (Throwable ignored) { }
            ui.postDelayed(r[0], 500);
        };
        lastShown = -1;
        ui.post(r[0]);
    }
}
