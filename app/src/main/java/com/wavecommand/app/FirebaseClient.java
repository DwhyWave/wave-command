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
 * Login Google via Firebase Auth + sinkron data ke Firestore (REST, tanpa SDK berat).
 * Aturan keras: cookie, password, dan token sesi Muse TIDAK PERNAH masuk Firestore.
 * Yang disinkron hanya data aplikasi (mission, agen tanpa rahasia, pengaturan),
 * setelah kunci rahasia dibuang rekursif. Sesi Muse tetap terenkripsi Keystore di HP.
 * Aktif setelah assets/firebase-config.json diisi apiKey + projectId + webClientId proyek Aldi.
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

    /** Wajib lengkap: tanpa webClientId, Credential Manager tidak bisa minta ID token Google. */
    boolean configured() {
        return !apiKey.isEmpty() && !projectId.isEmpty() && !webClientId.isEmpty();
    }

    /** OAuth web client id untuk GetGoogleIdOption.setServerClientId. */
    String webClientId() {
        return webClientId;
    }

    boolean signedIn() {
        return uid != null && !uid.isEmpty();
    }

    String statusJson() {
        return "{\"configured\":" + configured() + ",\"signedIn\":" + signedIn() + "}";
    }

    /** Tukar Google ID token menjadi sesi Firebase Auth. */
    void signInWithGoogleIdToken(String googleIdToken, Callback cb) {
        if (!configured()) {
            cb.onResult(false, "Firebase belum dikonfigurasi: isi apiKey, projectId, dan webClientId di firebase-config.json.", null);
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
                cb.onResult(true, "Login Google Firebase berhasil.", uid);
            } catch (Exception e) {
                cb.onResult(false, "Login Google Firebase gagal: " + e.getMessage(), null);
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

    /** Buang semua kunci rahasia sebelum data apa pun meninggalkan HP. */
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

    /** Simpan HANYA data YouTube ke Firestore users/{uid}/wave/youtube. Tanpa rahasia. */
    void syncState(String stateJson, Callback cb) {
        if (!configured() || !signedIn()) {
            cb.onResult(false, "Firestore belum aktif: Firebase belum login/terkonfigurasi.", null);
            return;
        }
        io.execute(() -> {
            try {
                if (!refreshIfNeeded()) {
                    cb.onResult(false, "Sesi Firebase kedaluwarsa, login Google lagi.", null);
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
                cb.onResult(true, "Data YouTube tersinkron ke Firestore.", null);
            } catch (Exception e) {
                cb.onResult(false, "Sinkron Firestore gagal: " + e.getMessage(), null);
            }
        });
    }

    void loadState(Callback cb) {
        if (!configured() || !signedIn()) {
            cb.onResult(false, "Firestore belum aktif: Firebase belum login/terkonfigurasi.", null);
            return;
        }
        io.execute(() -> {
            try {
                if (!refreshIfNeeded()) {
                    cb.onResult(false, "Sesi Firebase kedaluwarsa, login Google lagi.", null);
                    return;
                }
                String url = "https://firestore.googleapis.com/v1/projects/" + projectId
                        + "/databases/(default)/documents/users/" + uid + "/wave/youtube";
                JSONObject doc = new JSONObject(request("GET", url, null, idToken));
                String json = doc.optJSONObject("fields") != null
                        && doc.optJSONObject("fields").optJSONObject("json") != null
                        ? doc.optJSONObject("fields").optJSONObject("json").optString("stringValue")
                        : "";
                cb.onResult(true, "Data YouTube Firestore dimuat.", json);
            } catch (Exception e) {
                cb.onResult(false, "Muat Firestore gagal: " + e.getMessage(), null);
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
