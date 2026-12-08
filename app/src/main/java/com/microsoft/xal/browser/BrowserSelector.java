package com.microsoft.xal.browser;

import android.content.Context;

/**
 * V0.0.120: pengganti BrowserSelector milik Minecraft.
 *
 * Minecraft asli memilih Chrome Custom Tabs; setelah login, browser mengalihkan ke
 * ms-xal-0000000048183522://auth. Skema itu juga didaftarkan oleh Minecraft ASLI yang terinstal,
 * jadi Android bisa mengirim hasil login ke app Minecraft asli (atau menampilkan pemilih app) dan
 * proses game launcher tidak pernah menerima hasilnya -> "Failed to login".
 *
 * Di sini SELALU dipakai jalur WebView dalam proses (WebKitWebViewController): URL akhir dicegat di
 * dalam WebView, tanpa bergantung pada resolusi intent antar-app.
 */
public class BrowserSelector {
    public static BrowserSelectionResult selectBrowser(Context context, boolean inProcRequested) {
        try { com.prismarine.launcher.Log.i("BrowserSelector: paksa WebView dalam proses (inProcRequested=" + inProcRequested + ")"); } catch (Throwable ignored) { }
        return new BrowserSelectionResult(new BrowserSelectionResult.BrowserInfo("none", 0, "none"),
                "prismarineForcedWebView", false);
    }
}
