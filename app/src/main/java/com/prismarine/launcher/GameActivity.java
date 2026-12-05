package com.prismarine.launcher;

import android.app.NativeActivity;
import android.os.Bundle;
import java.io.File;

/**
 * NativeActivity yang menjalankan libminecraftpe.so milik Minecraft asli.
 *
 * TODO (bagian terberat): libminecraftpe.so memanggil balik class Java bawaan Minecraft
 * (com.mojang.minecraftpe.MainActivity, HardwareInformation, dll) lewat JNI. Class itu harus
 * tersedia di classloader launcher (mis. diload dari APK Minecraft via DexClassLoader / dibuat
 * ulang), dan AssetManager perlu di-addAssetPath ke APK Minecraft agar asset-nya terbaca.
 * Ini harus dicocokkan per versi Minecraft.
 */
public class GameActivity extends NativeActivity {
    @Override protected void onCreate(Bundle b) {
        try {
            File dir = new File(getFilesDir(), "mclibs");
            MinecraftLoader.load(dir);
            // Asset Minecraft asli
            try {
                java.lang.reflect.Method m = android.content.res.AssetManager.class
                        .getDeclaredMethod("addAssetPath", String.class);
                m.setAccessible(true);
                m.invoke(getAssets(), MinecraftLoader.mcInfo(this).sourceDir);
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            throw new RuntimeException("Gagal load libminecraftpe: " + t, t);
        }
        super.onCreate(b);
    }
}
