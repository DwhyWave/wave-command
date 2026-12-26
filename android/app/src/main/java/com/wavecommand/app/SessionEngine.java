package com.wavecommand.app;

import android.content.Context;
import android.webkit.CookieManager;
import android.webkit.WebView;

import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

/**
 * Mesin akun terisolasi buatan sendiri Wave Command.
 * Satu agen = satu profil WebView (AndroidX WebKit ProfileStore):
 * cookie, localStorage, dan sesi login tidak pernah tercampur antar akun.
 *
 * FAIL-CLOSED: bila MULTI_PROFILE tidak didukung WebView HP ini, semua
 * operasi sesi menolak jalan. Tidak ada fallback ke CookieManager global
 * di mana pun — lebih baik login dibatalkan daripada akun tercampur.
 */
final class SessionEngine {
    static final String MUSE_URL = "https://muse.ai/";
    private final SecretStore secrets;

    SessionEngine(Context ctx) {
        secrets = new SecretStore(ctx);
    }

    static String profileName(String agentId) {
        String s = agentId == null ? "agent" : agentId.replaceAll("[^A-Za-z0-9_\\-]", "_");
        return "wc_" + s;
    }

    static boolean profilesSupported() {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Pasang profil terisolasi agen ini ke WebView sebelum loadUrl.
     * Return false bila profil tidak bisa dipasang (tidak didukung / gagal):
     * pemanggil WAJIB membatalkan login, jangan load muse.ai.
     */
    static boolean attachProfile(WebView web, String agentId) {
        if (!profilesSupported()) return false;
        try {
            ProfileStore.getInstance().getOrCreateProfile(profileName(agentId));
            WebViewCompat.setProfile(web, profileName(agentId));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * CookieManager milik profil agen ini saja.
     * Return null bila profil terisolasi tidak didukung/gagal — tidak pernah
     * CookieManager global.
     */
    CookieManager cookieManager(String agentId) {
        if (!profilesSupported()) return null;
        try {
            Profile p = ProfileStore.getInstance().getOrCreateProfile(profileName(agentId));
            return p.getCookieManager();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Login cookie: terima nilai hatch_sess utuh atau header cookie lengkap.
     * Cookie dipasang ke profil terisolasi agen ini dan disimpan terenkripsi Keystore.
     * Return false (tanpa menyimpan apa pun) bila profil tidak tersedia.
     */
    /** Nilai hatch_sess dari tempelan: header hatch_sess=... atau nilai mentah utuh. */
    static String extractHatch(String raw) {
        if (raw == null) return "";
        String v = raw.replaceAll("\\s+", "");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|;)(?:hatch_sess|hatch)=([^;]+)").matcher(v);
        if (m.find()) return m.group(1);
        int semi = v.indexOf(';');
        return semi >= 0 ? v.substring(0, semi) : v;
    }

    /**
     * Cookie sesi muse.ai asli bernama hatch_sess (bukan hatch polos).
     * Sesi diakui bila header cookie profil ini memuat hatch_sess= atau
     * hatch= dengan nilai panjang. Tanpa ini login langsung tidak pernah
     * terdeteksi: capture/hasSession selalu false walau sudah login.
     */
    static boolean hasSessionCookie(String header) {
        if (header == null) return false;
        String v = header.replaceAll("\\s+", "");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|;)(?:hatch_sess|hatch)=([^;]{32,})").matcher(v);
        return m.find();
    }

    /** Format hatch_sess asli: panjang, ada titik, tanpa spasi, charset cookie. */
    static boolean validCookieFormat(String raw) {
        String v = extractHatch(raw);
        return v.length() >= 64 && v.indexOf('.') > 0
                && v.matches("[A-Za-z0-9._~%+/=\\-]+");
    }

    static java.util.List<String[]> parseCookiePairs(String raw) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        if (raw == null) return out;
        String v = raw.replaceAll("\\s+", "");
        if (v.indexOf(';') < 0) {
            out.add(new String[]{"hatch_sess", extractHatch(raw)});
            return out;
        }
        for (String part : v.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq);
            String value = part.substring(eq + 1);
            String low = name.toLowerCase();
            if (low.equals("domain") || low.equals("path") || low.equals("expires")
                    || low.equals("max-age") || low.equals("secure")
                    || low.equals("httponly") || low.equals("samesite")
                    || low.equals("partitioned")) continue;
            if (!name.matches("[!#$%&'*+\\-.^_`|~0-9A-Za-z]+") || value.isEmpty()) continue;
            out.add(new String[]{name, value});
        }
        if (out.isEmpty()) out.add(new String[]{"hatch_sess", extractHatch(raw)});
        return out;
    }

    boolean loginWithCookie(String agentId, String raw) {
        if (!validCookieFormat(raw)) return false;
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return false;
        secrets.remove(agentId + "__verified");
        cm.setAcceptCookie(true);
        StringBuilder stored = new StringBuilder();
        for (String[] pair : parseCookiePairs(raw)) {
            String domain = pair[0].startsWith("__Host-") ? "" : "; Domain=.muse.ai";
            cm.setCookie(MUSE_URL, pair[0] + "=" + pair[1] + domain + "; Path=/; Secure; Max-Age=2592000");
            if (stored.length() > 0) stored.append("; ");
            stored.append(pair[0]).append("=").append(pair[1]);
        }
        cm.flush();
        secrets.put(agentId, stored.toString());
        return true;
    }

    /** Cek cookie aktif ke muse.ai: 1=aktif, 0=tidak aktif/salah, -1=tidak bisa dicek. */
    int verifyCookie(String agentId) {
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return -1;
        try {
            String c = cm.getCookie(MUSE_URL);
            if (!hasSessionCookie(c)) return 0;
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                    new java.net.URL(MUSE_URL).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(8000); conn.setReadTimeout(8000);
            conn.setRequestProperty("Cookie", c);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
            int code = conn.getResponseCode();
            String loc = conn.getHeaderField("Location");
            conn.disconnect();
            if (code == 401 || code == 403) return 0;
            if (loc != null && (loc.contains("login") || loc.contains("sign-in") || loc.contains("signin"))) return 0;
            if (code >= 200 && code < 400) return 1;
            return -1;
        } catch (Exception e) { return -1; }
    }

    /** Pulihkan cookie tersimpan (terenkripsi) ke profil, mis. setelah profil dibuat ulang. */
    void restoreCookie(String agentId) {
        String v = secrets.get(agentId);
        if (v != null && !hasSession(agentId)) loginWithCookie(agentId, v);
    }

    /**
     * Auto-ambil cookie setelah login (26 Des 2026): baca cookie
     * sesi dari profil terisolasi agen ini sendiri, simpan terenkripsi
     * AES/GCM Android Keystore per akun, flush. Tanpa paste manual.
     * Fail-closed: profil tidak didukung = false, tidak ada cookie global
     * yang dibaca dan cookie bersama lama tidak pernah dimigrasi.
     * Return true hanya bila cookie hatch_sess= benar ada di profil ini.
     */
    boolean captureSessionCookie(String agentId) {
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return false;
        try {
            String c = cm.getCookie(MUSE_URL);
            if (!hasSessionCookie(c)) return false;
            String stored = secrets.get(agentId);
            if (!c.equals(stored)) secrets.put(agentId, c);
            cm.flush();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Sesi hanya diakui dari cookie profil agen ini. Tanpa profil = tidak ada sesi. */
    boolean hasSession(String agentId) {
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return false;
        try {
            String c = cm.getCookie(MUSE_URL);
            return hasSessionCookie(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Status Usage jujur: angka Usage hanya dibaca dari sesi akun itu sendiri.
     * Tanpa endpoint resmi yang terverifikasi, aplikasi tidak mengarang angka:
     * status sesi dilaporkan apa adanya, angka tampil dari data HTML/panel agen.
     */
    String usageStatusJson(String agentId) {
        boolean session = hasSession(agentId);
        return "{\"agentId\":" + JSONObject.quote(agentId == null ? "" : agentId)
                + ",\"sessionPresent\":" + session
                + ",\"profilesSupported\":" + profilesSupported()
                + ",\"source\":\"" + (session ? "session" : "waiting-apk") + "\"}";
    }

    /**
     * Hapus sesi satu agen saja: profil WebView + cookie terenkripsi.
     * Agen lain aman. TIDAK PERNAH removeAllCookies global: bila profil
     * tidak didukung, tidak ada sesi profil yang perlu dihapus.
     */
    void markVerified(String agentId) { secrets.put(agentId + "__verified", "1"); }
    boolean isVerified(String agentId) { return "1".equals(secrets.get(agentId + "__verified")); }

    /** Header cookie sesi agen ini untuk ekspor cadangan. Null bila belum ada sesi. */
    String exportCookie(String agentId) {
        captureSessionCookie(agentId);
        String v = secrets.get(agentId);
        return hasSessionCookie(v) ? v : null;
    }

    void deleteSession(String agentId) {
        secrets.remove(agentId);
        secrets.remove(agentId + "__verified");
        if (!profilesSupported()) return;
        try {
            ProfileStore.getInstance().deleteProfile(profileName(agentId));
        } catch (Throwable ignored) {
        }
    }
}
