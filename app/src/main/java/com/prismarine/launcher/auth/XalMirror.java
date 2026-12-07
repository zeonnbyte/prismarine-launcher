package com.prismarine.launcher.auth;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

public final class XalMirror {
    private XalMirror() { }

    /** V0.0.81: hapus salinan Xal.* di filesDir hasil V0.0.79 supaya state sama seperti V0.0.77. */
    public static void clean(Context ctx) {
        try {
            File[] fs = ctx.getFilesDir().listFiles();
            int n = 0;
            if (fs != null) for (File f : fs) {
                if (f.isFile() && f.getName().startsWith("Xal.") && f.delete()) n++;
            }
            com.prismarine.launcher.Log.i("XalMirror: " + n + " file Xal.* dihapus dari " + ctx.getFilesDir());
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("XalMirror clean gagal", t);
        }
    }

    public static void syncBack(Context ctx) {
        try {
            MsftAccountStore.MsftAccount a = MsftAccountStore.getActive(ctx);
            if (a == null || a.msUserId == null || a.msUserId.isEmpty()) return;
            String b64 = Base64.encodeToString(a.msUserId.getBytes(StandardCharsets.UTF_8),
                    Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            File dst = new File(ctx.getFilesDir(), "xal/" + b64);
            File[] fs = ctx.getFilesDir().listFiles();
            if (fs == null || !dst.isDirectory()) return;
            int n = 0;
            for (File f : fs) {
                if (!f.isFile() || !f.getName().startsWith("Xal.")) continue;
                File t = new File(dst, f.getName());
                if (t.isFile() && f.lastModified() > t.lastModified()) { copy(f, t); n++; }
            }
            com.prismarine.launcher.Log.i("XalMirror.syncBack: " + n + " file");
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("XalMirror syncBack gagal", t);
        }
    }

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
            // V0.0.90: buang Xal.* basi di filesDir supaya XAL native cuma melihat satu set
            // file yang konsisten. syncBack() sudah menyimpan perubahan native sebelum ini.
            Set<String> keep = new HashSet<>();
            for (File f : files) if (f.isFile() && f.getName().startsWith("Xal.")) keep.add(f.getName());
            File[] stale = ctx.getFilesDir().listFiles();
            if (stale != null) for (File f : stale) {
                if (f.isFile() && f.getName().startsWith("Xal.") && !keep.contains(f.getName())) f.delete();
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
