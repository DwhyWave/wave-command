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
 * Session screen for one Muse account in this agent's isolated WebView profile.
 * Email & password login / code / forgot password happen on the muse.ai page
 * inside the app; the password is never stored by the app.
 *
 * Fail-closed: if the isolated profile cannot be attached, muse.ai is NOT
 * loaded at all — a message screen + Back button, so accounts never get mixed up.
 */
public class AccountActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private SessionEngine engine;
    private TextView label;
    private String agentId = "agt_muse_utama";
    private String baseLabel = "Agent Session";
    private boolean profileOk = false;
    /** Opened as a login flow (add agent / Leader): returns automatically after login. */
    private boolean autoReturn = false;
    private boolean pageLoaded = false;
    private boolean captured = false;
    private boolean returning = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /**
     * Light polling: as soon as the hatch= cookie appears in this isolated
     * profile (email/password login succeeded), the cookie is captured
     * automatically + stored Keystore-encrypted. The login flow then returns
     * to the main app on its own so the agent status rises to Real Connected;
     * Open Session stays here.
     */
    private final Runnable sessionPoll = new Runnable() {
        @Override
        public void run() {
            if (profileOk && label != null && engine != null) {
                boolean present = engine.captureSessionCookie(agentId);
                if (present && !captured) {
                    captured = true;
                    Toast.makeText(AccountActivity.this,
                            "Login detected; session cookie saved automatically, encrypted.",
                            Toast.LENGTH_SHORT).show();
                }
                label.setText(baseLabel + (present
                        ? " · session detected · cookie saved automatically"
                        : " · not logged in yet"));
                if (present && autoReturn && pageLoaded && !returning) {
                    returning = true;
                    handler.postDelayed(AccountActivity.this::finishWithResult, 1200);
                }
            }
            handler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        engine = new SessionEngine(this);
        agentId = getIntent().getStringExtra("agentId");
        if (agentId == null) agentId = "agt_muse_utama";
        String title = getIntent().getStringExtra("title");
        String email = getIntent().getStringExtra("email");
        String agentName = getIntent().getStringExtra("agentName");
        baseLabel = buildLabel(title, agentName, email);
        autoReturn = (email != null && !email.trim().isEmpty())
                || (title != null && title.startsWith("Login"));

        if (!SessionEngine.profilesSupported()) {
            showUnsupported();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#f2f2f7"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        bar.setPadding(pad, pad / 2, pad, pad / 2);
        Button back = new Button(this);
        back.setText("‹ Back");
        back.setOnClickListener(v -> finishWithResult());
        label = new TextView(this);
        label.setText(baseLabel);
        label.setTextSize(15);
        label.setTextColor(Color.parseColor("#1c1c1e"));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        Button logout = new Button(this);
        logout.setText("Log out & switch account");
        logout.setOnClickListener(v -> logoutAndReload());
        bar.addView(back);
        bar.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(logout);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
                if (profileOk) engine.captureSessionCookie(agentId);
                flushProfileCookies();
                handler.removeCallbacks(sessionPoll);
                handler.post(sessionPoll);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                fileCallback = callback;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(Intent.createChooser(i, "Choose file"), 77);
                return true;
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        engine.restoreCookie(agentId);
        web.loadUrl(SessionEngine.MUSE_URL);
    }

    private static String buildLabel(String title, String agentName, String email) {
        String name = agentName != null && !agentName.trim().isEmpty() ? agentName.trim() : null;
        String mail = email != null && !email.trim().isEmpty() ? email.trim() : null;
        if (name != null && mail != null) return "Login " + name + " · " + mail;
        if (name != null) return "Login " + name + " · isolated session";
        if (mail != null) return "Login · " + mail;
        return (title != null && !title.isEmpty() ? title : "Agent Session") + " · isolated session";
    }

    /** Isolated profile unavailable: do not load muse.ai, do not touch global cookies. */
    private void showUnsupported() {
        profileOk = false;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#f2f2f7"));
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        TextView msg = new TextView(this);
        msg.setText("This phone's WebView does not support isolated profiles. "
                + "Login cancelled so accounts do not get mixed up.");
        msg.setTextSize(16);
        msg.setTextColor(Color.parseColor("#1c1c1e"));
        msg.setGravity(Gravity.CENTER);
        Button back = new Button(this);
        back.setText("Back");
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

    /** Delete only this agent's profile session, then reload muse.ai to log in to another account. */
    private void logoutAndReload() {
        if (!profileOk || web == null) return;
        web.stopLoading();
        web.loadUrl("about:blank");
        captured = false;
        returning = false;
        pageLoaded = false;
        engine.deleteSession(agentId);
        // A new profile with the same name so the WebView stays isolated for this agent.
        profileOk = SessionEngine.attachProfile(web, agentId);
        if (!profileOk) {
            Toast.makeText(this,
                    "Isolated profile could not be re-attached. Login cancelled so accounts do not get mixed up.",
                    Toast.LENGTH_LONG).show();
            showUnsupported();
            return;
        }
        web.clearHistory();
        web.clearCache(true);
        Toast.makeText(this, "This agent's session has been deleted. Log in again with the target account.",
                Toast.LENGTH_SHORT).show();
        web.loadUrl(SessionEngine.MUSE_URL);
    }

    private void flushProfileCookies() {
        if (!profileOk || engine == null) return;
        CookieManager cm = engine.cookieManager(agentId);
        if (cm != null) cm.flush();
    }

    private void finishWithResult() {
        // Capture this profile's session cookie automatically before returning to the HTML.
        boolean present = profileOk && engine.captureSessionCookie(agentId);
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
        if (web != null && web.canGoBack()) web.goBack();
        else if (profileOk) finishWithResult();
        else super.onBackPressed();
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
