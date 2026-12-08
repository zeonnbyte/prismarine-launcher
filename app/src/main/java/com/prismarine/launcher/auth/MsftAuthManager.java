package com.prismarine.launcher.auth;

import android.content.Context;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.lenni0451.commons.httpclient.HttpClient;
import net.lenni0451.commons.httpclient.HttpResponse;
import net.lenni0451.commons.gson.elements.GsonObject;
import net.lenni0451.commons.httpclient.exceptions.HttpRequestException;
import net.raphimc.minecraftauth.MinecraftAuth;
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager;
import net.raphimc.minecraftauth.bedrock.model.MinecraftCertificateChain;
import net.raphimc.minecraftauth.msa.data.MsaConstants;
import net.raphimc.minecraftauth.msa.data.MsaEnvironment;
import net.raphimc.minecraftauth.msa.exception.MsaRequestException;
import net.raphimc.minecraftauth.msa.model.MsaApplicationConfig;
import net.raphimc.minecraftauth.msa.model.MsaDeviceCode;
import net.raphimc.minecraftauth.msa.model.MsaToken;
import net.raphimc.minecraftauth.msa.request.MsaAuthCodeTokenRequest;
import net.raphimc.minecraftauth.msa.request.MsaDeviceCodeRequest;
import net.raphimc.minecraftauth.msa.request.MsaDeviceCodeTokenRequest;
import net.raphimc.minecraftauth.msa.request.MsaRefreshTokenRequest;
import net.raphimc.minecraftauth.util.Expirable;
import net.raphimc.minecraftauth.util.holder.Holder;
import net.raphimc.minecraftauth.util.http.exception.ApiHttpRequestException;
import net.raphimc.minecraftauth.util.http.exception.InformativeHttpRequestException;
import net.raphimc.minecraftauth.xbl.exception.XblRequestException;
import net.raphimc.minecraftauth.xbl.model.XblUserProfile;

import com.prismarine.launcher.BuildConfig;
// R not needed in MsftAuthManager
import com.prismarine.launcher.auth.XalExporter;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import javax.net.ssl.SSLException;

public final class MsftAuthManager {
    public enum LaunchAccountState {
        READY,
        CACHED_OFFLINE,
        SIGNED_OUT_OFFLINE,
        NO_ACCOUNT
    }
    public enum DeviceCodeState {
        WAITING,
        RETRYING,
        AUTHORIZED
    }

    private static final String TAG = "MsftAuthManager";
    private static final String DEFAULT_GAME_VERSION = "1.21.110";
    /** V0.0.121: versi game untuk request sertifikat Bedrock, diambil dari Minecraft yang terinstal. */
    private static volatile String gameVersion = DEFAULT_GAME_VERSION;
    private static final long MIN_DEVICE_POLL_INTERVAL_MS = 5000L;
    private static final long SLOW_DOWN_INCREMENT_MS = 5000L;
    private static final long MAX_TRANSIENT_RETRY_DELAY_MS = 10000L;
    private static final int ACCOUNT_NETWORK_RETRY_COUNT = 4;
    private static final long TOKEN_EXPIRY_MARGIN_MS = 5 * 60 * 1000L;
    private static final long XSTS_REFRESH_MARGIN_MS = 20L * 60 * 60 * 1000L;
    private static final long MSA_REFRESH_MARGIN_MS = 60L * 60 * 1000L;
    private static final long LONG_TOKEN_REFRESH_MARGIN_MS = 24L * 60 * 60 * 1000L;

    public static final String DEFAULT_CLIENT_ID = MsaConstants.BEDROCK_ANDROID_TITLE_ID;
    public static final String DEFAULT_SCOPE = MsaConstants.SCOPE_TITLE_AUTH;

    private MsftAuthManager() {
    }

    /** Ambil 3 angka pertama versionName Minecraft asli (mis. 1.26.66.1 -> 1.26.66). Gagal = pakai nilai sebelumnya. */
    public static void detectGameVersion(Context context) {
        try {
            String name = context.getApplicationContext().getPackageManager()
                    .getPackageInfo(com.prismarine.launcher.MinecraftLoader.MC_PKG, 0).versionName;
            if (name == null) return;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+\\.\\d+\\.\\d+)").matcher(name.trim());
            if (m.find()) gameVersion = m.group(1);
        } catch (Throwable ignored) {
            // Minecraft belum terinstal / versi tak terbaca
        }
    }

    public static MsaApplicationConfig getAppConfig() {
        return new MsaApplicationConfig(
                DEFAULT_CLIENT_ID,
                DEFAULT_SCOPE,
                null,
                MsaEnvironment.LIVE.getNativeClientUrl(),
                MsaEnvironment.LIVE
        );
    }

    public static String buildAuthorizeUrl(String state) {
        MsaApplicationConfig config = getAppConfig();
        return Uri.parse(config.getEnvironment().getAuthorizeUrl())
                .buildUpon()
                .appendQueryParameter("client_id", config.getClientId())
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("response_mode", "query")
                .appendQueryParameter("scope", config.getScope())
                .appendQueryParameter("redirect_uri", config.getRedirectUri())
                .appendQueryParameter("state", state)
                .appendQueryParameter("display", "touch")
                .appendQueryParameter("prompt", "select_account")
                .build()
                .toString();
    }

    public static BedrockAuthManager loginWithCode(String code) throws Exception {
        if (TextUtils.isEmpty(code)) {
            throw new IllegalArgumentException("Microsoft mengembalikan kode otorisasi kosong.");
        }
        HttpClient httpClient = createHttpClient();
        MsaApplicationConfig config = getAppConfig();
        MsaToken token = httpClient.executeAndHandle(new MsaAuthCodeTokenRequest(config, code));
        return BedrockAuthManager.create(httpClient, gameVersion)
                .msaApplicationConfig(config)
                .login(token);
    }

    /** Login ulang dari refresh token (dipakai import akun yang login lewat game). */
    public static BedrockAuthManager loginWithRefreshToken(String refreshToken) throws Exception {
        if (TextUtils.isEmpty(refreshToken)) {
            throw new IllegalArgumentException("Refresh token kosong.");
        }
        HttpClient httpClient = createHttpClient();
        MsaApplicationConfig config = getAppConfig();
        MsaToken stale = new MsaToken(0L, "", refreshToken);
        MsaToken token = httpClient.executeAndHandle(new MsaRefreshTokenRequest(config, stale));
        if (TextUtils.isEmpty(token.getRefreshToken())) {
            token = new MsaToken(token.getExpireTimeMs(), token.getAccessToken(), refreshToken);
        }
        return BedrockAuthManager.create(httpClient, gameVersion)
                .msaApplicationConfig(config)
                .login(token);
    }

    public static BedrockAuthManager loginWithDeviceCode(
            Consumer<MsaDeviceCode> codeConsumer,
            BooleanSupplier cancelled,
            Consumer<DeviceCodeState> stateConsumer
    ) throws Exception {
        HttpClient httpClient = createHttpClient();
        MsaApplicationConfig config = getAppConfig();
        MsaDeviceCode deviceCode = executeWithNetworkRetry(
                () -> httpClient.executeAndHandle(new DeviceAuthorizationRequest(config)),
                cancelled,
                null,
                ACCOUNT_NETWORK_RETRY_COUNT
        );
        if (codeConsumer != null) {
            codeConsumer.accept(deviceCode);
        }
        emitState(stateConsumer, DeviceCodeState.WAITING);

        long intervalMs = Math.max(MIN_DEVICE_POLL_INTERVAL_MS, deviceCode.getIntervalMs());
        long nextPollAt = SystemClock.elapsedRealtime() + intervalMs;
        int transientFailureCount = 0;

        while (!deviceCode.isExpired()) {
            ensureNotCancelled(cancelled);
            sleepUntil(nextPollAt, cancelled);
            ensureNotCancelled(cancelled);
            if (deviceCode.isExpired()) break;

            try {
                MsaToken token = httpClient.executeAndHandle(new DeviceTokenRequest(config, deviceCode));
                emitState(stateConsumer, DeviceCodeState.AUTHORIZED);
                return BedrockAuthManager.create(httpClient, gameVersion)
                        .msaApplicationConfig(config)
                        .login(token);
            } catch (MsaRequestException e) {
                transientFailureCount = 0;
                String error = normalizeError(e.getError());
                int status = e.getResponse() != null ? e.getResponse().getStatusCode() : 0;
                if ("authorization_pending".equals(error)) {
                    emitState(stateConsumer, DeviceCodeState.WAITING);
                    nextPollAt = SystemClock.elapsedRealtime() + intervalMs;
                    continue;
                }
                if ("slow_down".equals(error)) {
                    intervalMs += SLOW_DOWN_INCREMENT_MS;
                    emitState(stateConsumer, DeviceCodeState.WAITING);
                    nextPollAt = SystemClock.elapsedRealtime() + intervalMs;
                    continue;
                }
                if ("temporarily_unavailable".equals(error)) {
                    emitState(stateConsumer, DeviceCodeState.RETRYING);
                    nextPollAt = SystemClock.elapsedRealtime() + intervalMs;
                    continue;
                }
                if ("authorization_declined".equals(error) || "access_denied".equals(error)) {
                    throw new SecurityException("Login Microsoft ditolak.", e);
                }
                if ("bad_verification_code".equals(error)) {
                    throw new SecurityException("Microsoft menolak kode perangkat. Mulai login lagi.", e);
                }
                if ("expired_token".equals(error)) {
                    throw new TimeoutException("Kode perangkat Microsoft sudah kedaluwarsa. Mulai login lagi.");
                }
                throw e;
            } catch (InformativeHttpRequestException e) {
                int status = e.getResponse() != null ? e.getResponse().getStatusCode() : 0;
                if (isRetryableHttpStatus(status)) {
                    transientFailureCount++;
                    emitState(stateConsumer, DeviceCodeState.RETRYING);
                    nextPollAt = SystemClock.elapsedRealtime() + transientRetryDelay(intervalMs, transientFailureCount);
                    continue;
                }
                throw e;
            } catch (Exception e) {
                if (isTransientNetworkFailure(e)) {
                    transientFailureCount++;
                    emitState(stateConsumer, DeviceCodeState.RETRYING);
                    nextPollAt = SystemClock.elapsedRealtime() + transientRetryDelay(intervalMs, transientFailureCount);
                    continue;
                }
                throw e;
            }
        }

        throw new TimeoutException("Kode perangkat Microsoft sudah kedaluwarsa. Mulai login lagi.");
    }

    private static final class DeviceAuthorizationRequest extends MsaDeviceCodeRequest {
        DeviceAuthorizationRequest(MsaApplicationConfig config) throws java.net.MalformedURLException {
            super(config);
        }

        @Override
        public MsaDeviceCode handle(HttpResponse response, GsonObject json) {
            String uri = json.getString("verification_uri", json.getString("verification_url", null));
            if (TextUtils.isEmpty(uri)) throw new IllegalStateException("Microsoft tidak mengembalikan alamat verifikasi.");
            return new MsaDeviceCode(System.currentTimeMillis() + json.reqInt("expires_in") * 1000L,
                    json.getInt("interval", 5) * 1000L, json.reqString("device_code"),
                    json.reqString("user_code"), uri);
        }

        @Override
        public void handleError(HttpResponse response, GsonObject json) throws IOException {
            throwDeviceError(response, json);
        }
    }

    private static final class DeviceTokenRequest extends MsaDeviceCodeTokenRequest {
        DeviceTokenRequest(MsaApplicationConfig config, MsaDeviceCode code) throws java.net.MalformedURLException {
            super(config, code);
        }

        @Override
        public void handleError(HttpResponse response, GsonObject json) throws IOException {
            throwDeviceError(response, json);
        }
    }

    private static void throwDeviceError(HttpResponse response, GsonObject json) throws IOException {
        String error = json.getString("error", null);
        if (!TextUtils.isEmpty(error)) {
            throw new MsaRequestException(response, error, json.getString("error_description", error));
        }
    }

    public static synchronized LaunchAccountState prepareAccountForLaunch(Context context) throws Exception {
        return prepareAccountForLaunch(context, hasInternetConnection(context), null);
    }

    static synchronized LaunchAccountState prepareAccountForLaunch(Context context, boolean online, HttpClient client) throws Exception {
        MsftAccountStore.MsftAccount active = MsftAccountStore.getActive(context);
        // V0.0.120: akun hasil login di game dikelola XAL game sendiri; launcher tidak refresh/menimpa apa pun.
        if (active != null && active.nativeLogin) {
            return XalNativeImporter.hasNativeLoginData(context) ? LaunchAccountState.READY : LaunchAccountState.NO_ACCOUNT;
        }
        // V0.0.121: tanpa akun sama sekali = NO_ACCOUNT (tawarkan login via game), bukan "sesi offline tidak tersedia".
        if (active == null) return LaunchAccountState.NO_ACCOUNT;
        if (!online) return prepareCachedAccount(context, active);
        try {
            HttpClient launchClient = client == null ? createHttpClient().setConnectTimeout(3000).setReadTimeout(7000) : client;
            refreshSavedAccount(context, active.id, false, launchClient);
            return LaunchAccountState.READY;
        } catch (Exception error) {
            if (!isTransientNetworkFailure(error)) throw error;
            return prepareCachedAccount(context, MsftAccountStore.find(context, active.id));
        }
    }

    private static LaunchAccountState prepareCachedAccount(Context context, MsftAccountStore.MsftAccount account) {
        return account != null && XalExporter.prepareCachedAccount(context, account)
                ? LaunchAccountState.CACHED_OFFLINE : LaunchAccountState.SIGNED_OUT_OFFLINE;
    }

    public static boolean hasInternetConnection(Context context) {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) return true;
        try {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(manager.getActiveNetwork());
            return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (SecurityException ignored) {
            return true;
        }
    }

    public static synchronized MsftAccountStore.MsftAccount prepareActiveAccount(Context context) throws Exception {
        MsftAccountStore.MsftAccount active = MsftAccountStore.getActive(context);
        if (active == null) {
            throw new IllegalStateException("Belum ada akun Microsoft yang dipilih. Login dulu lewat tombol akun.");
        }
        return executeWithNetworkRetry(
                () -> refreshSavedAccount(context, active.id, false),
                null,
                null,
                ACCOUNT_NETWORK_RETRY_COUNT
        );
    }

    public static synchronized MsftAccountStore.MsftAccount refreshAccountAndActivate(Context context, String id) throws Exception {
        return executeWithNetworkRetry(
                () -> refreshSavedAccount(context, id, true),
                null,
                null,
                ACCOUNT_NETWORK_RETRY_COUNT
        );
    }

    private static MsftAccountStore.MsftAccount refreshSavedAccount(Context context, String id, boolean activate) throws Exception {
        return refreshSavedAccount(context, id, activate, createHttpClient());
    }

    private static MsftAccountStore.MsftAccount refreshSavedAccount(Context context, String id, boolean activate, HttpClient httpClient) throws Exception {
        MsftAccountStore.MsftAccount account = MsftAccountStore.find(context, id);
        if (account == null || TextUtils.isEmpty(account.serializedAuthManager)) {
            throw new IllegalArgumentException("Data akun hilang atau rusak. Login ulang.");
        }
        JsonObject json = JsonParser.parseString(account.serializedAuthManager).getAsJsonObject();
        if (XalExporter.importRefreshToken(context, account, json)) {
            MsftAccountStore.updateAuth(context, id, json.toString());
        }
        BedrockAuthManager authManager = BedrockAuthManager.fromJson(httpClient, gameVersion, json);
        authManager.getMsaToken().getChangeListeners().add(() ->
                MsftAccountStore.updateAuth(context, id, BedrockAuthManager.toJson(authManager).toString()));
        try {
            refreshXalCredentials(authManager);
        } catch (Exception error) {
            try {
                MsftAccountStore.updateAuth(context, id, BedrockAuthManager.toJson(authManager).toString());
            } catch (Exception saveError) {
                error.addSuppressed(saveError);
            }
            throw error;
        }
        MsftAccountStore.MsftAccount refreshed = MsftAccountStore.updateAuth(
                context, id, BedrockAuthManager.toJson(authManager).toString());
        if (activate) {
            MsftAccountStore.setActive(context, id);
            refreshed = MsftAccountStore.find(context, id);
        } else {
            MsftAccountStore.exportActiveAccount(context, id);
        }
        return refreshed;
    }

    private static <T extends Expirable> T refreshToken(Holder<T> holder) throws IOException { return refreshToken(holder, TOKEN_EXPIRY_MARGIN_MS); }
    private static <T extends Expirable> T refreshToken(Holder<T> holder, long marginMs) throws IOException {
        T token = holder.getCached();
        if (token == null || token.getExpireTimeMs() <= System.currentTimeMillis() + marginMs) {
            return holder.refresh();
        }
        return token;
    }

    private static void refreshMsaToken(BedrockAuthManager authManager) throws IOException {
        MsaToken token = authManager.getMsaToken().getCached();
        if (token == null) {
            throw new IllegalStateException("Kredensial Microsoft hilang. Login ulang lewat tombol akun.");
        }
        if (token.getExpireTimeMs() > System.currentTimeMillis() + MSA_REFRESH_MARGIN_MS) return;
        if (TextUtils.isEmpty(token.getRefreshToken())) {
            throw new IllegalStateException("Sesi Microsoft tidak bisa diperbarui. Login ulang lewat tombol akun.");
        }
        MsaToken refreshed = authManager.getHttpClient().executeAndHandle(
                new MsaRefreshTokenRequest(authManager.getMsaApplicationConfig(), token));
        if (TextUtils.isEmpty(refreshed.getRefreshToken())) {
            refreshed = new MsaToken(refreshed.getExpireTimeMs(), refreshed.getAccessToken(), token.getRefreshToken());
        }
        authManager.getMsaToken().set(refreshed);
    }

    private static void refreshXalCredentials(BedrockAuthManager authManager) throws IOException, InterruptedException {
        refreshXalCredentials(authManager, null);
    }

    private static void refreshXalCredentials(BedrockAuthManager authManager, BooleanSupplier cancelled) throws IOException, InterruptedException {
        ensureNotCancelled(cancelled);
        refreshMsaToken(authManager);
        ensureNotCancelled(cancelled);
        refreshToken(authManager.getXblDeviceToken(), LONG_TOKEN_REFRESH_MARGIN_MS);
        ensureNotCancelled(cancelled);
        refreshToken(authManager.getXblUserToken(), LONG_TOKEN_REFRESH_MARGIN_MS);
        ensureNotCancelled(cancelled);
        if (authManager.getMsaApplicationConfig().isTitleClientId()) {
            refreshToken(authManager.getXblTitleToken(), LONG_TOKEN_REFRESH_MARGIN_MS);
        }
        ensureNotCancelled(cancelled);
        refreshToken(authManager.getBedrockXstsToken(), XSTS_REFRESH_MARGIN_MS);
        ensureNotCancelled(cancelled);
        refreshToken(authManager.getXboxLiveXstsToken(), XSTS_REFRESH_MARGIN_MS);
        ensureNotCancelled(cancelled);
        refreshToken(authManager.getMinecraftCertificateChain());
        ensureNotCancelled(cancelled);
        try {
            refreshToken(authManager.getPlayFabXstsToken(), XSTS_REFRESH_MARGIN_MS);
        } catch (IOException error) {
            Log.w(TAG, "PlayFab token unavailable", error);
        }
        ensureNotCancelled(cancelled);
        try {
            refreshToken(authManager.getRealmsXstsToken(), XSTS_REFRESH_MARGIN_MS);
        } catch (IOException error) {
            Log.w(TAG, "Realms token unavailable", error);
        }
    }

    public static MsftAccountStore.MsftAccount saveAccountAndActivateWithRetry(
            Context context,
            BedrockAuthManager authManager,
            BooleanSupplier cancelled,
            Runnable retryCallback
    ) throws Exception {
        return executeWithNetworkRetry(
                () -> saveAccountAndActivate(context, authManager, cancelled),
                cancelled,
                retryCallback,
                ACCOUNT_NETWORK_RETRY_COUNT
        );
    }

    public static MsftAccountStore.MsftAccount saveAccountAndActivate(Context context, BedrockAuthManager authManager) throws Exception {
        return saveAccountAndActivate(context, authManager, null);
    }

    private static MsftAccountStore.MsftAccount saveAccountAndActivate(
            Context context, BedrockAuthManager authManager, BooleanSupplier cancelled) throws Exception {
        MsftAccountStore.MsftAccount account = saveAccountOrThrow(context, authManager, cancelled);
        MsftAccountStore.setActive(context, account.id);
        MsftAccountStore.MsftAccount active = MsftAccountStore.find(context, account.id);
        return active != null ? active : account;
    }

    public static MsftAccountStore.MsftAccount saveAccountOrThrow(Context context, BedrockAuthManager authManager) throws Exception {
        return saveAccountOrThrow(context, authManager, null);
    }

    private static MsftAccountStore.MsftAccount saveAccountOrThrow(
            Context context, BedrockAuthManager authManager, BooleanSupplier cancelled) throws Exception {
        return saveAccountOrThrow(context, authManager, cancelled, true);
    }

    private static MsftAccountStore.MsftAccount saveAccountOrThrow(
            Context context, BedrockAuthManager authManager, BooleanSupplier cancelled, boolean refresh) throws Exception {
        ensureNotCancelled(cancelled);
        if (context == null || authManager == null) {
            throw new IllegalArgumentException("Hasil autentikasi tidak ada.");
        }

        if (refresh) refreshXalCredentials(authManager, cancelled);
        XblUserProfile profile = authManager.getXboxUserProfile().getUpToDate();
        MinecraftCertificateChain certificateChain = authManager.getMinecraftCertificateChain().getUpToDate();

        String msaUserId = profile.getId();
        if (TextUtils.isEmpty(msaUserId)) {
            msaUserId = certificateChain.getIdentityXuid();
        }
        if (TextUtils.isEmpty(msaUserId)) {
            throw new IllegalStateException("Microsoft tidak mengembalikan ID akun.");
        }

        String gamertag = profile.getSettings().get("Gamertag");
        String avatarUrl = profile.getSettings().get("AppDisplayPicRaw");
        String minecraftUsername = certificateChain.getIdentityDisplayName();
        String xuid = certificateChain.getIdentityXuid();

        String serialized = BedrockAuthManager.toJson(authManager).toString();
        ensureNotCancelled(cancelled);
        MsftAccountStore.MsftAccount account = MsftAccountStore.addOrUpdate(
                context,
                msaUserId,
                gamertag,
                minecraftUsername,
                xuid,
                avatarUrl,
                serialized
        );
        if (account == null) {
            throw new IllegalStateException("Akun Microsoft gagal disimpan.");
        }
        return account;
    }

    /** V0.0.101: setelah login baru token sudah segar, jangan refresh ulang semuanya. */
    public static MsftAccountStore.MsftAccount saveFreshLogin(Context context, BedrockAuthManager authManager) throws Exception {
        MsftAccountStore.MsftAccount account = saveAccountOrThrow(context, authManager, null, false);
        MsftAccountStore.setActive(context, account.id);
        MsftAccountStore.MsftAccount active = MsftAccountStore.find(context, account.id);
        return active != null ? active : account;
    }

    public static void saveAccount(Context context, BedrockAuthManager authManager) {
        try {
            saveAccountOrThrow(context, authManager);
        } catch (Exception e) {
            Log.e(TAG, "Failed to save account", e);
        }
    }

    public static String describeError(Throwable throwable) {
        Throwable error = unwrap(throwable);

        if (error instanceof CancellationException || error instanceof InterruptedException) {
            return "Login Microsoft dibatalkan.";
        }
        if (error instanceof UnknownHostException) {
            return "Tidak ada koneksi internet atau Microsoft tidak bisa dihubungi.";
        }
        if (error instanceof SocketTimeoutException || error instanceof TimeoutException) {
            return "Login Microsoft kehabisan waktu. Cek koneksi lalu coba lagi.";
        }
        if (error instanceof SSLException) {
            return "Koneksi aman ke Microsoft gagal dibuat. Cek jam/tanggal HP dan koneksi.";
        }
        if (error instanceof XblRequestException) {
            XblRequestException xblError = (XblRequestException) error;
            String message = xblError.getErrorMessage();
            if (!TextUtils.isEmpty(message) && !"An unknown error occurred".equals(message)) {
                return message;
            }
            return "Xbox menolak akun ini. Cek profil Xbox, umur, pengaturan keluarga, wilayah, dan privasi akun.";
        }
        if (error instanceof MsaRequestException) {
            MsaRequestException msaError = (MsaRequestException) error;
            String code = normalizeError(msaError.getError());
            if ("invalid_grant".equals(code)) {
                return "Sesi login Microsoft sudah kedaluwarsa atau sudah dipakai. Login ulang.";
            }
            if ("access_denied".equals(code) || "authorization_declined".equals(code)) {
                return "Login Microsoft dibatalkan atau ditolak.";
            }
            if ("expired_token".equals(code)) {
                return "Kode login Microsoft kedaluwarsa. Login ulang.";
            }
            if ("bad_verification_code".equals(code)) {
                return "Microsoft menolak kode perangkat. Mulai login lagi.";
            }
            if (!TextUtils.isEmpty(msaError.getErrorMessage())) {
                return msaError.getErrorMessage();
            }
        }
        if (error instanceof ApiHttpRequestException) {
            ApiHttpRequestException apiError = (ApiHttpRequestException) error;
            if (!TextUtils.isEmpty(apiError.getErrorMessage())) {
                return apiError.getErrorMessage();
            }
        }
        if (error instanceof HttpRequestException) {
            HttpRequestException requestError = (HttpRequestException) error;
            int status = requestError.getResponse() != null ? requestError.getResponse().getStatusCode() : 0;
            if (status == 400) {
                return "Microsoft menolak permintaan login. Mulai login baru atau pakai Device Code.";
            }
            if (status == 401) {
                return "Sesi Microsoft berakhir. Login ulang.";
            }
            if (status == 403) {
                return "Microsoft atau Xbox menolak akses akun ini.";
            }
            if (status == 429) {
                return "Terlalu banyak percobaan login. Tunggu sebentar lalu coba lagi.";
            }
            if (status >= 500) {
                return "Microsoft atau Xbox sedang bermasalah. Coba lagi nanti.";
            }
        }

        String message = error != null ? error.getMessage() : null;
        if (TextUtils.isEmpty(message) || "{}".equals(message.trim())) {
            return "Login Microsoft gagal. Mulai login baru atau pakai Device Code.";
        }
        return message;
    }

    public static String describeError(Context context, Throwable throwable) {
        // Simplified: delegate to non-Context variant (no string resources in Prismarine)
        return describeError(throwable);
    }

    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    private static <T> T executeWithNetworkRetry(
            ThrowingSupplier<T> supplier,
            BooleanSupplier cancelled,
            Runnable retryCallback,
            int maxAttempts
    ) throws Exception {
        int attempt = 0;
        while (true) {
            ensureNotCancelled(cancelled);
            try {
                return supplier.get();
            } catch (Exception e) {
                attempt++;
                if (attempt >= maxAttempts || !isTransientNetworkFailure(e)) {
                    throw e;
                }
                if (retryCallback != null) {
                    retryCallback.run();
                }
                sleepWithCancellation(Math.min(MAX_TRANSIENT_RETRY_DELAY_MS, 1000L << Math.min(3, attempt - 1)), cancelled);
            }
        }
    }

    private static boolean isTransientNetworkFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SSLException) {
                return false;
            }
            current = current.getCause();
        }
        current = throwable;
        while (current != null) {
            if (current instanceof UnknownHostException
                    || current instanceof SocketTimeoutException
                    || current instanceof ConnectException
                    || current instanceof NoRouteToHostException
                    || current instanceof SocketException) {
                return true;
            }
            if (current instanceof HttpRequestException) {
                HttpRequestException requestException = (HttpRequestException) current;
                int status = requestException.getResponse() != null
                        ? requestException.getResponse().getStatusCode()
                        : 0;
                if (status == 0 || isRetryableHttpStatus(status)) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isRetryableHttpStatus(int status) {
        return status == 408 || status == 425 || status == 429 || status >= 500;
    }

    private static long transientRetryDelay(long baseIntervalMs, int failureCount) {
        long extra = 1000L << Math.min(3, Math.max(0, failureCount - 1));
        return Math.max(baseIntervalMs, Math.min(MAX_TRANSIENT_RETRY_DELAY_MS, extra));
    }

    private static void emitState(Consumer<DeviceCodeState> consumer, DeviceCodeState state) {
        if (consumer != null) {
            consumer.accept(state);
        }
    }

    private static HttpClient createHttpClient() {
        String version = TextUtils.isEmpty(BuildConfig.VERSION_NAME) ? "unknown" : BuildConfig.VERSION_NAME;
        return MinecraftAuth.createHttpClient("PrismarineLauncher/" + version + " Android").setReadTimeout(15000);
    }

    private static String normalizeError(String error) {
        return error == null ? "" : error.trim().toLowerCase(Locale.ROOT);
    }

    private static Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        Throwable requestError = null;
        while (current != null) {
            if (current instanceof UnknownHostException
                    || current instanceof SocketTimeoutException
                    || current instanceof SSLException
                    || current instanceof TimeoutException
                    || current instanceof InterruptedException
                    || current instanceof CancellationException
                    || current instanceof MsaRequestException
                    || current instanceof XblRequestException) {
                return current;
            }
            if (current instanceof HttpRequestException) {
                requestError = current;
            }
            Throwable cause = current.getCause();
            if (cause == null || cause == current) {
                break;
            }
            current = cause;
        }
        return requestError != null ? requestError : current != null ? current : throwable;
    }

    private static void ensureNotCancelled(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new InterruptedException("Login Microsoft dibatalkan.");
        }
    }

    private static void sleepWithCancellation(long delayMs, BooleanSupplier cancelled) throws InterruptedException {
        sleepUntil(SystemClock.elapsedRealtime() + Math.max(0L, delayMs), cancelled);
    }

    private static void sleepUntil(long targetTimeMs, BooleanSupplier cancelled) throws InterruptedException {
        while (true) {
            ensureNotCancelled(cancelled);
            long remaining = targetTimeMs - SystemClock.elapsedRealtime();
            if (remaining <= 0L) {
                return;
            }
            Thread.sleep(Math.min(remaining, 250L));
        }
    }
}
