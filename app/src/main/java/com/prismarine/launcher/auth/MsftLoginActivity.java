package com.prismarine.launcher.auth;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.*;

import java.util.UUID;

/**
 * Activity login Microsoft. Dua mode:
 *  1. WebView (default) — buka halaman login MS langsung
 *  2. Device Code — tampil kode + URL, user login di browser/perangkat lain
 */
public class MsftLoginActivity extends Activity {
    private static final String REDIRECT_URI = "https://login.live.com/oauth20_desktop.srf";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Thread authThread;
    private WebView webView;
    /** V0.0.121: redirect bisa terdeteksi lebih dari sekali; kode otorisasi hanya boleh dipakai sekali. */
    private boolean codeHandled;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MsftAuthManager.detectGameVersion(this);
        showModeChoice();
    }

    private void showModeChoice() {
        new AlertDialog.Builder(this)
                .setTitle("Login Microsoft")
                .setMessage("Pilih metode login:")
                .setPositiveButton("WebView (Browser)", (d, w) -> startWebViewLogin())
                .setNegativeButton("Device Code", (d, w) -> startDeviceCodeLogin())
                .setNeutralButton("Batal", (d, w) -> finish())
                .setCancelable(false)
                .show();
    }

    // ── WebView login ────────────────────────────────────────────────────────

    private void startWebViewLogin() {
        codeHandled = false;
        // V0.0.121: buang sesi Microsoft lama di WebView supaya "Tambah akun" benar-benar minta akun baru
        // (bukan otomatis masuk dengan akun yang barusan dipakai).
        try {
            CookieManager cookies = CookieManager.getInstance();
            cookies.removeAllCookies(null);
            cookies.flush();
            WebStorage.getInstance().deleteAllData();
        } catch (Throwable ignored) { }

        webView = new WebView(this);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        setContentView(webView);

        String state = UUID.randomUUID().toString();
        String url = MsftAuthManager.buildAuthorizeUrl(state);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleRedirect(request.getUrl());
            }

            // Cadangan: sebagian redirect server tidak lewat shouldOverrideUrlLoading.
            @Override
            public void onPageStarted(WebView view, String pageUrl, Bitmap favicon) {
                if (pageUrl != null) handleRedirect(Uri.parse(pageUrl));
            }
        });
        webView.loadUrl(url);
    }

    /** @return true kalau URL adalah redirect akhir login (sudah ditangani, jangan dimuat WebView). */
    private boolean handleRedirect(Uri uri) {
        if (uri == null || !uri.toString().startsWith(REDIRECT_URI)) return false;
        if (codeHandled) return true;
        String code = uri.getQueryParameter("code");
        if (code != null) {
            codeHandled = true;
            onCodeReceived(code);
        } else {
            codeHandled = true;
            String error = uri.getQueryParameter("error_description");
            if (error == null) error = uri.getQueryParameter("error");
            showError(error != null ? "Login dibatalkan atau gagal: " + error : "Login dibatalkan atau gagal.");
        }
        return true;
    }

    private void onCodeReceived(String code) {
        showProgress("Memproses login...");
        authThread = new Thread(() -> {
            try {
                net.raphimc.minecraftauth.bedrock.BedrockAuthManager authManager =
                        MsftAuthManager.loginWithCode(code);
                MsftAuthManager.saveFreshLogin(MsftLoginActivity.this, authManager);
                handler.post(() -> {
                    Toast.makeText(this, "Login berhasil!", Toast.LENGTH_SHORT).show();
                    setResult(RESULT_OK);
                    finish();
                });
            } catch (Throwable e) {
                com.prismarine.launcher.Log.e("Login gagal", e);
                handler.post(() -> showError(MsftAuthManager.describeError(e)));
            }
        }, "msft-login");
        authThread.start();
    }

    // ── Device Code login ────────────────────────────────────────────────────

    private void startDeviceCodeLogin() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 48, 48, 48);

        TextView urlText = new TextView(this);
        urlText.setTextSize(14);
        TextView codeText = new TextView(this);
        codeText.setTextSize(28);
        codeText.setTypeface(android.graphics.Typeface.MONOSPACE);
        TextView statusText = new TextView(this);
        statusText.setTextSize(12);
        Button copyBtn = new Button(this);
        copyBtn.setText("Salin Kode");
        Button openBtn = new Button(this);
        openBtn.setText("Buka di browser");
        Button cancelBtn = new Button(this);
        cancelBtn.setText("Batal");

        layout.addView(new TextView(this) {{ setText("Buka URL berikut lalu masukkan kode:"); }});
        layout.addView(urlText);
        layout.addView(codeText);
        layout.addView(statusText);
        layout.addView(copyBtn);
        layout.addView(openBtn);
        layout.addView(cancelBtn);
        setContentView(layout);

        boolean[] cancelled = {false};
        cancelBtn.setOnClickListener(v -> { cancelled[0] = true; finish(); });
        copyBtn.setOnClickListener(v -> {
            String c = codeText.getText().toString();
            if (!c.isEmpty()) {
                ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE))
                        .setPrimaryClip(ClipData.newPlainText("Device Code", c));
                Toast.makeText(this, "Kode disalin", Toast.LENGTH_SHORT).show();
            }
        });
        openBtn.setOnClickListener(v -> {
            String u = urlText.getText().toString().trim();
            if (u.isEmpty()) {
                Toast.makeText(this, "Alamat login belum siap, tunggu sebentar.", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            } catch (Throwable t) {
                Toast.makeText(this, "Tidak ada browser. Buka alamat itu manual di browser lain.", Toast.LENGTH_LONG).show();
            }
        });

        authThread = new Thread(() -> {
            try {
                net.raphimc.minecraftauth.bedrock.BedrockAuthManager authManager =
                        MsftAuthManager.loginWithDeviceCode(
                                deviceCode -> handler.post(() -> {
                                    urlText.setText(deviceCode.getVerificationUri());
                                    codeText.setText(deviceCode.getUserCode());
                                    statusText.setText("Menunggu login...");
                                }),
                                () -> cancelled[0] || isFinishing(),
                                state -> handler.post(() -> {
                                    switch (state) {
                                        case WAITING: statusText.setText("Menunggu login..."); break;
                                        case RETRYING: statusText.setText("Mencoba ulang..."); break;
                                        case AUTHORIZED: statusText.setText("Authorized! Memproses akun Xbox, tunggu sampai 30 detik..."); copyBtn.setEnabled(false); openBtn.setEnabled(false); break;
                                    }
                                })
                        );
                MsftAuthManager.saveFreshLogin(MsftLoginActivity.this, authManager);
                handler.post(() -> {
                    Toast.makeText(this, "Login berhasil!", Toast.LENGTH_SHORT).show();
                    setResult(RESULT_OK);
                    finish();
                });
            } catch (Throwable e) {
                com.prismarine.launcher.Log.e("Login device code gagal", e);
                if (!cancelled[0]) handler.post(() -> showError(MsftAuthManager.describeError(e)));
            }
        }, "msft-device-login");
        authThread.start();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void showProgress(String msg) {
        TextView tv = new TextView(this);
        tv.setText(msg);
        tv.setGravity(android.view.Gravity.CENTER);
        tv.setTextSize(16);
        setContentView(tv);
    }

    private void showError(String msg) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Login Gagal")
                .setMessage(msg)
                .setPositiveButton("Coba Lagi", (d, w) -> showModeChoice())
                .setNegativeButton("Batal", (d, w) -> finish())
                .show();
    }

    @Override
    public void onBackPressed() {
        // V0.0.121: Back di halaman login Microsoft mundur satu halaman dulu, baru keluar.
        if (webView != null && !codeHandled && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (authThread != null) authThread.interrupt();
        if (webView != null) {
            try { webView.destroy(); } catch (Throwable ignored) { }
            webView = null;
        }
    }
}
