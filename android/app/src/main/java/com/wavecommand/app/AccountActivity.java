package com.wavecommand.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Layar sesi satu akun Muse di profil WebView terisolasi agen ini.
 * Login hanya lewat cookie: tanpa sesi cookie, muse.ai tidak dimuat
 * (halaman login email tidak pernah ditampilkan), status jujur + Kembali.
 *
 * Fail-closed: bila profil terisolasi tidak bisa dipasang, muse.ai TIDAK
 * dimuat sama sekali — layar pesan + tombol Kembali, agar akun tidak tercampur.
 */
public class AccountActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private SessionEngine engine;
    private TextView label;
    private String agentId = "agt_muse_utama";
    private String baseLabel = "Sesi Agen";
    private boolean profileOk = false;
    /** Dibuka sebagai alur login (tambah agen / Leader): kembali otomatis setelah login. */
    private boolean autoReturn = false; // set in onCreate; getIntent() is null before attach (force-close cause)
    private boolean pageLoaded = false;
    private boolean captured = false;
    private boolean returning = false;
    private int stableLoginPolls = 0;
    private boolean sawComposer = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /**
     * Polling ringan: begitu cookie hatch= muncul di profil terisolasi ini
     * (sesi cookie terdeteksi), cookie otomatis diambil + disimpan
     * terenkripsi Keystore. Alur login lalu kembali sendiri ke aplikasi
     * utama agar status agen naik Terhubung Nyata; Buka Sesi tetap di sini.
     */
    private final Runnable sessionPoll = new Runnable() {
        @Override
        public void run() {
            if (profileOk && engine != null) {
                boolean present = engine.captureSessionCookie(agentId);
                if (present && !captured) {
                    captured = true;
                    Toast.makeText(AccountActivity.this,
                            "Login terdeteksi, cookie sesi tersimpan otomatis terenkripsi.",
                            Toast.LENGTH_SHORT).show();
                }
                if (autoReturn && pageLoaded && !returning && web != null) {
                    web.evaluateJavascript(
                        "(function(){try{var pw=!!document.querySelector('input[type=\"password\"]');"
                        + "var c=!!document.querySelector('textarea,[contenteditable=\"true\"],[role=\"textbox\"]');"
                        + "return (c&&!pw&&document.readyState==='complete')?'1':'0';}catch(e){return '0';}})()",
                        raw -> {
                            // Wait until post-login page fully rendered: composer
                            // stable across 2 polls (6s) before closing/clearing.
                            if (raw != null && raw.contains("1")) { stableLoginPolls++; sawComposer = true; }
                            else stableLoginPolls = 0;
                            if (stableLoginPolls >= 2 && !returning
                                    && engine.captureSessionCookie(agentId)) {
                                returning = true;
                                engine.markVerified(agentId);
                                clearLoginBrowserData();
                                Toast.makeText(AccountActivity.this,
                                        "Login berhasil, cookie tersimpan, data browser dibersihkan.",
                                        Toast.LENGTH_SHORT).show();
                                handler.postDelayed(AccountActivity.this::finishWithResult, 600);
                            }
                        });
                }
            }
            handler.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        engine = new SessionEngine(this);
        agentId = getIntent().getStringExtra("agentId");
        if (agentId == null) agentId = "agt_muse_utama";
        String title = getIntent().getStringExtra("title");
        String agentName = getIntent().getStringExtra("agentName");
        baseLabel = buildLabel(title, agentName);
        autoReturn = getIntent().getBooleanExtra("directLogin", false);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    this::onBackPressed);
        }

        if (!SessionEngine.profilesSupported()) {
            showUnsupported();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        rootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#f2f2f7"));

        web = new WebView(this);
        profileOk = SessionEngine.attachProfile(web, agentId);
        if (!profileOk) {
            web.destroy();
            web = null;
            showUnsupported();
            return;
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        CookieManager cm = engine.cookieManager(agentId);
        if (cm != null) {
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(web, true);
        }
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageLoaded = true;
                hideStatus();
                if (profileOk) {
                    engine.captureSessionCookie(agentId);
                    view.evaluateJavascript(
                        "(function(){try{var pw=!!document.querySelector('input[type=\"password\"]');"
                        + "var c=!!document.querySelector('textarea,[contenteditable=\"true\"],[role=\"textbox\"]');"
                        + "return (c&&!pw)?'1':'0';}catch(e){return '0';}})()",
                        raw -> { if (raw != null && raw.contains("1")) {
                            sawComposer = true; engine.markVerified(agentId);
                            engine.captureSessionCookie(agentId);
                        } });
                }
                flushProfileCookies();
                handler.removeCallbacks(sessionPoll);
                handler.post(sessionPoll);
            }
        });
        webClientErrors();
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                fileCallback = callback;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(Intent.createChooser(i, "Pilih file"), 77);
                return true;
            }
        });
        // Tombol kembali jelas selalu tampil di atas browser login.
        Button backBtn = new Button(this);
        backBtn.setText("\u2039 Kembali ke aplikasi");
        backBtn.setTextSize(16);
        backBtn.setAllCaps(false);
        backBtn.setOnClickListener(v -> onBackPressed());
        root.addView(backBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        if (autoReturn) clearLoginBrowserData();
        engine.restoreCookie(agentId);
        if (!engine.hasSession(agentId) && !autoReturn) {
            showNoSession();
            return;
        }
        showStatus(autoReturn ? "Login langsung: masuk di halaman ini, cookie diambil otomatis lalu data browser dibersihkan." : "Memuat sesi agen…");
        web.loadUrl(SessionEngine.MUSE_URL);
    }

    private TextView statusView;
    private LinearLayout rootLayout;
    private void showStatus(String text) {
        if (rootLayout == null) return;
        if (statusView == null) {
            statusView = new TextView(this);
            statusView.setTextSize(15);
            statusView.setTextColor(Color.parseColor("#1c1c1e"));
            statusView.setGravity(Gravity.CENTER);
            int pad = (int) (20 * getResources().getDisplayMetrics().density);
            statusView.setPadding(pad, pad, pad, pad);
            rootLayout.addView(statusView, 0);
        }
        statusView.setText(text);
        statusView.setVisibility(android.view.View.VISIBLE);
    }
    private void hideStatus() {
        if (statusView != null) statusView.setVisibility(android.view.View.GONE);
    }
    private void webClientErrors() {
        // Error muat halaman: status jujur + jalan kembali, bukan layar putih.
        handler.postDelayed(() -> {
            if (!pageLoaded && web != null) {
                showStatus("Sesi belum termuat. Periksa internet, lalu kembali dan coba Buka Sesi lagi.");
            }
        }, 20000);
    }
    private void showNoSession() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#f2f2f7"));
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        TextView msg = new TextView(this);
        msg.setText("Belum ada sesi cookie untuk agen ini.\n\n"
                + "Login hanya lewat cookie: kembali, buka Menu agen, "
                + "lalu masukkan cookie akunnya.");
        msg.setTextSize(16);
        msg.setTextColor(Color.parseColor("#1c1c1e"));
        msg.setGravity(Gravity.CENTER);
        Button back = new Button(this);
        back.setText("Kembali");
        back.setOnClickListener(v -> finishWithResult());
        root.addView(msg);
        root.addView(back);
        setContentView(root);
    }
    private static String buildLabel(String title, String agentName) {
        String name = agentName != null && !agentName.trim().isEmpty() ? agentName.trim() : null;
        if (name != null) return "Sesi " + name + " · cookie terisolasi";
        return (title != null && !title.isEmpty() ? title : "Sesi Agen") + " · sesi terisolasi";
    }

    /** Profil terisolasi tidak tersedia: jangan load muse.ai, jangan sentuh cookie global. */
    private void showUnsupported() {
        profileOk = false;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#f2f2f7"));
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        TextView msg = new TextView(this);
        msg.setText("WebView HP ini tidak mendukung profil terisolasi. "
                + "Login dibatalkan agar akun tidak tercampur.");
        msg.setTextSize(16);
        msg.setTextColor(Color.parseColor("#1c1c1e"));
        msg.setGravity(Gravity.CENTER);
        Button back = new Button(this);
        back.setText("Kembali");
        back.setOnClickListener(v -> {
            Intent data = new Intent();
            data.putExtra("agentId", agentId);
            data.putExtra("sessionPresent", false);
            setResult(RESULT_CANCELED, data);
            finish();
        });
        root.addView(msg);
        root.addView(back);
        setContentView(root);
    }

    /** Hapus sesi profil agen ini saja, lalu muat ulang muse.ai untuk login akun lain. */
    private void logoutAndReload() {
        if (!profileOk || web == null) return;
        web.stopLoading();
        web.loadUrl("about:blank");
        captured = false;
        returning = false;
        pageLoaded = false;
        engine.deleteSession(agentId);
        // Profil baru dengan nama sama agar WebView tetap terisolasi untuk agen ini.
        profileOk = SessionEngine.attachProfile(web, agentId);
        if (!profileOk) {
            Toast.makeText(this,
                    "Profil terisolasi gagal dipasang ulang. Login dibatalkan agar akun tidak tercampur.",
                    Toast.LENGTH_LONG).show();
            showUnsupported();
            return;
        }
        web.clearHistory();
        web.clearCache(true);
        Toast.makeText(this, "Sesi agen ini dihapus. Login lagi dengan akun tujuan.",
                Toast.LENGTH_SHORT).show();
        web.loadUrl(SessionEngine.MUSE_URL);
    }

    /** Bersihkan cache/history/form browser login ini; cookie sesi agen tetap. */
    private void clearLoginBrowserData() {
        if (web == null) return;
        try { web.stopLoading(); } catch (Throwable ignored) {}
        try { web.clearCache(true); } catch (Throwable ignored) {}
        try { web.clearHistory(); } catch (Throwable ignored) {}
        try { web.clearFormData(); } catch (Throwable ignored) {}
        try { web.clearMatches(); } catch (Throwable ignored) {}
        flushProfileCookies();
    }

    private void flushProfileCookies() {
        if (!profileOk || engine == null) return;
        CookieManager cm = engine.cookieManager(agentId);
        if (cm != null) cm.flush();
    }

    private void finishWithResult() {
        // Ambil cookie sesi profil ini otomatis sebelum kembali ke HTML.
        boolean present = profileOk && engine.captureSessionCookie(agentId);
        if (present && sawComposer) engine.markVerified(agentId);
        // Data browser login dibersihkan sebelum keluar; cookie sesi tetap.
        clearLoginBrowserData();
        flushProfileCookies();
        Intent data = new Intent();
        data.putExtra("agentId", agentId);
        data.putExtra("sessionPresent", present);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    protected void onPause() {
        boolean present = profileOk && engine.captureSessionCookie(agentId);
        flushProfileCookies();
        if (profileOk) {
            Intent data = new Intent();
            data.putExtra("agentId", agentId);
            data.putExtra("sessionPresent", present);
            setResult(RESULT_OK, data);
        }
        super.onPause();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 77 && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    result = new Uri[data.getClipData().getItemCount()];
                    for (int i = 0; i < result.length; i++) {
                        result[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        // Back/gestur selalu keluar ke aplikasi. Riwayat WebView muse.ai
        // (SPA) tidak pernah ditelusuri mundur: itu yang membuat back
        // tertahan di browser dan tidak kembali ke aplikasi.
        if (returning) return;
        returning = true;
        finishWithResult();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(sessionPoll);
        flushProfileCookies();
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
