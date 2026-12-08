package com.prismarine.launcher;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.io.BufferedReader;
import java.io.FileReader;

public class App extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        if (Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("L");
        if (isGame()) {
            // V0.0.120: proses game dan launcher sama-sama memakai WebView (login Xbox). Tanpa suffix
            // terpisah, WebView kedua crash ("Using WebView from more than one process at once").
            if (Build.VERSION.SDK_INT >= 28) {
                try { android.webkit.WebView.setDataDirectorySuffix("game"); } catch (Throwable ignored) { }
            }
            MinecraftLoader.initStrategy(base);
            MinecraftLoader.installDirectLoader(base);
            MinecraftLoader.earlyPairip(base);
            // V0.0.48: MC gak pakai NativeActivity (ANativeActivity_onCreate gak ada),
            // jadi GameActivity diganti jadi MainActivity asli Minecraft saat dibuat.
            MinecraftLoader.installActivityRedirect(base);
        }
    }

    private static Boolean game;
    static boolean isGame() {
        if (game == null) game = "game".equals(processTag());
        return game;
    }

    /** Di proses :game, kenalkan diri sebagai Minecraft asli (cek identitas PairIP / lisensi). */
    @Override public String getPackageName() {
        if (!isGame()) return super.getPackageName();
        if (getBaseContext() == null) return MinecraftLoader.MC_PKG;
        return MinecraftLoader.spoofedPkg(super.getPackageName());
    }

    @Override public void onCreate() {
        super.onCreate();
        GameFirebase.ctx = this;
        Log.init(this, processTag());
        if (isGame()) {
            Log.startXalStream();
            NetDiag.start(this);   // V0.0.125: status jaringan/DNS XAL dicatat terus
            try {
                // V0.0.48: siapkan dex/asset/lib di sini, SEBELUM MainActivity asli
                // di-instantiate oleh Instrumentation yang sudah di-redirect.
                MinecraftLoader.prepareGame(this);
                MinecraftLoader.startXalDiag(this);
            } catch (Throwable t) {
                Log.e("prepareGame gagal", t);
            }
        }
    }

    /** "game" untuk proses :game, selain itu "launcher". */
    private static String processTag() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/cmdline"))) {
            String s = r.readLine();
            if (s != null) {
                int z = s.indexOf('\0');
                if (z >= 0) s = s.substring(0, z);
                s = s.trim();
                return (s.endsWith(":game") || s.equals(MinecraftLoader.MC_PKG)) ? "game" : "launcher";
            }
        } catch (Exception ignored) { }
        return "launcher";
    }
}
