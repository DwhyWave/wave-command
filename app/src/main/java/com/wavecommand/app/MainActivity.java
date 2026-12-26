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
 * Wave Command, Muse version, built from scratch.
 * The main UI is exactly the latest command-center.html embedded as an asset;
 * the isolated-account session engine is written in-house (SessionEngine).
 */
public class MainActivity extends Activity {
    private static final int REQ_ACCOUNT = 91;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private SessionEngine engine;
    private FirebaseClient firebase;
    private RoomchatClient room;
    /** Latest agent id list from the HTML (syncSessions bridge), to reply with session status. */
    private final List<String> lastAgentIds = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean roomPollInFlight = false;
    private volatile String activeView = "dashboard";
    private boolean roomLoopsRunning = false;
    private boolean googleSignInInFlight = false;

    private static final String BRIDGE_JS =
            "(function(){if(window.__wcNative)return;window.__wcNative=1;"
            + "window.wcUsageStatus=function(id){try{return JSON.parse(WaveNative.usageStatus(id));}catch(e){return{source:'waiting-apk'};}};"
            + "var f=document.getElementById('leader-cookie-form');"
            + "if(f){f.addEventListener('submit',function(){try{"
            + "var m=document.querySelector('[data-login-method][aria-pressed=\"true\"]');"
            + "var method=m?m.dataset.loginMethod:'cookie';"
            + "if(method==='email'){var em=document.getElementById('leader-email');"
            + "if(em&&em.value.trim())WaveNative.openEmailLogin('agt_muse_utama',em.value.trim(),'Leader');}"
            + "else{var box=document.getElementById('leader-cookie');"
            + "if(box&&box.value.trim())WaveNative.loginCookie('agt_muse_utama',box.value.trim());}"
            + "}catch(e){}},true);}"
            // The new HTML cookieImport returns the agent id (string) if valid, null on failure.
            // Native login is opened ONLY for that id and only if the id really is in S.agents;
            // validation failure = no browser, no session for the wrong last agent.
            + "if(typeof cookieImport==='function'&&!cookieImport.__wc){var origImport=cookieImport;"
            + "cookieImport=function(){var v=document.getElementById('ckVal');var em=document.getElementById('ckEmail');"
            + "var mb=document.querySelector('[data-agent-method][aria-pressed=\"true\"]');"
            + "var method=mb?mb.dataset.agentMethod:'cookie';"
            + "var cookie=v?v.value.trim():'';var email=em?em.value.trim():'';"
            + "var r=origImport.apply(this,arguments);try{"
            + "if(typeof r==='string'&&r){"
            + "var agents=(typeof S!=='undefined'&&S.agents)?S.agents:[];"
            + "var ag=null;for(var i=0;i<agents.length;i++){if(agents[i]&&agents[i].id===r){ag=agents[i];break;}}"
            + "if(ag){var nm=ag.name||ag.accountName||'';"
            + "if(method==='email'&&email)WaveNative.openEmailLogin(r,email,nm);"
            + "else if(cookie)WaveNative.loginCookie(r,cookie);}}"
            + "}catch(e){}return r;};"
            + "cookieImport.__wc=1;}"
            + "if(typeof confirmDeleteSession==='function'&&!confirmDeleteSession.__wc){"
            + "var origDel=confirmDeleteSession;"
            + "confirmDeleteSession=function(){try{var ids=(typeof pendingDeleteSessionIds!=='undefined')"
            + "?pendingDeleteSessionIds.slice():[];"
            + "if(ids.length)WaveNative.deleteSessions(JSON.stringify(ids));}catch(e){}"
            + "return origDel.apply(this,arguments);};confirmDeleteSession.__wc=1;}"
            // Firestore syncs ONLY YouTube: format, auto-upload, schedule,
            // topic evaluation, channel/handle, and uploaded content. Not missions/agents/secrets.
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
            // Google login button in YouTube Format -> Voice Aura-style Firebase Auth.
            // The HTML UI is bilingual (ID/EN): match both old labels and set the
            // label in the page's current language (documentElement.lang, set by
            // the HTML language switch; fall back to the button's own language).
            + "function wcGoogleLabel(b,signedIn){var t=(b.textContent||'').trim();"
            + "var pl=document.documentElement.lang;"
            + "var en=pl?pl==='en':(t.indexOf('Google Sign-In')>=0||t.indexOf('Google Connected')===0);"
            + "return signedIn?(en?'Google Connected · YouTube Sync':'Google Terhubung · Sinkron YouTube')"
            + ":(en?'Google Sign-In':'Login Google');}"
            + "function wcIsGoogleBtn(t){return t.indexOf('Login Google')===0"
            + "||t.indexOf('Google Terhubung')===0||t.indexOf('Google Connected')===0"
            + "||t.indexOf('Google Sign-In')>=0;}"
            + "function wcHookGoogleBtn(){document.querySelectorAll('button').forEach(function(b){"
            + "var t=(b.textContent||'').trim();"
            + "if(b.__wcGoogle){if(wcIsGoogleBtn(t)){var nl=wcGoogleLabel(b,"
            + "t.indexOf('Google Terhubung')===0||t.indexOf('Google Connected')===0);"
            + "if(nl!==t)b.textContent=nl;}return;}"
            + "if(wcIsGoogleBtn(t)){b.__wcGoogle=1;"
            + "try{var st=JSON.parse(WaveNative.firebaseStatus());"
            + "b.textContent=wcGoogleLabel(b,st.signedIn);}catch(e){}"
            + "b.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();"
            + "try{WaveNative.googleSignInPrompt();}catch(e){}},true);}});}"
            + "wcHookGoogleBtn();new MutationObserver(wcHookGoogleBtn)"
            + ".observe(document.body,{childList:true,subtree:true});"
            // Register agent ids with native so session status can be answered any time.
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
            boolean ok = engine.loginWithCookie(agentId, cookie);
            runOnUiThread(() -> {
                if (ok) {
                    synchronized (lastAgentIds) {
                        if (!lastAgentIds.contains(agentId)) lastAgentIds.add(agentId);
                    }
                    syncSessionsToHtml();
                }
                Toast.makeText(MainActivity.this,
                        ok ? "Agent session stored in isolation on this phone."
                                : (!SessionEngine.profilesSupported()
                                        ? "This phone's WebView does not support isolated profiles. "
                                                + "Login cancelled so accounts do not get mixed up."
                                        : "Cookie is empty; no session created."),
                        Toast.LENGTH_LONG).show();
            });
            return ok;
        }

        @JavascriptInterface
        public void openEmailLogin(String agentId, String email, String name) {
            // The password is never received/stored by the app: login happens on
            // the muse.ai page in this agent's isolated profile (including code
            // & forgot password).
            runOnUiThread(() -> MainActivity.this.openAccount(agentId, "Login Agent", email, name));
        }

        @JavascriptInterface
        public void openAccount(String agentId) {
            runOnUiThread(() -> MainActivity.this.openAccount(agentId, "Agent Session", null, null));
        }

        @JavascriptInterface
        public void deleteSessions(String idsJson) {
            try {
                JSONArray arr = new JSONArray(idsJson);
                for (int i = 0; i < arr.length(); i++) {
                    engine.deleteSession(arr.optString(i));
                }
            } catch (Exception ignored) {
            }
            runOnUiThread(() -> syncSessionsToHtml());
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
         * The HTML registers its agent id list; native stores it and immediately
         * replies via window.wcSyncSessions({profilesSupported, agents:[{agentId,sessionPresent}]}).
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

        // Firebase Auth Google login + Firestore. Cookies/passwords never enter Firestore.
        @JavascriptInterface
        public String firebaseStatus() {
            return firebase.statusJson();
        }

        /** Google login button in the YouTube Format sheet (Voice Aura style). */
        @JavascriptInterface
        public void googleSignInPrompt() {
            runOnUiThread(() -> {
                if (!firebase.configured()) {
                    Toast.makeText(MainActivity.this,
                            "Firebase Google login is not configured yet: fill in apiKey, projectId, "
                                    + "and webClientId in firebase-config.json. "
                                    + "Only YouTube data is synced; cookies/passwords never enter Firestore.",
                            Toast.LENGTH_LONG).show();
                } else if (firebase.signedIn()) {
                    Toast.makeText(MainActivity.this,
                            "Google is already connected. Only YouTube data is synced to Firestore.",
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
         * Invite an agent (async network). The synchronous JS bridge cannot wait,
         * so it returns "preparing…" and the setup result is sent to the HTML via
         * window.wcRoomSetup(name, setupText) — or wcRoomSetup(name, null, errorMessage).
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
            return "preparing…";
        }

        /**
         * roomPost(json): {"text","clientId","replyTo","media":[...]} to our own
         * wave room. Toast only on failure; success is silent (the poll confirms
         * the message + listening-agent presence).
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

    private void openAccount(String agentId, String title, String email, String agentName) {
        Intent i = new Intent(this, AccountActivity.class);
        i.putExtra("agentId", agentId);
        i.putExtra("title", title);
        if (email != null) i.putExtra("email", email);
        if (agentName != null) i.putExtra("agentName", agentName);
        startActivityForResult(i, REQ_ACCOUNT);
    }

    /** Reply to the HTML with the session status of all registered agents. Call from the UI thread. */
    private void syncSessionsToHtml() {
        if (web == null) return;
        try {
            JSONArray agents = new JSONArray();
            synchronized (lastAgentIds) {
                for (String id : lastAgentIds) {
                    // Auto-capture the cookie from this agent's isolated profile
                    // (stored Keystore-encrypted) before reporting status.
                    agents.put(new JSONObject()
                            .put("agentId", id)
                            .put("sessionPresent", engine.captureSessionCookie(id)));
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

    /** Credential Manager: pick a Google account -> ID token -> Firebase Auth. */
    private void startGoogleSignIn() {
        if (googleSignInInFlight) return;
        googleSignInInFlight = true;
        try {
            int gms = GoogleApiAvailability.getInstance()
                    .isGooglePlayServicesAvailable(this);
            if (gms != ConnectionResult.SUCCESS) {
                googleSignInInFlight = false;
                toastGoogle("Google login failed: Google Play Services "
                        + "is unavailable / needs an update (code " + gms + ").");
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
                                toastGoogle("Google login failed: "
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
                                        ? "Google login cancelled."
                                        : "Google login failed"
                                                + (detail != null && detail.length() > 0
                                                        ? ": " + detail
                                                        : " (" + type + ")");
                                toastGoogle(msg);
                            } catch (Throwable t) {
                                toastGoogle("Google login failed: "
                                        + t.getClass().getSimpleName());
                            }
                        }
                    });
        } catch (Throwable t) {
            // NoSuchMethodError/NoClassDefFoundError are Errors, not
            // Exceptions: they must be caught here or the app crashes
            // before the account picker appears.
            googleSignInInFlight = false;
            toastGoogle("Google login failed: " + t.getClass().getSimpleName()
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
                toastGoogle("Google login failed: Google token could not be read ("
                        + t.getClass().getSimpleName() + ")");
                return;
            }
        }
        toastGoogle("Google login failed: unknown credential type ("
                + (credential == null ? "null" : credential.getType()) + ")");
    }

    /**
     * Match the Google login button text to the current Firebase status.
     * The HTML UI is bilingual (ID/EN), so the injected JS detects the page
     * language (documentElement.lang, falling back to the button's own label),
     * matches both old labels, and sets the label in that language:
     * "Google Connected · YouTube Sync" / "Google Sign-In" in English, and the
     * corresponding Indonesian connected / sign-in labels in Indonesian mode.
     */
    private void refreshGoogleButton() {
        if (web == null || !alive()) return;
        boolean signedIn = firebase.signedIn();
        web.evaluateJavascript(
                "document.querySelectorAll('button').forEach(function(b){"
                        + "var t=(b.textContent||'').trim();"
                        + "if(t.indexOf('Login Google')===0||t.indexOf('Google Terhubung')===0"
                        + "||t.indexOf('Google Connected')===0||t.indexOf('Google Sign-In')>=0){"
                        + "var pl=document.documentElement.lang;"
                        + "var en=pl?pl==='en':(t.indexOf('Google Sign-In')>=0"
                        + "||t.indexOf('Google Connected')===0);"
                        + "b.textContent=" + signedIn
                        + "?(en?'Google Connected · YouTube Sync'"
                        + ":'Google Terhubung · Sinkron YouTube')"
                        + ":(en?'Google Sign-In':'Login Google');}});", null);
    }

    private void loadFirestore() {
        firebase.loadState((ok, msg, payload) -> runOnUiThread(() -> {
            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            if (ok && payload != null && !payload.isEmpty() && web != null) {
                // Apply ONLY the YouTube data from Firestore, not the whole state.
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

    // ---- Roomchat polling: messages every 4 seconds, heartbeat every 30 seconds ----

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
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        engine = new SessionEngine(this);
        firebase = new FirebaseClient(this);
        room = new RoomchatClient(this);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // No global CookieManager anywhere: the main UI is a local asset file,
        // agent account sessions live only in isolated profiles (SessionEngine fail-closed).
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
                startActivityForResult(Intent.createChooser(i, "Choose file"), 88);
                return true;
            }
        });
        setContentView(web);
        if (saved != null) web.restoreState(saved);
        else web.loadUrl("file:///android_asset/command-center.html");
        startRoomLoops();
        // Embedded Supabase config: create the room + Leader owner automatically
        // if missing, so inviting agents/posting works right away without filling the sheet.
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
                Toast.makeText(this, "Agent session detected and stored in isolation.",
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
