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
            MinecraftLoader.initStrategy(base);
            MinecraftLoader.installDirectLoader(base);
            MinecraftLoader.earlyPairip(base);
        }
    }

    private static Boolean game;
    static boolean isGame() {
        if (game == null) game = "game".equals(processTag());
        return game;
    }

    /** Di proses :game, kenalkan diri sebagai Minecraft asli (cek identitas PairIP / lisensi). */
    @Override public String getPackageName() {
        return isGame() ? MinecraftLoader.MC_PKG : super.getPackageName();
    }

    @Override public void onCreate() {
        super.onCreate();
        Log.init(this, processTag());
        if (isGame()) MinecraftLoader.addMcAssets(this);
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
