package com.wavecommand.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialException;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Wave Command versi Muse, dibangun dari nol.
 * UI utama persis command-center.html terbaru yang tertanam sebagai aset;
 * mesin sesi akun terisolasi ditulis sendiri (SessionEngine).
 */
public class MainActivity extends Activity {
    private static final int REQ_ACCOUNT = 91;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private SessionEngine engine;
    private FirebaseClient firebase;
    private RoomchatClient room;
    private final YouTubeClient youtube = new YouTubeClient();
    private final AutopilotClient autopilot = new AutopilotClient();
    private SecretStore secrets;
    private PlatformAuthClient platformAuth;
    /** Daftar id agen terakhir dari HTML (bridge syncSessions), untuk balas status sesi. */
    private final List<String> lastAgentIds = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean roomPollInFlight = false;
    private volatile String activeView = "dashboard";
    private boolean roomLoopsRunning = false;
    private boolean googleSignInInFlight = false;

    private static final String BRIDGE_JS =
            "(function(){if(window.__wcNative)return;window.__wcNative=1;"
            + "window.wcUsageStatus=function(id){try{return JSON.parse(WaveNative.usageStatus(id));}catch(e){return{source:'waiting-apk'};}};"
            + "if(typeof confirmDeleteSession==='function'&&!confirmDeleteSession.__wc){"
            + "var origDel=confirmDeleteSession;"
            + "confirmDeleteSession=function(){try{var ids=(typeof pendingDeleteSessionIds!=='undefined')"
            + "?pendingDeleteSessionIds.slice():[];"
            + "if(ids.length)WaveNative.deleteSessions(JSON.stringify(ids));}catch(e){}"
            + "return origDel.apply(this,arguments);};confirmDeleteSession.__wc=1;}"
            // Firestore HANYA sinkron YouTube: format, upload otomatis, jadwal,
            // evaluasi topik, channel/handle, dan konten terupload. Bukan mission/agen/rahasia.
            + "window.wcYouTubeSubset=function(){var c=(S.channels&&S.channels[0])||{};"
            + "return{youtube:{format:S.settings.youtubeFormat,autoUpload:S.settings.autoUpload,"
            + "uploadSchedule:S.settings.uploadSchedule,topicEvaluation:S.settings.topicEvaluation,"
            + "channel:{name:c.name,handle:c.handle,url:c.url},uploads:S.uploads||[]}};};"
            + "if(typeof save==='function'&&!save.__wc){var origSave=save;var wcSyncTimer=null;"
            + "save=function(){var r=origSave.apply(this,arguments);try{"
            + "var st=JSON.parse(WaveNative.firebaseStatus());"
            + "if(st.configured&&st.signedIn&&typeof S!=='undefined'){"
            + "clearTimeout(wcSyncTimer);wcSyncTimer=setTimeout(function(){"
            + "try{WaveNative.syncFirestore(JSON.stringify(window.wcYouTubeSubset()));}catch(e){}},1500);}}catch(e){}"
            + "return r;};save.__wc=1;}"
            // Tombol Login Google di Format YouTube -> Firebase Auth ala Voice Aura.
            + "function wcHookGoogleBtn(){document.querySelectorAll('button').forEach(function(b){"
            + "if(b.__wcGoogle)return;var t=(b.textContent||'').trim();"
            + "if(t.indexOf('Login Google')===0||t.indexOf('Google Sign-In')>=0){b.__wcGoogle=1;"
            + "try{var st=JSON.parse(WaveNative.firebaseStatus());"
            + "b.textContent=st.signedIn?'Google Terhubung · Sinkron YouTube':'Login Google';}catch(e){}"
            + "b.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();"
            + "try{WaveNative.googleSignInPrompt();}catch(e){}},true);}});}"
            + "wcHookGoogleBtn();new MutationObserver(wcHookGoogleBtn)"
            + ".observe(document.body,{childList:true,subtree:true});"
            // Daftarkan id agen ke native agar status sesi bisa dibalas kapan pun.
            + "try{if(typeof S!=='undefined'&&S.agents){"
            + "WaveNative.syncSessions(JSON.stringify(S.agents.map(function(a){return a.id;})));}}catch(e){}"
            + "})();";

    public class Bridge {
        @JavascriptInterface
        public void setActiveView(String view) {
            if (view != null) activeView = view;
        }

        @JavascriptInterface
        public boolean loginCookie(String agentId, String cookie) {
            if (!SessionEngine.validCookieFormat(cookie)) {
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this,
                            "Cookie tidak valid: tempel nilai hatch_sess utuh dari Chrome laptop.",
                            Toast.LENGTH_LONG).show();
                    cookieResultToHtml(agentId, 0);
                });
                return false;
            }
            // ProfileStore wajib UI thread; bridge JS berjalan di thread lain.
            final boolean[] okBox = {false};
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            runOnUiThread(() -> {
                try { okBox[0] = engine.loginWithCookie(agentId, cookie); }
                finally { latch.countDown(); }
            });
            try { latch.await(5, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { }
            boolean ok = okBox[0];
            runOnUiThread(() -> {
                if (!ok) {
                    Toast.makeText(MainActivity.this,
                            !SessionEngine.profilesSupported()
                                    ? "WebView HP ini tidak mendukung profil terisolasi. "
                                            + "Login dibatalkan agar akun tidak tercampur."
                                    : "Cookie ditolak, sesi tidak dibuat.",
                            Toast.LENGTH_LONG).show();
                    cookieResultToHtml(agentId, 0);
                    return;
                }
                synchronized (lastAgentIds) {
                    if (!lastAgentIds.contains(agentId)) lastAgentIds.add(agentId);
                }
                Toast.makeText(MainActivity.this,
                        "Mengecek cookie aktif atau tidak\u2026", Toast.LENGTH_LONG).show();
                probeSession(agentId);
            });
            return ok;
        }

        @JavascriptInterface
        public void syncProfile(String agentId) {
            runOnUiThread(() -> probeSession(agentId, true));
        }

        @JavascriptInterface
        public void exportCookie(String agentId, String agentName) {
            runOnUiThread(() -> {
                String cookie = engine.exportCookie(agentId);
                if (cookie == null) {
                    Toast.makeText(MainActivity.this,
                            "Belum ada sesi cookie untuk agen ini.", Toast.LENGTH_LONG).show();
                    return;
                }
                String safe = (agentName == null ? "agent" : agentName)
                        .replaceAll("[^A-Za-z0-9_-]", "_");
                String fileName = "WaveCommand-" + safe + "-cookie.txt";
                try {
                    android.content.ContentValues cv = new android.content.ContentValues();
                    cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName);
                    cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain");
                    cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH,
                            android.os.Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContentResolver().insert(
                            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) throw new Exception("no uri");
                    try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                        os.write(cookie.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    Toast.makeText(MainActivity.this,
                            "Cookie tersimpan di Download/" + fileName
                                    + ". File ini rahasia seperti password, jangan dibagikan.",
                            Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this,
                            "Ekspor cookie gagal: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void openAccount(String agentId) {
            runOnUiThread(() -> MainActivity.this.openAccount(agentId, "Sesi Agen", null));
        }

        @JavascriptInterface
        public void directLogin(String agentId) {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, AccountActivity.class);
                i.putExtra("agentId", agentId);
                i.putExtra("directLogin", true);
                startActivityForResult(i, REQ_ACCOUNT);
            });
        }

        @JavascriptInterface
        public void deleteSessions(String idsJson) {
            runOnUiThread(() -> {
                try {
                    JSONArray arr = new JSONArray(idsJson);
                    for (int i = 0; i < arr.length(); i++) {
                        engine.deleteSession(arr.optString(i));
                    }
                } catch (Exception ignored) {
                }
                syncSessionsToHtml();
            });
        }

        @JavascriptInterface
        public String usageStatus(String agentId) {
            return engine.usageStatusJson(agentId);
        }

        @JavascriptInterface
        public boolean hasSession(String agentId) {
            return engine.hasSession(agentId);
        }

        /**
         * HTML mendaftarkan daftar id agen; native simpan lalu langsung balas
         * window.wcSyncSessions({profilesSupported, agents:[{agentId,sessionPresent}]}).
         */
        @JavascriptInterface
        public void syncSessions(String idsJson) {
            List<String> ids = new ArrayList<>();
            try {
                JSONArray arr = new JSONArray(idsJson);
                for (int i = 0; i < arr.length(); i++) {
                    Object o = arr.opt(i);
                    String id = o instanceof JSONObject
                            ? ((JSONObject) o).optString("id", "")
                            : arr.optString(i, "");
                    if (!id.isEmpty()) ids.add(id);
                }
            } catch (Exception ignored) {
            }
            synchronized (lastAgentIds) {
                lastAgentIds.clear();
                lastAgentIds.addAll(ids);
            }
            runOnUiThread(() -> syncSessionsToHtml());
        }

        // Login Google Firebase Auth + Firestore. Cookie/password tidak masuk Firestore.
        @JavascriptInterface
        public String firebaseStatus() {
            return firebase.statusJson();
        }

        /** Tombol Login Google di sheet Format YouTube (ala Voice Aura). */
        @JavascriptInterface
        public void googleSignInPrompt() {
            runOnUiThread(() -> {
                if (!firebase.configured()) {
                    Toast.makeText(MainActivity.this,
                            "Login Google Firebase belum terkonfigurasi: isi apiKey, projectId, "
                                    + "dan webClientId di firebase-config.json. "
                                    + "Sinkron hanya data YouTube; cookie/password tidak masuk Firestore.",
                            Toast.LENGTH_LONG).show();
                } else if (firebase.signedIn()) {
                    Toast.makeText(MainActivity.this,
                            "Google sudah terhubung. Hanya data YouTube yang disinkron ke Firestore.",
                            Toast.LENGTH_SHORT).show();
                    loadFirestore();
                } else {
                    startGoogleSignIn();
                }
            });
        }

        @JavascriptInterface
        public void googleSignIn(String googleIdToken) {
            firebase.signInWithGoogleIdToken(googleIdToken, (ok, msg, payload) ->
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, msg,
                            Toast.LENGTH_LONG).show()));
        }

        @JavascriptInterface
        public void syncFirestore(String stateJson) {
            firebase.syncState(stateJson, (ok, msg, payload) -> {
                if (!ok) runOnUiThread(() -> Toast.makeText(MainActivity.this, msg,
                        Toast.LENGTH_SHORT).show());
            });
        }

        @JavascriptInterface
        public void loadFirestore() {
            MainActivity.this.loadFirestore();
        }

        @JavascriptInterface
        public void firebaseSignOut() {
            firebase.signOut();
            runOnUiThread(() -> refreshGoogleButton());
        }

        @JavascriptInterface
        public void youtubeSync(String handle) {
            youtube.fetch(handle, (ok, msg, payload) -> runOnUiThread(() -> {
                if (ok && payload != null) {
                    web.evaluateJavascript("window.wcYouTubeData&&window.wcYouTubeData("
                            + org.json.JSONObject.quote(payload) + ")", null);
                }
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }));
        }

        // ---- Autopilot (riset video outlier) ----
        // API key YouTube milik pengguna: disimpan terenkripsi Keystore,
        // dibaca hanya di native saat run, tidak pernah kembali ke JS.

        @JavascriptInterface
        public boolean autopilotSaveKey(String key) {
            if (key == null || key.trim().length() < 10) return false;
            secrets.put("youtube_api_key", key.trim());
            return secrets.has("youtube_api_key");
        }

        @JavascriptInterface
        public boolean autopilotHasKey() {
            return secrets != null && secrets.has("youtube_api_key");
        }

        @JavascriptInterface
        public void autopilotClearKey() {
            if (secrets != null) secrets.remove("youtube_api_key");
        }

        @JavascriptInterface
        public boolean autopilotBusy() {
            return autopilot.isBusy();
        }

        @JavascriptInterface
        public void autopilotRun(String configJson) {
            String key = secrets == null ? null : secrets.get("youtube_api_key");
            autopilot.run(key, configJson, new AutopilotClient.Listener() {
                @Override
                public void node(int step, String state, String count, String log) {
                    runOnUiThread(() -> {
                        if (web == null) return;
                        web.evaluateJavascript(
                                "window.wcAutopilotNode&&window.wcAutopilotNode("
                                        + step + "," + JSONObject.quote(state) + ","
                                        + JSONObject.quote(count == null ? "" : count) + ","
                                        + JSONObject.quote(log == null ? "" : log) + ");",
                                null);
                    });
                }

                @Override
                public void done(String resultJson) {
                    runOnUiThread(() -> {
                        if (web == null) return;
                        web.evaluateJavascript(
                                "window.wcAutopilotDone&&window.wcAutopilotDone("
                                        + JSONObject.quote(resultJson) + ");",
                                null);
                    });
                }

                @Override
                public void error(int step, String message) {
                    runOnUiThread(() -> {
                        if (web == null) return;
                        web.evaluateJavascript(
                                "window.wcAutopilotError&&window.wcAutopilotError("
                                        + step + "," + JSONObject.quote(message) + ");",
                                null);
                    });
                }
            });
        }

        @JavascriptInterface
        public String platformAuthStatus() { return platformAuth.statusJson(); }

        @JavascriptInterface
        public void platformLogin(String platform) {
            runOnUiThread(() -> {
                String err = platformAuth.startLogin(platform);
                if (err != null) Toast.makeText(MainActivity.this, err, Toast.LENGTH_LONG).show();
            });
        }

        @JavascriptInterface
        public void platformLogout(String platform) {
            platformAuth.logout(platform);
            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    "Keluar dari " + platform + ".", Toast.LENGTH_SHORT).show());
        }

        // ---- Roomchat (Supabase) ----

        @JavascriptInterface
        public String roomStatus() {
            return room.statusJson();
        }

        @JavascriptInterface
        public void roomConfigure(String url, String anon, String roomSlug) {
            room.configure(url, anon, roomSlug, (ok, msg, payload) ->
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, msg,
                            Toast.LENGTH_LONG).show()));
        }

        /**
         * Undang agen (async network). Bridge JS sinkron tidak bisa menunggu,
         * jadi return "menyiapkan…" dan hasil setup dikirim ke HTML lewat
         * window.wcRoomSetup(name, setupText) — atau wcRoomSetup(name, null, pesanError).
         */
        @JavascriptInterface
        public String roomInvite(String name) {
            room.invite(name, (ok, msg, payload) -> runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                if (web == null) return;
                String js = ok
                        ? "window.wcRoomSetup&&window.wcRoomSetup("
                                + JSONObject.quote(name) + "," + JSONObject.quote(payload) + ");"
                        : "window.wcRoomSetup&&window.wcRoomSetup("
                                + JSONObject.quote(name) + ",null," + JSONObject.quote(msg) + ");";
                web.evaluateJavascript(js, null);
            }));
            return "menyiapkan…";
        }

        /**
         * roomPost(json): {"text","clientId","replyTo","media":[...]} ke room
         * wave sendiri. Toast hanya bila gagal; sukses diam (poll yang
         * mengonfirmasi pesan + presence agen mendengarkan).
         */
        @JavascriptInterface
        public void roomPost(String json) {
            String text = "";
            String clientId = null;
            long replyTo = 0;
            String mediaJson = null;
            try {
                JSONObject o = new JSONObject(json);
                text = o.optString("text", o.optString("body", ""));
                clientId = o.optString("clientId", o.optString("client_id", ""));
                replyTo = o.optLong("replyTo", o.optLong("reply_to", 0));
                JSONArray media = o.optJSONArray("media");
                if (media != null && media.length() > 0) mediaJson = media.toString();
            } catch (Exception ignored) {
                text = json == null ? "" : json;
            }
            if (clientId == null || clientId.isEmpty()) {
                clientId = "wc-" + System.currentTimeMillis();
            }
            room.post(text, clientId, replyTo, mediaJson, (ok, msg, payload) -> {
                if (!ok) runOnUiThread(() -> Toast.makeText(MainActivity.this, msg,
                        Toast.LENGTH_LONG).show());
            });
        }
    }

    private void cookieResultToHtml(String agentId, int code) {
        if (web == null) return;
        web.evaluateJavascript("window.wcCookieResult&&window.wcCookieResult("
                + JSONObject.quote(agentId) + "," + code + ");", null);
    }

    /** Verifikasi sesi dari halaman muse.ai di profil agen: form login = ditolak,
     *  kotak chat = terhubung. Belum terbukti = belum masuk. */
    private boolean probeBusy = false;
    private final java.util.ArrayDeque<String> probeQueue = new java.util.ArrayDeque<>();

    private void probeSession(String agentId) { probeSession(agentId, false); }
    private boolean probeSilent = false;
    private final java.util.HashSet<String> probeSilentIds = new java.util.HashSet<>();
    private void probeSession(String agentId, boolean silent) {
        if (silent) probeSilentIds.add(agentId);
        if (probeBusy) { if (!probeQueue.contains(agentId)) probeQueue.add(agentId); return; }
        probeBusy = true;
        probeSilent = silent;
        probeSessionNow(agentId);
    }

    private void probeDone() {
        probeBusy = false;
        String next = probeQueue.poll();
        if (next != null) handler.postDelayed(() -> probeSession(next, probeSilentIds.remove(next)), 600);
    }

    private void probeSessionNow(String agentId) {
        final android.webkit.WebView probe = new android.webkit.WebView(this);
        if (!SessionEngine.attachProfile(probe, agentId)) {
            probe.destroy();
            cookieResultToHtml(agentId, -1);
            probeDone();
            return;
        }
        probe.getSettings().setJavaScriptEnabled(true);
        probe.getSettings().setDomStorageEnabled(true);
        final boolean[] done = {false};
        final int[] tries = {0};
        final Runnable[] check = new Runnable[1];
        check[0] = () -> {
            if (done[0]) return;
            String js = "(function(){try{"
                    + "var email=!!document.querySelector('input[type=\"email\"],input[autocomplete=\"username\"],input[placeholder*=\"email\" i],input[placeholder*=\"mobile\" i]');"
                    + "var pw=!!document.querySelector('input[type=\"password\"]');"
                    + "var composer=!!document.querySelector('textarea,[contenteditable=\"true\"]');"
                    + "var signin=false;var els=document.querySelectorAll('button,a,[role=\"button\"]');"
                    + "for(var i=0;i<els.length&&i<200;i++){var tx=(els[i].innerText||els[i].textContent||'').trim().toLowerCase();"
                    + "if(tx==='sign in'||tx==='log in'||tx==='login'||tx==='masuk'||tx.indexOf('continue with')===0){signin=true;break;}}"
                    + "return [email?1:0,pw?1:0,signin?1:0,composer?1:0].join(',');"
                    + "}catch(e){return '';}})()";
            probe.evaluateJavascript(js, raw -> {
                if (done[0]) return;
                String v = raw == null ? "" : raw.replace("\"", "");
                String[] parts = v.split(",");
                if (parts.length == 4) {
                    boolean loginForm = "1".equals(parts[1])
                            || ("1".equals(parts[0]) && "1".equals(parts[2]));
                    boolean composer = "1".equals(parts[3]);
                    if (loginForm || composer) {
                        done[0] = true;
                        if (composer && !loginForm) {
                            engine.markVerified(agentId);
                            engine.captureSessionCookie(agentId);
                            if (!probeSilent) {
                                Toast.makeText(this, "Cookie aktif. Sesi agen terhubung.",
                                        Toast.LENGTH_LONG).show();
                                cookieResultToHtml(agentId, 1);
                            }
                            extractProfile(probe, agentId);
                        } else {
                            engine.deleteSession(agentId);
                            Toast.makeText(this,
                                    "Cookie tidak aktif atau salah. Ambil cookie baru dari Chrome laptop, lalu masukkan lagi.",
                                    Toast.LENGTH_LONG).show();
                            cookieResultToHtml(agentId, 0);
                        }
                        syncSessionsToHtml();
                        handler.postDelayed(() -> { probe.destroy(); probeDone(); }, 800);
                        return;
                    }
                }
                if (++tries[0] >= 8) {
                    done[0] = true;
                    Toast.makeText(this,
                            "Cookie belum bisa diverifikasi. Periksa internet, lalu coba lagi.",
                            Toast.LENGTH_LONG).show();
                    cookieResultToHtml(agentId, -1);
                    syncSessionsToHtml();
                    probe.destroy(); probeDone();
                } else {
                    handler.postDelayed(check[0], 1500);
                }
            });
        };
        probe.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public void onPageFinished(android.webkit.WebView view, String url) {
                handler.postDelayed(check[0], 1200);
            }
            @Override public void onReceivedError(android.webkit.WebView view,
                    android.webkit.WebResourceRequest req,
                    android.webkit.WebResourceError err) {
                if (req.isForMainFrame() && !done[0]) {
                    done[0] = true;
                    cookieResultToHtml(agentId, -1);
                    probe.destroy(); probeDone();
                }
            }
        });
        handler.postDelayed(() -> {
            if (!done[0]) { done[0] = true; cookieResultToHtml(agentId, -1); probe.destroy(); probeDone(); }
        }, 25000);
        probe.loadUrl(SessionEngine.MUSE_URL);
    }

    private void extractProfile(android.webkit.WebView probe, String agentId) {
        String js = "(function(){try{var best='';var name='';var imgs=document.querySelectorAll('img');"
                + "for(var i=0;i<imgs.length;i++){var im=imgs[i];var src=im.currentSrc||im.src||'';"
                + "if(!src||src.indexOf('http')!==0)continue;var r=im.getBoundingClientRect();"
                + "var alt=(im.alt||'').trim();"
                + "if(r.width>=20&&r.width<=96&&Math.abs(r.width-r.height)<8){best=src;if(alt)name=alt;break;}}"
                + "if(!name){var el=document.querySelector('[aria-label*=\"profile\" i],[aria-label*=\"account\" i]');"
                + "if(el)name=(el.getAttribute('aria-label')||'').trim();}"
                + "return JSON.stringify({name:name,photo:best});}catch(e){return '';}})()";
        probe.evaluateJavascript(js, raw -> {
            try {
                String v = raw == null ? "" : new org.json.JSONTokener(raw).nextValue().toString();
                JSONObject o = new JSONObject(v);
                String name = o.optString("name", "");
                String photo = o.optString("photo", "");
                if (!photo.isEmpty() || !name.isEmpty()) {
                    web.evaluateJavascript("window.wcAgentProfile&&window.wcAgentProfile("
                            + JSONObject.quote(agentId) + "," + JSONObject.quote(name) + ","
                            + JSONObject.quote(photo) + ");", null);
                }
            } catch (Exception ignored) { }
        });
    }

    private void openAccount(String agentId, String title, String agentName) {
        Intent i = new Intent(this, AccountActivity.class);
        i.putExtra("agentId", agentId);
        i.putExtra("title", title);
        if (agentName != null) i.putExtra("agentName", agentName);
        startActivityForResult(i, REQ_ACCOUNT);
    }

    /** Balas status sesi semua agen terdaftar ke HTML. Panggil dari UI thread. */
    private void syncSessionsToHtml() {
        if (web == null) return;
        try {
            JSONArray agents = new JSONArray();
            synchronized (lastAgentIds) {
                for (String id : lastAgentIds) {
                    // Auto-ambil cookie dari profil terisolasi agen ini
                    // (tersimpan terenkripsi Keystore) sebelum lapor status.
                    agents.put(new JSONObject()
                            .put("agentId", id)
                            .put("sessionPresent", engine.captureSessionCookie(id) && engine.isVerified(id)));
                }
            }
            JSONObject payload = new JSONObject()
                    .put("profilesSupported", SessionEngine.profilesSupported())
                    .put("agents", agents);
            web.evaluateJavascript(
                    "window.wcSyncSessions&&window.wcSyncSessions(" + payload + ");", null);
        } catch (Exception ignored) {
        }
    }

    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    private void toastGoogle(String msg) {
        if (alive()) Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    /** Credential Manager: pilih akun Google -> ID token -> Firebase Auth. */
    private void startGoogleSignIn() {
        if (googleSignInInFlight) return;
        googleSignInInFlight = true;
        try {
            int gms = GoogleApiAvailability.getInstance()
                    .isGooglePlayServicesAvailable(this);
            if (gms != ConnectionResult.SUCCESS) {
                googleSignInInFlight = false;
                toastGoogle("Login Google gagal: Google Play Services "
                        + "tidak tersedia / perlu diperbarui (kode " + gms + ").");
                return;
            }
            GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                    .setServerClientId(firebase.webClientId())
                    .setFilterByAuthorizedAccounts(false)
                    .setAutoSelectEnabled(false)
                    .build();
            GetCredentialRequest request = new GetCredentialRequest.Builder()
                    .addCredentialOption(option)
                    .build();
            CredentialManager.create(this).getCredentialAsync(
                    this, request, null, r -> runOnUiThread(r),
                    new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                        @Override
                        public void onResult(GetCredentialResponse response) {
                            googleSignInInFlight = false;
                            try {
                                handleGoogleCredential(response);
                            } catch (Throwable t) {
                                toastGoogle("Login Google gagal: "
                                        + t.getClass().getSimpleName()
                                        + (t.getMessage() != null
                                                ? ": " + t.getMessage() : ""));
                            }
                        }

                        @Override
                        public void onError(GetCredentialException e) {
                            googleSignInInFlight = false;
                            try {
                                String type = e.getType() == null ? "" : e.getType();
                                CharSequence detail = e.getErrorMessage();
                                String msg = type.contains("CANCELED")
                                        || type.contains("CANCELLED")
                                        ? "Login Google dibatalkan."
                                        : "Login Google gagal"
                                                + (detail != null && detail.length() > 0
                                                        ? ": " + detail
                                                        : " (" + type + ")");
                                toastGoogle(msg);
                            } catch (Throwable t) {
                                toastGoogle("Login Google gagal: "
                                        + t.getClass().getSimpleName());
                            }
                        }
                    });
        } catch (Throwable t) {
            // NoSuchMethodError/NoClassDefFoundError adalah Error, bukan
            // Exception: harus tertangkap di sini agar tidak crash.
            googleSignInInFlight = false;
            toastGoogle("Login Google gagal: " + t.getClass().getSimpleName()
                    + (t.getMessage() != null ? ": " + t.getMessage() : ""));
        }
    }

    private void handleGoogleCredential(GetCredentialResponse response) {
        if (!alive() || response == null) return;
        Credential credential = response.getCredential();
        if (credential instanceof CustomCredential
                && GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                        .equals(credential.getType())) {
            try {
                String idToken = GoogleIdTokenCredential
                        .createFrom(credential.getData()).getIdToken();
                firebase.signInWithGoogleIdToken(idToken, (ok, msg, payload) ->
                        runOnUiThread(() -> {
                            if (!alive()) return;
                            toastGoogle(msg);
                            refreshGoogleButton();
                            if (ok) loadFirestore();
                        }));
                return;
            } catch (Throwable t) {
                toastGoogle("Login Google gagal: token Google tidak terbaca ("
                        + t.getClass().getSimpleName() + ")");
                return;
            }
        }
        toastGoogle("Login Google gagal: tipe credential tidak dikenal ("
                + (credential == null ? "null" : credential.getType()) + ")");
    }

    /** Samakan teks tombol Login Google dengan status Firebase sekarang. */
    private void refreshGoogleButton() {
        if (web == null || !alive()) return;
        String text = firebase.signedIn()
                ? "Google Terhubung · Sinkron YouTube" : "Login Google";
        web.evaluateJavascript(
                "document.querySelectorAll('button').forEach(function(b){"
                        + "var t=(b.textContent||'').trim();"
                        + "if(t.indexOf('Login Google')===0||t.indexOf('Google Terhubung')===0"
                        + "||t.indexOf('Google Sign-In')>=0)b.textContent="
                        + JSONObject.quote(text) + ";});", null);
    }

    private void loadFirestore() {
        firebase.loadState((ok, msg, payload) -> runOnUiThread(() -> {
            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            if (ok && payload != null && !payload.isEmpty() && web != null) {
                // Terapkan HANYA data YouTube dari Firestore, bukan seluruh state.
                String js = "try{var d=JSON.parse("
                        + JSONObject.quote(payload)
                        + ");var y=d&&d.youtube;if(y&&typeof S!=='undefined'){"
                        + "if(y.format)S.settings.youtubeFormat=y.format;"
                        + "if(y.autoUpload!==undefined)S.settings.autoUpload=y.autoUpload;"
                        + "if(y.uploadSchedule)S.settings.uploadSchedule=y.uploadSchedule;"
                        + "if(y.topicEvaluation)S.settings.topicEvaluation=y.topicEvaluation;"
                        + "if(y.channel&&S.channels&&S.channels[0]){"
                        + "if(y.channel.handle)S.channels[0].handle=y.channel.handle;"
                        + "if(y.channel.url)S.channels[0].url=y.channel.url;"
                        + "if(y.channel.name)S.channels[0].name=y.channel.name;}"
                        + "if(y.uploads)S.uploads=y.uploads;"
                        + "if(typeof save==='function')save();"
                        + "if(typeof render==='function')render();}}catch(e){}";
                web.evaluateJavascript(js, null);
            }
        }));
    }

    // ---- Polling roomchat: pesan tiap 4 detik, heartbeat tiap 30 detik ----

    private final Runnable roomPollLoop = new Runnable() {
        @Override
        public void run() {
            if (room != null && room.configured() && room.hasOwner() && !roomPollInFlight) {
                roomPollInFlight = true;
                room.poll((ok, msg, payload) -> runOnUiThread(() -> {
                    roomPollInFlight = false;
                    if (!ok || payload == null || web == null) return;
                    try {
                        JSONObject data = new JSONObject(payload);
                        JSONArray messages = data.optJSONArray("messages");
                        JSONArray members = data.optJSONArray("members");
                        boolean hasMessages = messages != null && messages.length() > 0;
                        boolean hasMembers = members != null && members.length() > 0;
                        if (!hasMessages && !hasMembers) return;
                    } catch (Exception e) {
                        return;
                    }
                    web.evaluateJavascript(
                            "window.wcRoomIncoming&&window.wcRoomIncoming(" + payload + ");",
                            null);
                }));
            }
            handler.postDelayed(this, "discussion".equals(activeView) ? 4000 : 20000);
        }
    };

    private final Runnable roomHeartbeatLoop = new Runnable() {
        @Override
        public void run() {
            if (room != null) room.heartbeat(null);
            handler.postDelayed(this, 30000);
        }
    };

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOAuthIntent(intent);
    }

    private void handleOAuthIntent(Intent intent) {
        if (intent == null || intent.getData() == null || platformAuth == null) return;
        Uri uri = intent.getData();
        if (!"wavecommand".equals(uri.getScheme()) || !"oauth".equals(uri.getHost())) return;
        platformAuth.handleRedirect(uri, (ok, msg) -> runOnUiThread(() ->
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show()));
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        engine = new SessionEngine(this);
        secrets = new SecretStore(this);
        firebase = new FirebaseClient(this);
        platformAuth = new PlatformAuthClient(this);
        handleOAuthIntent(getIntent());
        room = new RoomchatClient(this);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // Tanpa CookieManager global di mana pun: UI utama file aset lokal,
        // sesi akun agen hanya di profil terisolasi (SessionEngine fail-closed).
        web.addJavascriptInterface(new Bridge(), "WaveNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String url = req.getUrl().toString();
                if (url.startsWith("file:///android_asset/")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(BRIDGE_JS, null);
                syncSessionsToHtml();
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
                startActivityForResult(Intent.createChooser(i, "Pilih file"), 88);
                return true;
            }
        });
        setContentView(web);
        if (saved != null) web.restoreState(saved);
        else web.loadUrl("file:///android_asset/command-center.html");
        startRoomLoops();
        // Config Supabase tertanam: buat room + owner Leader otomatis bila
        // belum ada, supaya Undang agen/posting langsung bisa tanpa isi sheet.
        room.ensureOwner();
        if (room.configured() && room.hasOwner()) room.heartbeat(null);
    }

    private void startRoomLoops() {
        if (roomLoopsRunning) return;
        roomLoopsRunning = true;
        handler.postDelayed(roomPollLoop, 4000);
        handler.postDelayed(roomHeartbeatLoop, 30000);
    }

    private void stopRoomLoops() {
        roomLoopsRunning = false;
        handler.removeCallbacks(roomPollLoop);
        handler.removeCallbacks(roomHeartbeatLoop);
    }

    @Override
    protected void onPause() {
        stopRoomLoops();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        startRoomLoops();
        syncSessionsToHtml();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ACCOUNT) {
            if (resultCode == RESULT_OK && data != null
                    && data.getBooleanExtra("sessionPresent", false)) {
                Toast.makeText(this, "Sesi agen terdeteksi dan tersimpan terisolasi.",
                        Toast.LENGTH_SHORT).show();
            }
            syncSessionsToHtml();
            return;
        }
        if (requestCode == 88 && fileCallback != null) {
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
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(roomPollLoop);
        handler.removeCallbacks(roomHeartbeatLoop);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
