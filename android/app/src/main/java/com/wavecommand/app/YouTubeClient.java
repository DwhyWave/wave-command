package com.wavecommand.app;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.regex.*;
/** Public YouTube channel data by handle, no login, no API key. */
final class YouTubeClient {
    interface Callback { void onResult(boolean ok, String message, String payload); }
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile boolean busy;
    void fetch(String handle, Callback cb) {
        if (busy) { cb.onResult(false, "Sinkron YouTube masih berjalan.", null); return; }
        busy = true;
        io.execute(() -> {
            try {
                String h = handle == null ? "" : handle.trim();
                if (!h.startsWith("@")) h = "@" + h;
                String page = get("https://www.youtube.com/" + h);
                String subs = first(page, "\"accessibilityLabel\":\"([^\"]*subscriber[^\"]*)\"");
                String channelId = first(page, "\"externalId\":\"(UC[\\w-]+)\"");
                String name = first(page, "\"pageTitle\":\"([^\"]+)\"");
                if (channelId == null) throw new Exception("Channel " + h + " tidak ditemukan.");
                String feed = get("https://www.youtube.com/feeds/videos.xml?channel_id=" + channelId);
                JSONArray videos = new JSONArray();
                Matcher m = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL).matcher(feed);
                while (m.find() && videos.length() < 15) {
                    String e = m.group(1);
                    JSONObject v = new JSONObject();
                    v.put("id", first(e, "<yt:videoId>([^<]+)</yt:videoId>"));
                    v.put("title", unescape(first(e, "<title>([^<]+)</title>")));
                    v.put("views", first(e, "<media:statistics views=\"(\\d+)\""));
                    v.put("published", first(e, "<published>([^<]+)</published>"));
                    if (v.optString("id").length() == 11) videos.put(v);
                }
                JSONObject out = new JSONObject();
                out.put("handle", h); out.put("name", name == null ? h : name);
                out.put("subscriberText", subs == null ? "" : subs);
                out.put("videos", videos); out.put("fetchedAt", System.currentTimeMillis());
                cb.onResult(true, "Performa diperbarui", out.toString());
            } catch (Exception e) {
                cb.onResult(false, "Sinkron YouTube gagal: " + e.getMessage(), null);
            } finally { busy = false; }
        });
    }
    private String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36");
        c.setRequestProperty("Accept-Language", "id-ID");
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder b = new StringBuilder(); char[] buf = new char[8192]; int n;
            while ((n = r.read(buf)) > 0) b.append(buf, 0, n);
            return b.toString();
        }
    }
    private String first(String s, String rx) {
        if (s == null) return null;
        Matcher m = Pattern.compile(rx).matcher(s);
        return m.find() ? m.group(1) : null;
    }
    private String unescape(String s) {
        return s == null ? "" : s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
    }
}
