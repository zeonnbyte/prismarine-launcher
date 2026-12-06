package com.prismarine.launcher.auth;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public final class XalMirror {
    private XalMirror() { }

    public static void sync(Context ctx) {
        try {
            MsftAccountStore.MsftAccount a = MsftAccountStore.getActive(ctx);
            if (a == null || a.msUserId == null || a.msUserId.isEmpty()) {
                com.prismarine.launcher.Log.e("XalMirror: tidak ada akun aktif");
                return;
            }
            String b64 = Base64.encodeToString(a.msUserId.getBytes(StandardCharsets.UTF_8),
                    Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            File src = new File(ctx.getFilesDir(), "xal/" + b64);
            File[] files = src.listFiles();
            if (files == null) {
                com.prismarine.launcher.Log.e("XalMirror: folder tidak ada: " + src);
                return;
            }
            int n = 0;
            for (File f : files) {
                if (!f.isFile() || !f.getName().startsWith("Xal.")) continue;
                copy(f, new File(ctx.getFilesDir(), f.getName()));
                n++;
            }
            com.prismarine.launcher.Log.i("XalMirror: " + n + " file Xal.* disalin ke " + ctx.getFilesDir());
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("XalMirror gagal", t);
        }
    }

    private static void copy(File from, File to) throws Exception {
        try (FileInputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
        }
    }
}
