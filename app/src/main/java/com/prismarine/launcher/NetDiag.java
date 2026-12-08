package com.prismarine.launcher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;

/**
 * V0.0.125: status jaringan/DNS yang dipakai XAL, dicatat TERUS selama game jalan (bukan cuma sekali di +8 detik).
 * Native XAL tidak menulis log, jadi ini satu-satunya cara tahu kondisi jaringan saat sign in gagal.
 */
final class NetDiag {
    private static volatile boolean started;
    private static final String[] HOSTS = {
            "login.live.com", "user.auth.xboxlive.com", "device.auth.xboxlive.com",
            "title.auth.xboxlive.com", "xsts.auth.xboxlive.com", "api.minecraftservices.com"
    };

    private NetDiag() { }

    static void start(final Context c) {
        if (started) return;
        started = true;
        Thread t = new Thread(() -> {
            try { Thread.sleep(300); } catch (InterruptedException e) { return; }
            long t0 = System.currentTimeMillis();
            long lastHttps = 0;
            while (true) {
                long now = System.currentTimeMillis();
                long up = (now - t0) / 1000;
                try {
                    StringBuilder sb = new StringBuilder("netWatch +").append(up).append("s | ")
                            .append(state(c)).append(" | DNS ").append(dns());
                    if (lastHttps == 0 || now - lastHttps >= 30000) {
                        lastHttps = now;
                        sb.append(" | ").append(https());
                    }
                    Log.xal(sb.toString());
                } catch (Throwable e) {
                    Log.xal("netWatch error: " + e);
                }
                try { Thread.sleep(up < 90 ? 3000 : 15000); } catch (InterruptedException e) { return; }
            }
        }, "net-watch");
        t.setDaemon(true);
        t.start();
    }

    private static String state(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "cm=null";
        Network nw = Build.VERSION.SDK_INT >= 23 ? cm.getActiveNetwork() : null;
        if (nw == null) return "NO-ACTIVE-NETWORK";
        StringBuilder sb = new StringBuilder();
        NetworkCapabilities nc = cm.getNetworkCapabilities(nw);
        if (nc == null) {
            sb.append("caps=null");
        } else {
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) sb.append("wifi ");
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) sb.append("cell ");
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) sb.append("VPN ");
            sb.append("internet=").append(nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            sb.append(" validated=").append(nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        }
        LinkProperties lp = cm.getLinkProperties(nw);
        if (lp != null) {
            sb.append(" dns=").append(lp.getDnsServers());
            if (Build.VERSION.SDK_INT >= 28) {
                sb.append(" privDns=").append(lp.isPrivateDnsActive()).append('/').append(lp.getPrivateDnsServerName());
            }
            if (lp.getHttpProxy() != null) sb.append(" proxy=").append(lp.getHttpProxy());
        }
        try {
            sb.append(" privMode=").append(Settings.Global.getString(c.getContentResolver(), "private_dns_mode"));
        } catch (Throwable ignored) { }
        return sb.toString();
    }

    private static String dns() {
        StringBuilder sb = new StringBuilder();
        for (String h : HOSTS) {
            long s = System.nanoTime();
            String r;
            try {
                r = InetAddress.getAllByName(h)[0].getHostAddress();
            } catch (Throwable e) {
                r = "FAIL " + e.getClass().getSimpleName();
            }
            sb.append(h).append('=').append(r).append('(').append(ms(s)).append("ms) ");
        }
        return sb.toString().trim();
    }

    private static String https() {
        long s = System.nanoTime();
        try {
            HttpURLConnection h = (HttpURLConnection) new URL("https://user.auth.xboxlive.com/").openConnection();
            h.setConnectTimeout(6000);
            h.setReadTimeout(6000);
            int code = h.getResponseCode();
            h.disconnect();
            return "HTTPS user.auth.xboxlive.com=" + code + " (" + ms(s) + "ms)";
        } catch (Throwable e) {
            return "HTTPS user.auth.xboxlive.com=FAIL " + e.getClass().getName() + ": " + e.getMessage() + " (" + ms(s) + "ms)";
        }
    }

    private static long ms(long startNanos) { return (System.nanoTime() - startNanos) / 1000000L; }
}
