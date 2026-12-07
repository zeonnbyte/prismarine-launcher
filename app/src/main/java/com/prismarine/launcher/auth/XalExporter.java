package com.prismarine.launcher.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import android.util.Base64;
import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class XalExporter {
    private static final String TAG = "XalExporter";
    private static final Gson GSON = new Gson();
    private static final String TITLE_ID = "1739947436";
    /** V0.0.102: true = akun launcher diekspor ke cache XAL yang dibaca Storage pengganti. */
    public static final boolean FORGE_ENABLED = true;
    private static final String PREFS_KEY = "com.microsoft.xal.crypto";

    /** V0.0.84: hapus keypair lama (sebelum V0.0.82) supaya cuma ada satu keypair XAL. */
    public static void migrateOldCryptoPrefs(Context ctx) {
        try {
            SharedPreferences old = ctx.getSharedPreferences("com.prismarine.xal.crypto", Context.MODE_PRIVATE);
            if (old.getAll().isEmpty()) return;
            old.edit().clear().commit();
            new File(ctx.getApplicationInfo().dataDir, "shared_prefs/com.prismarine.xal.crypto.xml").delete();
            com.prismarine.launcher.Log.i("migrateOldCryptoPrefs: prefs lama dihapus");
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("migrateOldCryptoPrefs gagal", t);
        }
    }

    /** V0.0.100: bersihkan cache XAL palsu SEKALI, XAL native bikin cache sendiri. */
    public static void resetForNativeLogin(Context ctx) {
        try {
            SharedPreferences flag = ctx.getSharedPreferences("prismarine_native_login", Context.MODE_PRIVATE);
            if (flag.getBoolean("reset_v100", false)) return;
            XalMirror.clean(ctx);
            deleteDirectory(new File(ctx.getFilesDir(), "xal"));
            ctx.getSharedPreferences(PREFS_KEY, Context.MODE_PRIVATE).edit().clear().commit();
            new File(ctx.getApplicationInfo().dataDir, "shared_prefs/" + PREFS_KEY + ".xml").delete();
            flag.edit().putBoolean("reset_v100", true).commit();
            com.prismarine.launcher.Log.i("resetForNativeLogin: cache XAL dibersihkan");
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("resetForNativeLogin gagal", t);
        }
    }

    public static void exportActiveAccount(Context ctx) {
        try {
            exportActiveAccountOrThrow(ctx);
        } catch (Exception e) {
            Log.e(TAG, "Failed to export XAL data", e);
            com.prismarine.launcher.Log.e("XAL export GAGAL: " + e.getMessage(), e);
        }
    }

    public static void exportActiveAccountOrThrow(Context ctx) {
        if (!FORGE_ENABLED) return;
        MsftAccountStore.MsftAccount active = MsftAccountStore.getActive(ctx);
        if (active == null || active.serializedAuthManager == null) {
            clearXalData(ctx);
            return;
        }
        JsonObject authJson = JsonParser.parseString(active.serializedAuthManager).getAsJsonObject();
        export(ctx, authJson, active.msUserId, active.xboxGamertag, active.xuid);
    }

    public static boolean prepareCachedAccount(Context ctx, MsftAccountStore.MsftAccount account) {
        if (!FORGE_ENABLED) return true;
        try {
            return prepareCachedAccountOrThrow(ctx, account);
        } catch (RuntimeException error) {
            Log.w(TAG, "Saved Microsoft sign-in is unavailable for offline play");
            return false;
        }
    }

    private static boolean prepareCachedAccountOrThrow(Context ctx, MsftAccountStore.MsftAccount account) {
        if (account == null || account.msUserId == null || account.msUserId.isEmpty()
                || account.serializedAuthManager == null) return false;
        JsonObject json;
        try {
            json = JsonParser.parseString(account.serializedAuthManager).getAsJsonObject();
        } catch (RuntimeException error) {
            return false;
        }
        String user = encodeUserId(account.msUserId);
        String fileUser = encodeUserId(MsaUserIdResolver.peek(ctx, account.msUserId));
        File directory = new File(ctx.getApplicationContext().getFilesDir(), "xal/" + user);
        File nativeMsa = new File(directory, "Xal." + TITLE_ID + ".Production.Msa." + fileUser + ".json");
        File nativeDefault = new File(directory, "Xal." + TITLE_ID + ".Production.Default.json");
        if (nativeMsa.isFile() && nativeDefault.isFile()) {
            String expectedId = "{" + stringValue(json, "deviceId") + "}";
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_KEY, Context.MODE_PRIVATE);
            if (!expectedId.equals(prefs.getString("id", ""))) writeDeviceIdentity(ctx, json);
            return true;
        }
        if (!hasValidToken(json, "xboxLiveXstsToken") || !json.has("msaToken")) return false;
        JsonObject msa = json.getAsJsonObject("msaToken");
        if (!msa.has("expireTimeMs") || msa.get("expireTimeMs").getAsLong() <= System.currentTimeMillis()
                || stringValue(msa, "accessToken").isEmpty()) return false;
        export(ctx, json, account.msUserId, account.xboxGamertag, account.xuid);
        return true;
    }

    public static boolean importRefreshToken(Context ctx, MsftAccountStore.MsftAccount account, JsonObject authJson) {
        if (account.msUserId == null || account.msUserId.isEmpty() || !authJson.has("msaToken")) return false;
        String b64User = encodeUserId(account.msUserId);
        File userDir = new File(ctx.getApplicationContext().getFilesDir(), "xal/" + b64User);
        String realId = MsaUserIdResolver.peek(ctx, account.msUserId);
        File cache = new File(userDir, "Xal." + TITLE_ID + ".Production.Msa." + encodeUserId(realId) + ".json");
        if (!cache.exists() || cache.lastModified() < account.lastUpdated) return false;
        try (InputStreamReader reader = new InputStreamReader(
                new AtomicFile(cache).openRead(), StandardCharsets.UTF_8)) {
            JsonObject nativeMsa = JsonParser.parseReader(reader).getAsJsonObject();
            if (!realId.equals(stringValue(nativeMsa, "user_id"))) return false;
            String refreshToken = stringValue(nativeMsa, "refresh_token");
            JsonObject msa = authJson.getAsJsonObject("msaToken");
            if (refreshToken.isEmpty() || refreshToken.equals(stringValue(msa, "refreshToken"))) return false;
            msa.addProperty("refreshToken", refreshToken);
            msa.addProperty("expireTimeMs", 0L);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Could not read Minecraft's refreshed credentials", e);
            return false;
        }
    }

    public static void export(Context ctx, JsonObject authJson, String msaUserId,
                               String gamertag, String xuid) {
        File root = new File(ctx.getApplicationContext().getFilesDir(), "xal");
        if (!root.exists()) root.mkdirs();

        if (msaUserId == null || msaUserId.isEmpty() || !authJson.has("msaToken")
                || !hasValidToken(authJson, "xboxLiveXstsToken")) {
            throw new IllegalStateException("Minecraft credentials are missing or expired.");
        }
        JsonObject msaToken = authJson.getAsJsonObject("msaToken");
        if (msaToken.get("expireTimeMs").getAsLong() <= System.currentTimeMillis()
                || stringValue(msaToken, "accessToken").isEmpty()) {
            throw new IllegalStateException("Microsoft credentials are expired. Refresh the account before launching.");
        }

        String b64User = encodeUserId(msaUserId);
        String fileId = MsaUserIdResolver.resolve(ctx, authJson, msaUserId);
        String b64File = encodeUserId(fileId);
        File userDir = new File(root, b64User);
        if (!userDir.exists()) userDir.mkdirs();
        String tid = TITLE_ID;

        if (authJson.has("deviceId") && !authJson.get("deviceId").isJsonNull()) {
            String deviceId = authJson.get("deviceId").getAsString();
            JsonObject di = new JsonObject();
            di.addProperty("Id", "{" + deviceId + "}");
            di.addProperty("Key", "Serialized to SharedPreferences");
            writeJson(new File(userDir, "Xal.Production.RETAIL.DeviceIdentity.json"), di);
        }

        JsonObject def = new JsonObject();
        def.addProperty("default", fileId);
        writeJson(new File(userDir, "Xal." + tid + ".Production.Default.json"), def);

        if (authJson.has("msaToken")) {
            JsonObject msaJson = authJson.getAsJsonObject("msaToken");
            JsonObject rootMsa = new JsonObject();
            rootMsa.addProperty("user_id", fileId);
            rootMsa.addProperty("refresh_token", msaJson.has("refreshToken")
                    && !msaJson.get("refreshToken").isJsonNull()
                    ? msaJson.get("refreshToken").getAsString() : "");
            rootMsa.addProperty("foci", "");
            JsonObject at = new JsonObject();
            String tokenVal = msaJson.has("accessToken") ? msaJson.get("accessToken").getAsString() : "";
            at.addProperty("access_token", "t=" + tokenVal);
            long expireTimeMs = msaJson.has("expireTimeMs") ? msaJson.get("expireTimeMs").getAsLong() : System.currentTimeMillis();
            at.addProperty("xal_expires", formatDate(expireTimeMs));
            at.addProperty("scopes", "service::user.auth.xboxlive.com::mbi_ssl");
            JsonArray ats = new JsonArray();
            ats.add(at);
            rootMsa.add("access_tokens", ats);
            writeJson(new File(userDir, "Xal." + tid + ".Production.Msa." + b64File + ".json"), rootMsa);
        }

        JsonObject uRoot = new JsonObject();
        uRoot.addProperty("deviceId", "{" + (authJson.has("deviceId") ? authJson.get("deviceId").getAsString() : "") + "}");
        JsonArray tokens = new JsonArray();
        if (hasValidToken(authJson, "xboxLiveXstsToken")) tokens.add(buildXstsEnvelope("Xtoken", "http://xboxlive.com", fileId, gamertag, xuid, authJson.getAsJsonObject("xboxLiveXstsToken")));
        if (hasValidToken(authJson, "playFabXstsToken")) tokens.add(buildXstsEnvelope("Xtoken", "https://b980a380.minecraft.playfabapi.com/", fileId, gamertag, xuid, authJson.getAsJsonObject("playFabXstsToken")));
        if (hasValidToken(authJson, "realmsXstsToken")) tokens.add(buildXstsEnvelope("Xtoken", "https://pocket.realms.minecraft.net/", fileId, gamertag, xuid, authJson.getAsJsonObject("realmsXstsToken")));
        if (hasValidToken(authJson, "bedrockXstsToken")) tokens.add(buildXstsEnvelope("Xtoken", "https://multiplayer.minecraft.net/", fileId, gamertag, xuid, authJson.getAsJsonObject("bedrockXstsToken")));
        if (hasValidToken(authJson, "xblUserToken")) tokens.add(buildXstsEnvelope("Utoken", "http://auth.xboxlive.com", fileId, gamertag, xuid, authJson.getAsJsonObject("xblUserToken")));
        uRoot.add("tokens", tokens);
        writeJson(new File(userDir, "Xal." + tid + ".Production.RETAIL.User." + b64File + ".json"), uRoot);
        writeDeviceAndTitleTokens(userDir, authJson, tid);
        if (!b64File.equals(b64User)) {
            new File(userDir, "Xal." + tid + ".Production.Msa." + b64User + ".json").delete();
            new File(userDir, "Xal." + tid + ".Production.RETAIL.User." + b64User + ".json").delete();
        }
        com.prismarine.launcher.Log.i("XAL deviceId: " + (authJson.has("deviceId") ? authJson.get("deviceId").getAsString().substring(0, 8) : "none"));

        com.prismarine.launcher.Log.i("XAL export: xboxLive=" + hasValidToken(authJson, "xboxLiveXstsToken") + " bedrock=" + authJson.has("bedrockXstsToken") + " playFab=" + hasValidToken(authJson, "playFabXstsToken") + " realms=" + hasValidToken(authJson, "realmsXstsToken") + " xblUser=" + hasValidToken(authJson, "xblUserToken"));
        writeDeviceIdentity(ctx, authJson);
        dumpRedacted("XAL dump authJson", authJson);
        dumpRedacted("XAL dump User.json", uRoot);
    }

    /** Diagnostik: tulis struktur JSON ke log launcher, nilai rahasia diganti panjangnya saja. */
    private static void dumpRedacted(String label, JsonObject json) {
        try {
            com.prismarine.launcher.Log.i(label + ": " + GSON.toJson(redact(null, json)));
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e(label + " gagal", t);
        }
    }

    private static com.google.gson.JsonElement redact(String key, com.google.gson.JsonElement e) {
        if (e == null || e.isJsonNull()) return e;
        if (e.isJsonObject()) {
            JsonObject out = new JsonObject();
            for (java.util.Map.Entry<String, com.google.gson.JsonElement> en : e.getAsJsonObject().entrySet())
                out.add(en.getKey(), redact(en.getKey(), en.getValue()));
            return out;
        }
        if (e.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (com.google.gson.JsonElement x : e.getAsJsonArray()) out.add(redact(key, x));
            return out;
        }
        if (e.getAsJsonPrimitive().isString()) {
            String v = e.getAsString();
            String k = key == null ? "" : key;
            boolean keep = k.equals("IdentityType") || k.equals("RelyingParty") || k.equals("Environment")
                    || k.equals("Sandbox") || k.equals("TokenType") || k.equals("SubRelyingParty")
                    || k.equals("NotAfter") || k.equals("IssueInstant") || k.equals("xal_expires")
                    || k.equals("scopes") || k.equals("foci");
            return new com.google.gson.JsonPrimitive(keep ? v : "<str len=" + v.length() + ">");
        }
        return e;
    }

    private static void writeDeviceAndTitleTokens(File userDir, JsonObject authJson, String tid) {
        try {
            if (hasValidToken(authJson, "xblDeviceToken")) {
                JsonObject t = authJson.getAsJsonObject("xblDeviceToken");
                JsonObject xdi = new JsonObject();
                xdi.addProperty("did", stringValue(t, "deviceId"));
                JsonObject claims = new JsonObject();
                claims.add("xdi", xdi);
                writeJson(new File(userDir, "Xal.Production.RETAIL.D"), plainEnvelope("Dtoken", t, claims));
            }
            if (hasValidToken(authJson, "xblTitleToken")) {
                JsonObject t = authJson.getAsJsonObject("xblTitleToken");
                JsonObject xti = new JsonObject();
                xti.addProperty("tid", stringValue(t, "titleId"));
                JsonObject claims = new JsonObject();
                claims.add("xti", xti);
                writeJson(new File(userDir, "Xal." + tid + ".Production.RETAIL.T"), plainEnvelope("Ttoken", t, claims));
            }
        } catch (Throwable e) {
            com.prismarine.launcher.Log.e("tulis token D/T gagal", e);
        }
    }

    private static JsonObject plainEnvelope(String identityType, JsonObject tokenObj, JsonObject claims) {
        long expireMs = tokenObj.get("expireTimeMs").getAsLong();
        long issueMs = Math.min(expireMs - 14L * 24 * 60 * 60 * 1000L, System.currentTimeMillis() - 60 * 1000L);
        JsonObject data = new JsonObject();
        data.addProperty("Token", stringValue(tokenObj, "token"));
        data.addProperty("NotAfter", formatDate(expireMs));
        data.addProperty("IssueInstant", formatDate(issueMs));
        data.addProperty("ClientAttested", false);
        data.add("DisplayClaims", claims);
        JsonObject env = new JsonObject();
        env.addProperty("IdentityType", identityType);
        env.addProperty("Environment", "Production");
        env.addProperty("Sandbox", "RETAIL");
        env.addProperty("TokenType", "JWT");
        env.addProperty("RelyingParty", "http://auth.xboxlive.com");
        env.addProperty("SubRelyingParty", "");
        env.add("TokenData", data);
        com.prismarine.launcher.Log.i("XAL " + identityType + " diekspor");
        return env;
    }

    public static void removeAccountData(Context ctx, String userId) {
        if (userId == null || userId.isEmpty()) return;
        deleteDirectory(new File(ctx.getApplicationContext().getFilesDir(), "xal/" + encodeUserId(userId)));
    }

    // ── private helpers ──────────────────────────────────────────────────────

    private static void clearXalData(Context ctx) {
        File xalDir = new File(ctx.getApplicationContext().getFilesDir(), "xal");
        File[] files = xalDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().startsWith("Xal.Accounts.json")) continue;
                if (file.isDirectory()) deleteDirectory(file);
                else file.delete();
            }
        }
        if (!ctx.getSharedPreferences(PREFS_KEY, Context.MODE_PRIVATE).edit().clear().commit()) {
            throw new IllegalStateException("Minecraft credentials could not be cleared.");
        }
    }

    private static void writeDeviceIdentity(Context ctx, JsonObject authJson) {
        if (!authJson.has("deviceKeyPair") || !authJson.get("deviceKeyPair").isJsonObject()) return;
        JsonObject kp = authJson.getAsJsonObject("deviceKeyPair");
        if (!kp.has("publicKey") || !kp.has("privateKey")) return;
        SharedPreferences.Editor edit = ctx.getSharedPreferences(PREFS_KEY, Context.MODE_PRIVATE).edit();
        edit.putString("id", "{" + (authJson.has("deviceId") ? authJson.get("deviceId").getAsString() : "") + "}");
        try {
            byte[] pubBytes = Base64.decode(kp.get("publicKey").getAsString(), Base64.DEFAULT);
            byte[] privBytes = Base64.decode(kp.get("privateKey").getAsString(), Base64.DEFAULT);
            edit.putString("public", Base64.encodeToString(pubBytes, Base64.NO_WRAP | Base64.NO_PADDING | Base64.URL_SAFE));
            edit.putString("private", Base64.encodeToString(privBytes, Base64.NO_WRAP | Base64.NO_PADDING | Base64.URL_SAFE));
        } catch (Exception e) {
            edit.putString("public", kp.get("publicKey").getAsString());
            edit.putString("private", kp.get("privateKey").getAsString());
        }
        if (!edit.commit()) throw new IllegalStateException("Minecraft device credentials could not be saved.");
    }

    private static void writeJson(File destination, JsonObject json) {
        AtomicFile file = new AtomicFile(destination);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (Exception error) {
            if (output != null) file.failWrite(output);
            throw new IllegalStateException("Minecraft credentials could not be saved.", error);
        }
    }

    private static JsonObject buildXstsEnvelope(String identityType, String relyingParty,
            String msaUserId, String gamertag, String xuid, JsonObject tokenObj) {
        long expireTimeMs = tokenObj.has("expireTimeMs") ? tokenObj.get("expireTimeMs").getAsLong() : System.currentTimeMillis();
        String tokenStr = tokenObj.has("token") ? tokenObj.get("token").getAsString() : "";
        String uhs = tokenObj.has("userHash") ? tokenObj.get("userHash").getAsString() : "";
        JsonObject xui = new JsonObject();
        xui.addProperty("uhs", uhs); xui.addProperty("gtg", gamertag);
        xui.addProperty("mgt", ""); xui.addProperty("mgs", "");
        xui.addProperty("umg", ""); xui.addProperty("xid", xuid);
        xui.addProperty("agg", ""); xui.addProperty("prv", "");
        xui.addProperty("usr", ""); xui.addProperty("uer", "");
        xui.addProperty("utr", "");
        JsonArray xuiArr = new JsonArray(); xuiArr.add(xui);
        JsonObject displayClaims = new JsonObject(); displayClaims.add("xui", xuiArr);
        JsonObject data = new JsonObject();
        data.addProperty("Token", tokenStr);
        data.addProperty("NotAfter", formatDate(expireTimeMs));
        // V0.0.90: IssueInstant sebelumnya = NotAfter - 8 jam, padahal XSTS hidup 16 jam dan
        // Utoken 14 hari -> IssueInstant jatuh di MASA DEPAN (+7 jam / +3,6 hari) dan token
        // ditolak XAL native. Pakai lifetime asli dan jangan pernah lewat dari "sekarang".
        long lifetimeMs = "Utoken".equals(identityType) ? 14L * 24 * 60 * 60 * 1000L : 16L * 60 * 60 * 1000L;
        long issueMs = System.currentTimeMillis() - 60 * 1000L;
        data.addProperty("IssueInstant", formatDate(issueMs));
        data.addProperty("ClientAttested", false);
        data.add("DisplayClaims", displayClaims);
        JsonObject env = new JsonObject();
        env.addProperty("MsaUserId", msaUserId);
        env.addProperty("HasSignInDisplayClaims", true);
        env.addProperty("IdentityType", identityType);
        env.addProperty("Environment", "Production");
        env.addProperty("Sandbox", "RETAIL");
        env.addProperty("TokenType", "JWT");
        env.addProperty("RelyingParty", relyingParty);
        env.addProperty("SubRelyingParty", "");
        env.add("TokenData", data);
        return env;
    }

    private static String encodeUserId(String userId) {
        return Base64.encodeToString(userId.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static String stringValue(JsonObject json, String key) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : "";
    }

    private static boolean hasValidToken(JsonObject authJson, String key) {
        if (!authJson.has(key) || !authJson.get(key).isJsonObject()) return false;
        JsonObject token = authJson.getAsJsonObject(key);
        return token.has("expireTimeMs")
                && token.get("expireTimeMs").getAsLong() > System.currentTimeMillis()
                && !stringValue(token, "token").isEmpty();
    }

    private static boolean deleteDirectory(File dir) {
        if (dir == null || !dir.exists()) return false;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) {
            if (f.isDirectory()) deleteDirectory(f); else f.delete();
        }
        return dir.delete();
    }

    private static String formatDate(long millis) {
        // V0.0.90: format asli Microsoft = 7 digit pecahan detik (...:33.0723456Z). Parser XAL
        // native bisa ketat, jadi pad 3 digit milidetik jadi 7 digit.
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US);
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(millis)) + "0000Z";
    }
}
