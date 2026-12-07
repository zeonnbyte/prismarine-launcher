package com.prismarine.launcher.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** V0.0.95: ambil user_id asli dari respons token MSA (bukan XUID) untuk cache XAL native. */
public final class MsaUserIdResolver {
    private static final String PREFS = "prismarine_msa_userid";
    private static final String TOKEN_URL = "https://login.live.com/oauth20_token.srf";

    private MsaUserIdResolver() { }

    public static String peek(Context ctx, String fallback) {
        try {
            String cached = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(fallback, "");
            return cached.isEmpty() ? fallback : cached;
        } catch (Throwable t) {
            return fallback;
        }
    }

    public static String resolve(Context ctx, JsonObject authJson, String fallback) {
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String cached = sp.getString(fallback, "");
            if (!cached.isEmpty()) {
                com.prismarine.launcher.Log.i("MSA user_id (cache): len=" + cached.length() + " sama_xuid=" + cached.equals(fallback));
                return cached;
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                com.prismarine.launcher.Log.i("MSA user_id: lewati (main thread), pakai fallback");
                return fallback;
            }
            JsonObject cfg = authJson.getAsJsonObject("msaApplicationConfig");
            JsonObject msa = authJson.getAsJsonObject("msaToken");
            String body = "client_id=" + enc(cfg.get("clientId").getAsString())
                    + "&grant_type=refresh_token"
                    + "&refresh_token=" + enc(msa.get("refreshToken").getAsString())
                    + "&scope=" + enc(cfg.get("scope").getAsString())
                    + "&redirect_uri=" + enc(cfg.get("redirectUri").getAsString());
            HttpURLConnection c = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[4096];
                int r;
                while ((r = in.read(buf)) != -1) bo.write(buf, 0, r);
                in.close();
            }
            JsonObject resp = JsonParser.parseString(new String(bo.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (resp.has("user_id") && !resp.get("user_id").getAsString().isEmpty()) {
                String id = resp.get("user_id").getAsString();
                sp.edit().putString(fallback, id).commit();
                com.prismarine.launcher.Log.i("MSA user_id (jaringan): http=" + code + " len=" + id.length() + " sama_xuid=" + id.equals(fallback));
                return id;
            }
            com.prismarine.launcher.Log.i("MSA user_id: gagal http=" + code
                    + " error=" + (resp.has("error") ? resp.get("error").getAsString() : "-")
                    + " desc=" + (resp.has("error_description") ? resp.get("error_description").getAsString() : "-"));
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("MSA user_id gagal", t);
        }
        return fallback;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }
}
