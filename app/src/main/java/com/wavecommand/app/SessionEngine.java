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
 * Wave Command's own isolated-account engine.
 * One agent = one WebView profile (AndroidX WebKit ProfileStore):
 * cookies, localStorage, and login sessions never get mixed up between accounts.
 *
 * FAIL-CLOSED: if MULTI_PROFILE is not supported by this phone's WebView, all
 * session operations refuse to run. There is no fallback to the global
 * CookieManager anywhere — better to cancel login than mix up accounts.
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
     * Attach this agent's isolated profile to the WebView before loadUrl.
     * Returns false if the profile cannot be attached (unsupported / failed):
     * the caller MUST cancel login and not load muse.ai.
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
     * The CookieManager belonging to this agent's profile only.
     * Returns null if the isolated profile is unsupported/fails — never the
     * global CookieManager.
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
     * Cookie login: accepts a bare hatch value or a full cookie header.
     * The cookie is set on this agent's isolated profile and stored
     * Keystore-encrypted.
     * Returns false (storing nothing) if the profile is unavailable.
     */
    boolean loginWithCookie(String agentId, String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return false;
        String value = raw.trim();
        cm.setAcceptCookie(true);
        if (value.contains("=")) {
            for (String part : value.split(";")) {
                String pair = part.trim();
                if (pair.contains("=")) {
                    cm.setCookie(MUSE_URL, pair + "; Domain=.muse.ai; Path=/; Secure; HttpOnly");
                }
            }
        } else {
            cm.setCookie(MUSE_URL, "hatch=" + value + "; Domain=.muse.ai; Path=/; Secure; HttpOnly");
        }
        cm.flush();
        secrets.put(agentId, value);
        return true;
    }

    /** Restore the stored (encrypted) cookie into the profile, e.g. after the profile is recreated. */
    void restoreCookie(String agentId) {
        String v = secrets.get(agentId);
        if (v != null && !hasSession(agentId)) loginWithCookie(agentId, v);
    }

    /**
     * Auto-capture the cookie after login (Aldi's instruction, 26 Dec 2026):
     * read the session cookie from this agent's own isolated profile, store it
     * AES/GCM Android Keystore-encrypted per account, flush. No manual paste.
     * Fail-closed: unsupported profile = false, no global cookie is read and
     * old shared cookies are never migrated.
     * Returns true only if a hatch= cookie really exists in this profile.
     */
    boolean captureSessionCookie(String agentId) {
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return false;
        try {
            String c = cm.getCookie(MUSE_URL);
            if (c == null || !c.contains("hatch=")) return false;
            String stored = secrets.get(agentId);
            if (!c.equals(stored)) secrets.put(agentId, c);
            cm.flush();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** A session is recognised only from this agent's profile cookie. No profile = no session. */
    boolean hasSession(String agentId) {
        CookieManager cm = cookieManager(agentId);
        if (cm == null) return false;
        try {
            String c = cm.getCookie(MUSE_URL);
            return c != null && c.contains("hatch=");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Honest Usage status: Usage figures are read only from that account's own
     * session. Without a verified official endpoint, the app invents no numbers:
     * session status is reported as-is; figures come from the HTML/agent panel data.
     */
    String usageStatusJson(String agentId) {
        boolean session = hasSession(agentId);
        return "{\"agentId\":" + JSONObject.quote(agentId == null ? "" : agentId)
                + ",\"sessionPresent\":" + session
                + ",\"profilesSupported\":" + profilesSupported()
                + ",\"source\":\"" + (session ? "session" : "waiting-apk") + "\"}";
    }

    /**
     * Delete one agent's session only: WebView profile + encrypted cookie.
     * Other agents are safe. NEVER a global removeAllCookies: if profiles are
     * unsupported, there is no profile session to delete.
     */
    void deleteSession(String agentId) {
        secrets.remove(agentId);
        if (!profilesSupported()) return;
        try {
            ProfileStore.getInstance().deleteProfile(profileName(agentId));
        } catch (Throwable ignored) {
        }
    }
}
