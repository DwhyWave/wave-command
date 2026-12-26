package com.wavecommand.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wave Autopilot: riset video outlier 11 node, deterministik, data asli
 * YouTube Data API v3. Urutan dan rumus sama persis engine yang sudah
 * terbukti jalan (100 video -> 8 lolos -> 92 ditolak).
 *
 * API key hanya dibaca dari SecretStore di native dan hanya dikirim ke
 * googleapis.com. Key tidak pernah dikembalikan ke JS, tidak dicatat di log.
 */
final class AutopilotClient {
    interface Listener {
        void node(int step, String state, String count, String log);
        void done(String resultJson);
        void error(int step, String message);
    }

    private static final String API = "https://www.googleapis.com/youtube/v3";
    private static final Pattern DURATION =
            Pattern.compile("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?");

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile boolean busy;

    boolean isBusy() { return busy; }

    void run(String apiKey, String configJson, Listener cb) {
        if (busy) { cb.error(0, "Autopilot masih berjalan. Tunggu selesai."); return; }
        if (apiKey == null || apiKey.trim().isEmpty()) {
            cb.error(0, "API key YouTube belum disimpan. Isi dulu di layar Autopilot.");
            return;
        }
        busy = true;
        io.execute(() -> {
            int step = 1;
            try {
                JSONObject cfg = new JSONObject(configJson == null ? "{}" : configJson);
                String query = cfg.optString("query", "").trim();
                if (query.isEmpty()) throw new Fail(1, "Topik kosong. Ketik topik dulu.");
                String mode = cfg.optString("mode", "shorts");
                String lang = cfg.optString("lang", "id");
                String region = cfg.optString("region", "ID");
                int maxAgeDays = clampInt(cfg.optInt("maxAgeDays", 90), 1, 3650);
                long minViews = Math.max(0, cfg.optLong("minViews", 5000));
                long minVpd = Math.max(0, cfg.optLong("minVpd", 1000));
                double minScore = cfg.optDouble("minScore", 40);
                int top = clampInt(cfg.optInt("top", 8), 1, 50);
                String key = apiKey.trim();
                Instant now = Instant.now();

                // 1 Chat Trigger
                step = 1;
                cb.node(1, "run", "", "Chat Trigger: " + query);
                cb.node(1, "ok", "1 item", "");

                // 2 Get Videos + 3 Get More Videos (search.list 50 + 50)
                String publishedAfter = now.minus(maxAgeDays, ChronoUnit.DAYS).toString();
                Map<String, String> base = new LinkedHashMap<>();
                base.put("part", "snippet");
                base.put("type", "video");
                base.put("maxResults", "50");
                base.put("q", query);
                base.put("order", "viewCount");
                base.put("publishedAfter", publishedAfter);
                base.put("relevanceLanguage", lang);
                base.put("regionCode", region);
                if ("shorts".equals(mode)) base.put("videoDuration", "short");

                step = 2;
                cb.node(2, "run", "", "Get Videos: search.list 50 video...");
                JSONObject page1 = get("search", base, key, step);
                JSONArray items = new JSONArray();
                appendAll(items, page1.optJSONArray("items"));
                cb.node(2, "ok", count(page1) + " video",
                        "Get Videos: " + count(page1) + " video");

                step = 3;
                cb.node(3, "run", "", "Get More Videos: halaman 2...");
                String token = page1.optString("nextPageToken", "");
                if (!token.isEmpty()) {
                    Map<String, String> p2 = new LinkedHashMap<>(base);
                    p2.put("pageToken", token);
                    JSONObject page2 = get("search", p2, key, step);
                    appendAll(items, page2.optJSONArray("items"));
                    cb.node(3, "ok", count(page2) + " video",
                            "Get More Videos: " + count(page2) + " video");
                } else {
                    cb.node(3, "ok", "0 video", "Get More Videos: tidak ada halaman 2");
                }

                // 4 Merge Data (append)
                step = 4;
                cb.node(4, "ok", "2 item", "Merge Data (append): " + items.length() + " item");

                // 5 Split Out + dedupe
                step = 5;
                Set<String> seen = new LinkedHashSet<>();
                List<String> ids = new ArrayList<>();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject idObj = items.optJSONObject(i) == null
                            ? null : items.optJSONObject(i).optJSONObject("id");
                    String vid = idObj == null ? "" : idObj.optString("videoId", "");
                    if (!vid.isEmpty() && seen.add(vid)) ids.add(vid);
                }
                cb.node(5, "ok", ids.size() + " unik",
                        "Split Out: " + ids.size() + " video unik");

                // 6 Get Video Data, batch 50
                step = 6;
                cb.node(6, "run", "", "Get Video Data: videos.list batch 50...");
                JSONArray videos = new JSONArray();
                for (int i = 0; i < ids.size(); i += 50) {
                    Map<String, String> p = new LinkedHashMap<>();
                    p.put("part", "snippet,statistics,contentDetails,status");
                    p.put("id", String.join(",", ids.subList(i, Math.min(i + 50, ids.size()))));
                    JSONObject d = get("videos", p, key, step);
                    appendAll(videos, d.optJSONArray("items"));
                }
                cb.node(6, "ok", videos.length() + " video",
                        "Get Video Data: " + videos.length() + " video (batch 50)");

                // 7 Get Specifics
                step = 7;
                List<JSONObject> flat = new ArrayList<>();
                for (int i = 0; i < videos.length(); i++) {
                    JSONObject it = videos.optJSONObject(i);
                    if (it == null) continue;
                    JSONObject sn = it.optJSONObject("snippet");
                    JSONObject st = it.optJSONObject("statistics");
                    JSONObject cd = it.optJSONObject("contentDetails");
                    JSONObject status = it.optJSONObject("status");
                    if (sn == null) continue;
                    JSONObject v = new JSONObject();
                    String vid = it.optString("id", "");
                    v.put("videoId", vid);
                    v.put("title", sn.optString("title", ""));
                    v.put("channelId", sn.optString("channelId", ""));
                    v.put("channel", sn.optString("channelTitle", ""));
                    v.put("publishedAt", sn.optString("publishedAt", ""));
                    v.put("views", st == null ? 0 : parseLong(st.optString("viewCount", "0")));
                    putNullableLong(v, "likes", st, "likeCount");
                    putNullableLong(v, "comments", st, "commentCount");
                    v.put("durationSec", parseDuration(cd == null ? "" : cd.optString("duration", "")));
                    v.put("privacy", status == null ? "" : status.optString("privacyStatus", ""));
                    v.put("live", sn.optString("liveBroadcastContent", "none"));
                    v.put("url", "https://www.youtube.com/watch?v=" + vid);
                    JSONObject thumbs = sn.optJSONObject("thumbnails");
                    JSONObject high = thumbs == null ? null : thumbs.optJSONObject("high");
                    v.put("thumbnail", high == null ? "" : high.optString("url", ""));
                    flat.add(v);
                }
                cb.node(7, "ok", flat.size() + " item",
                        "Get Specifics: " + flat.size() + " item rata");

                // 8 The Magic
                step = 8;
                for (JSONObject v : flat) magic(v, now);
                cb.node(8, "ok", flat.size() + " skor",
                        "The Magic: skor dihitung untuk " + flat.size() + " video");

                // 9 Filter Bad Videos
                step = 9;
                List<JSONObject> passed = new ArrayList<>();
                List<JSONObject> rejected = new ArrayList<>();
                for (JSONObject v : flat) {
                    JSONArray reasons = filterReasons(v, mode, maxAgeDays, minViews, minVpd, minScore);
                    v.put("rejectReasons", reasons);
                    (reasons.length() > 0 ? rejected : passed).add(v);
                }
                passed.sort(Comparator.comparingDouble(
                        (JSONObject v) -> v.optDouble("score", 0)).reversed());
                if (passed.size() > top) {
                    rejected.addAll(passed.subList(top, passed.size()));
                    passed = new ArrayList<>(passed.subList(0, top));
                }
                cb.node(9, "ok", passed.size() + " lolos",
                        "Filter Bad Videos: " + passed.size() + " lolos, "
                                + rejected.size() + " ditolak");

                // 10 YouTube get channel, batch
                step = 10;
                cb.node(10, "run", "", "YouTube get channel...");
                if (!passed.isEmpty()) {
                    Set<String> chIds = new LinkedHashSet<>();
                    for (JSONObject v : passed) {
                        String cid = v.optString("channelId", "");
                        if (!cid.isEmpty()) chIds.add(cid);
                    }
                    Map<String, JSONObject> chans = new LinkedHashMap<>();
                    if (!chIds.isEmpty()) {
                        Map<String, String> p = new LinkedHashMap<>();
                        p.put("part", "snippet,statistics");
                        p.put("id", String.join(",", chIds));
                        JSONObject d = get("channels", p, key, step);
                        JSONArray arr = d.optJSONArray("items");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject c = arr.optJSONObject(i);
                                if (c != null) chans.put(c.optString("id", ""), c);
                            }
                        }
                    }
                    for (JSONObject v : passed) {
                        JSONObject c = chans.get(v.optString("channelId", ""));
                        JSONObject cs = c == null ? null : c.optJSONObject("statistics");
                        boolean hidden = cs != null && cs.optBoolean("hiddenSubscriberCount", false);
                        Long subs = null;
                        if (cs != null && !hidden) {
                            long s = parseLong(cs.optString("subscriberCount", "0"));
                            if (s > 0) subs = s;
                        }
                        if (subs == null) v.put("subscribers", JSONObject.NULL);
                        else v.put("subscribers", subs);
                        long cv = cs == null ? 0 : parseLong(cs.optString("videoCount", "0"));
                        if (cv > 0) v.put("channelVideos", cv);
                        else v.put("channelVideos", JSONObject.NULL);
                        if (subs != null) {
                            v.put("viewToSub", round2(v.optLong("views", 0) / (double) subs));
                        } else {
                            v.put("viewToSub", JSONObject.NULL);
                        }
                        v.put("status", statusLabel(v));
                    }
                }
                cb.node(10, "ok", passed.size() + " channel",
                        "YouTube get channel: " + passed.size() + " dilengkapi");

                // 11 Simpan (hasil ke JS; riwayat disimpan UI tanpa key)
                step = 11;
                JSONObject out = new JSONObject();
                out.put("query", query);
                out.put("fetchedAt", now.toString());
                out.put("mode", mode);
                out.put("passed", new JSONArray(passed));
                out.put("rejected", new JSONArray(rejected));
                cb.node(11, "ok", "tersimpan",
                        "Simpan: " + passed.size() + " kandidat siap dibuat Mission / dikirim ke Ruang");
                cb.done(out.toString());
            } catch (Fail f) {
                cb.error(f.step, f.getMessage());
            } catch (Exception e) {
                String msg = e.getMessage();
                cb.error(step, msg == null || msg.isEmpty()
                        ? "Gagal di node " + step + " (" + e.getClass().getSimpleName() + ")"
                        : msg);
            } finally {
                busy = false;
            }
        });
    }

    /** The Magic: skor 0-100 dari metrik video sendiri. Subscriber belum ada
     *  di tahap ini karena node channel ada setelah filter. */
    static void magic(JSONObject v, Instant now) throws Exception {
        Instant published;
        try {
            published = Instant.parse(v.optString("publishedAt", ""));
        } catch (Exception e) {
            published = now;
        }
        double ageDays = Math.max((now.toEpochMilli() - published.toEpochMilli()) / 86400000.0, 0.25);
        long views = v.optLong("views", 0);
        long likes = v.isNull("likes") ? 0 : v.optLong("likes", 0);
        long comments = v.isNull("comments") ? 0 : v.optLong("comments", 0);
        double vpd = views / ageDays;
        double likeRate = likes / (double) Math.max(views, 1);
        double commentRate = comments / (double) Math.max(views, 1);
        double freshness = clamp(1 - Math.max(ageDays - 7, 0) / 83.0);
        double score = 40 * clamp(vpd > 0 ? Math.log10(vpd) / 6 : 0)
                + 35 * clamp(likeRate / 0.08)
                + 15 * clamp(commentRate / 0.005)
                + 10 * freshness;
        v.put("ageDays", round2(ageDays));
        v.put("viewsPerDay", Math.round(vpd));
        v.put("likeRate", round4(likeRate));
        v.put("commentRate", round4(commentRate));
        v.put("engagementRate", round4((likes + comments) / (double) Math.max(views, 1)));
        v.put("viewToLike", round2(views / (double) Math.max(likes, 1)));
        v.put("score", Math.round(score * 10) / 10.0);
    }

    static JSONArray filterReasons(JSONObject v, String mode, int maxAgeDays,
                                   long minViews, long minVpd, double minScore) {
        JSONArray r = new JSONArray();
        if (!"public".equals(v.optString("privacy", ""))) r.put("bukan publik");
        if (!"none".equals(v.optString("live", "none"))) r.put("live/upcoming");
        int dur = v.optInt("durationSec", 0);
        if ("shorts".equals(mode) && (dur < 8 || dur > 180)) r.put("durasi " + dur + "d bukan Shorts");
        if ("long".equals(mode) && dur < 240) r.put("durasi " + dur + "d terlalu pendek");
        double age = v.optDouble("ageDays", 0);
        if (age > maxAgeDays) r.put("umur " + Math.round(age) + " hari");
        long views = v.optLong("views", 0);
        if (views < minViews) r.put("views " + fmt(views));
        long vpd = v.optLong("viewsPerDay", 0);
        if (vpd < minVpd) r.put("views/hari " + fmt(vpd));
        double likeRate = v.optDouble("likeRate", 0);
        if (likeRate < 0.025) r.put("like rate " + pct(likeRate));
        double eng = v.optDouble("engagementRate", 0);
        if (eng < 0.03) r.put("engagement " + pct(eng));
        double score = v.optDouble("score", 0);
        if (score < minScore) r.put("skor " + trimNum(score));
        return r;
    }

    static String statusLabel(JSONObject v) {
        double vtl = v.optDouble("viewToLike", 999);
        double vsr = v.isNull("viewToSub") ? -1 : v.optDouble("viewToSub", -1);
        if (vtl <= 12 || vsr >= 10) return "OUTLIER";
        if (vtl <= 20 || vsr >= 5) return "AMAZING";
        if (vtl <= 33 || vsr >= 3) return "GREAT";
        return "NORMAL";
    }

    static int parseDuration(String iso) {
        Matcher m = DURATION.matcher(iso == null ? "" : iso);
        if (!m.matches()) return 0;
        return num(m.group(1)) * 3600 + num(m.group(2)) * 60 + num(m.group(3));
    }

    private JSONObject get(String path, Map<String, String> params, String key, int step)
            throws Exception {
        StringBuilder q = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (q.length() > 0) q.append('&');
            q.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        q.append("&key=").append(URLEncoder.encode(key, "UTF-8"));
        HttpURLConnection c = (HttpURLConnection)
                new URL(API + "/" + path + "?" + q).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept", "application/json");
        int code;
        String body;
        try {
            code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            body = readAll(in);
        } catch (java.io.IOException e) {
            // Error jaringan dibedakan dari error Google: key belum tentu salah.
            throw new Fail(step, "Jaringan gagal di node " + step + " (" + path + "): "
                    + e.getClass().getSimpleName()
                    + ". Periksa internet lalu coba lagi. Ini bukan error API key.");
        } finally {
            c.disconnect();
        }
        JSONObject json;
        try {
            json = new JSONObject(body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            throw new Fail(step, "Balasan Google tidak terbaca di node " + step
                    + " (HTTP " + code + ").");
        }
        if (code < 200 || code >= 300) {
            // Pesan Google ditampilkan apa adanya.
            JSONObject err = json.optJSONObject("error");
            String msg = err == null ? "" : err.optString("message", "");
            String reason = "";
            JSONArray errs = err == null ? null : err.optJSONArray("errors");
            if (errs != null && errs.length() > 0 && errs.optJSONObject(0) != null) {
                reason = errs.optJSONObject(0).optString("reason", "");
            }
            throw new Fail(step, "Google menolak di node " + step + " (" + path
                    + " HTTP " + code + (reason.isEmpty() ? "" : " " + reason) + "): "
                    + (msg.isEmpty() ? body.substring(0, Math.min(300, body.length())) : msg));
        }
        return json;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder b = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) b.append(buf, 0, n);
        }
        return b.toString();
    }

    private static void appendAll(JSONArray dst, JSONArray src) {
        if (src == null) return;
        for (int i = 0; i < src.length(); i++) dst.put(src.opt(i));
    }

    private static int count(JSONObject page) {
        JSONArray a = page.optJSONArray("items");
        return a == null ? 0 : a.length();
    }

    private static void putNullableLong(JSONObject v, String field, JSONObject st, String src)
            throws Exception {
        if (st != null && st.has(src) && !st.isNull(src)) {
            v.put(field, parseLong(st.optString(src, "0")));
        } else {
            v.put(field, JSONObject.NULL);
        }
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }

    private static int num(String s) {
        try { return s == null ? 0 : Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double clamp(double x) { return Math.max(0, Math.min(1, x)); }
    private static double round2(double x) { return Math.round(x * 100) / 100.0; }
    private static double round4(double x) { return Math.round(x * 10000) / 10000.0; }

    private static String fmt(long n) {
        return String.format(java.util.Locale.US, "%,d", n).replace(',', '.');
    }

    private static String pct(double x) {
        return trimNum(Math.round(x * 1000) / 10.0) + "%";
    }

    private static String trimNum(double x) {
        return x == Math.floor(x) ? String.valueOf((long) x) : String.valueOf(x);
    }

    private static final class Fail extends Exception {
        final int step;
        Fail(int step, String message) { super(message); this.step = step; }
    }
}
