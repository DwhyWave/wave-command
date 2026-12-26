package com.wavecommand.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Google login via Firebase Auth + data sync to Firestore (REST, no heavy SDK).
 * Hard rule: Muse cookies, passwords, and session tokens NEVER enter Firestore.
 * Only app data is synced (missions, agents without secrets, settings),
 * after secret keys are stripped recursively. Muse sessions stay
 * Keystore-encrypted on the phone.
 * Active once assets/firebase-config.json is filled with the apiKey + projectId
 * + webClientId of the owner's project.
 */
final class FirebaseClient {
    interface Callback {
        void onResult(boolean ok, String message, String payload);
    }

    private final Context ctx;
    private final SecretStore secrets;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private String apiKey = "";
    private String projectId = "";
    private String webClientId = "";
    private String idToken;
    private String uid;

    FirebaseClient(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.secrets = new SecretStore(ctx);
        try (InputStream in = ctx.getAssets().open("firebase-config.json")) {
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            JSONObject cfg = new JSONObject(sb.toString());
            apiKey = cfg.optString("apiKey", "");
            projectId = cfg.optString("projectId", "");
            webClientId = cfg.optString("webClientId", "");
        } catch (Exception ignored) {
        }
        idToken = secrets.get("firebase_id_token");
        uid = secrets.get("firebase_uid");
    }

    /** Must be complete: without webClientId, Credential Manager cannot request a Google ID token. */
    boolean configured() {
        return !apiKey.isEmpty() && !projectId.isEmpty() && !webClientId.isEmpty();
    }

    /** OAuth web client id for GetGoogleIdOption.setServerClientId. */
    String webClientId() {
        return webClientId;
    }

    boolean signedIn() {
        return uid != null && !uid.isEmpty();
    }

    String statusJson() {
        return "{\"configured\":" + configured() + ",\"signedIn\":" + signedIn() + "}";
    }

    /** Exchange a Google ID token for a Firebase Auth session. */
    void signInWithGoogleIdToken(String googleIdToken, Callback cb) {
        if (!configured()) {
            cb.onResult(false, "Firebase is not configured yet: fill in apiKey, projectId, and webClientId in firebase-config.json.", null);
            return;
        }
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("postBody", "id_token=" + URLEncoder.encode(googleIdToken, "UTF-8")
                        + "&providerId=google.com");
                body.put("requestUri", "http://localhost");
                body.put("returnIdpCredential", true);
                body.put("returnSecureToken", true);
                JSONObject res = postJson("https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key="
                        + apiKey, body, null);
                idToken = res.optString("idToken");
                uid = res.optString("localId");
                secrets.put("firebase_id_token", idToken);
                secrets.put("firebase_uid", uid);
                String refresh = res.optString("refreshToken");
                if (!refresh.isEmpty()) secrets.put("firebase_refresh_token", refresh);
                cb.onResult(true, "Firebase Google login succeeded.", uid);
            } catch (Exception e) {
                cb.onResult(false, "Firebase Google login failed: " + e.getMessage(), null);
            }
        });
    }

    private boolean refreshIfNeeded() {
        if (idToken != null && !idToken.isEmpty()) return true;
        String refresh = secrets.get("firebase_refresh_token");
        if (refresh == null || !configured()) return false;
        try {
            String form = "grant_type=refresh_token&refresh_token="
                    + URLEncoder.encode(refresh, "UTF-8");
            JSONObject res = postForm("https://securetoken.googleapis.com/v1/token?key=" + apiKey, form);
            idToken = res.optString("id_token");
            uid = res.optString("user_id", uid);
            secrets.put("firebase_id_token", idToken);
            if (uid != null) secrets.put("firebase_uid", uid);
            return idToken != null && !idToken.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** Strip every secret key before any data leaves the phone. */
    static Object stripSecrets(Object node) throws Exception {
        if (node instanceof JSONObject) {
            JSONObject in = (JSONObject) node;
            JSONObject out = new JSONObject();
            Iterator<String> keys = in.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String low = k.toLowerCase();
                if (low.contains("cookie") || low.contains("password")
                        || low.contains("token") || low.contains("secret")) {
                    continue;
                }
                out.put(k, stripSecrets(in.get(k)));
            }
            return out;
        }
        if (node instanceof JSONArray) {
            JSONArray in = (JSONArray) node;
            JSONArray out = new JSONArray();
            for (int i = 0; i < in.length(); i++) out.put(stripSecrets(in.get(i)));
            return out;
        }
        return node;
    }

    /** Store ONLY YouTube data to Firestore users/{uid}/wave/youtube. No secrets. */
    void syncState(String stateJson, Callback cb) {
        if (!configured() || !signedIn()) {
            cb.onResult(false, "Firestore is not active yet: Firebase is not logged in/configured yet.", null);
            return;
        }
        io.execute(() -> {
            try {
                if (!refreshIfNeeded()) {
                    cb.onResult(false, "Firebase session expired; log in with Google again.", null);
                    return;
                }
                JSONObject clean = (JSONObject) stripSecrets(new JSONObject(stateJson));
                JSONObject fields = new JSONObject();
                fields.put("json", new JSONObject().put("stringValue", clean.toString()));
                fields.put("updatedAt", new JSONObject().put("timestampValue",
                        java.time.Instant.now().toString()));
                JSONObject doc = new JSONObject().put("fields", fields);
                String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                        + "/databases/(default)/documents/users/" + uid + "/wave/youtube"
                        + "?updateMask.fieldPaths=json&updateMask.fieldPaths=updatedAt";
                request("PATCH", url, doc.toString(), idToken);
                cb.onResult(true, "YouTube data synced to Firestore.", null);
            } catch (Exception e) {
                cb.onResult(false, "Firestore sync failed: " + e.getMessage(), null);
            }
        });
    }

    void loadState(Callback cb) {
        if (!configured() || !signedIn()) {
            cb.onResult(false, "Firestore is not active yet: Firebase is not logged in/configured yet.", null);
            return;
        }
        io.execute(() -> {
            try {
                if (!refreshIfNeeded()) {
                    cb.onResult(false, "Firebase session expired; log in with Google again.", null);
                    return;
                }
                String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                        + "/databases/(default)/documents/users/" + uid + "/wave/youtube";
                JSONObject doc = new JSONObject(request("GET", url, null, idToken));
                String json = doc.optJSONObject("fields") != null
                        && doc.optJSONObject("fields").optJSONObject("json") != null
                        ? doc.optJSONObject("fields").optJSONObject("json").optString("stringValue")
                        : "";
                cb.onResult(true, "Firestore YouTube data loaded.", json);
            } catch (Exception e) {
                cb.onResult(false, "Firestore load failed: " + e.getMessage(), null);
            }
        });
    }

    void signOut() {
        idToken = null;
        uid = null;
        secrets.remove("firebase_id_token");
        secrets.remove("firebase_uid");
        secrets.remove("firebase_refresh_token");
    }

    private JSONObject postJson(String url, JSONObject body, String bearer) throws Exception {
        return new JSONObject(request("POST", url, body.toString(), bearer));
    }

    private JSONObject postForm(String url, String form) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream os = c.getOutputStream()) {
            os.write(form.getBytes(StandardCharsets.UTF_8));
        }
        return new JSONObject(read(c));
    }

    private String request(String method, String url, String body, String bearer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        if (bearer != null && !bearer.isEmpty()) {
            c.setRequestProperty("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        String text = read(c);
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        return text;
    }

    private String read(HttpURLConnection c) throws Exception {
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }
}
