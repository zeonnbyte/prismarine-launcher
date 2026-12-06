package com.prismarine.launcher;

import android.content.Context;
import java.util.List;

final class GameFirebase {
    static Context ctx;

    private GameFirebase() { }

    static void init(Context c, ClassLoader cl) {
        if (c == null || cl == null) {
            Log.e("GameFirebase: ctx/classloader null");
            return;
        }
        try {
            Class<?> app = Class.forName("com.google.firebase.FirebaseApp", true, cl);
            Class<?> opt = Class.forName("com.google.firebase.FirebaseOptions", true, cl);
            Class<?> bld = Class.forName("com.google.firebase.FirebaseOptions$Builder", true, cl);
            Object b = bld.getConstructor().newInstance();
            bld.getMethod("setApplicationId", String.class).invoke(b, "1:486187589451:android:b2331110821fe2304bd2ce");
            bld.getMethod("setApiKey", String.class).invoke(b, "AIzaSyC-QelK5mHbkAkFa-4s_enjDuIGAtNXyB4");
            bld.getMethod("setProjectId", String.class).invoke(b, "minecraft-bedrock-57580");
            bld.getMethod("setGcmSenderId", String.class).invoke(b, "486187589451");
            Object o = bld.getMethod("build").invoke(b);
            List<?> apps = (List<?>) app.getMethod("getApps", Context.class).invoke(null, c);
            if (apps.isEmpty()) {
                app.getMethod("initializeApp", Context.class, opt).invoke(null, c, o);
                Log.i("GameFirebase: default FirebaseApp diinisialisasi");
            } else {
                Log.i("GameFirebase: sudah ada FirebaseApp");
            }
        } catch (Throwable t) {
            Log.e("GameFirebase gagal", t);
        }
    }
}
