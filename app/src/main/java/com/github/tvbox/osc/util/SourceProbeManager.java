package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.AbsJson;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import org.json.JSONObject;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Lightweight pre-flight probe for search result candidates: tells whether a
 * candidate looks playable WITHOUT starting playback and without downloading
 * the media body.
 *
 * Probing is paused while the aggregated search is still running so it never
 * competes with search spiders / CPU; when the result grid is shown, only the
 * cards that stay visible are probed (debounced in the adapter), and probe
 * state updates are pushed to the already bound dots directly instead of
 * rebinding the whole RecyclerView (no flicker / jank).
 *
 * Step 1 - candidate URLs:
 *   a) direct play URLs in the search result (urlBean.infoList);
 *   b) otherwise the source's detail call (spider detailContent / HTTP API),
 *      then the same playerContent / play call the player uses, including the
 *      line flag and header, to obtain the final media URL. Lines that need a
 *      web parse (parse/jx flags, playerUrl pages) are treated as "unknown"
 *      rather than failed.
 *
 * Step 2 - cheap HTTP verification per URL:
 *   HEAD (status / Content-Type / Content-Length); on ambiguity or blocked
 *   methods, GET Range: bytes=0-2047 and sniff the first bytes (#EXTM3U,
 *   ftyp, FLV, MKV/WebM, TS sync, RIFF-AVI, RMF). HTML/JSON/images are only
 *   "failed" when the URL itself is clearly a media file (server error page);
 *   otherwise they are "unknown". Only hard 401 / 404 / 410 and clearly bad
 *   content on a direct media URL are "failed". Network / DNS / SSL / timeout /
 *   403 / 405 / 429 / 5xx are "unknown" (gray) - red is reserved for confident
 *   failures, and UNKNOWN is never cached.
 *
 * States: UNKNOWN / LOADING -> gray dot, OK -> green, FAIL -> red.
 */
public class SourceProbeManager {
    public static final int STATE_UNKNOWN = 0;
    public static final int STATE_LOADING = 1;
    public static final int STATE_OK = 2;
    public static final int STATE_FAIL = 3;

    public interface Listener {
        void onProbeStatesChanged(List<Movie.Video> changed);
    }

    private static final String TAG = "VoiceBridge";
    // First probe results should pop up within ~5s of starting a search, so run a
    // few probes in parallel and keep per-stage timeouts tight.
    private static final int MAX_CONCURRENT = 4;
    private static final int MAX_PROBES_PER_GENERATION = 200;
    private static final int MAX_URLS_PER_VIDEO = 2;
    private static final int SNIFF_BYTES = 2048;
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L;
    private static final long FAIL_CACHE_TTL_MS = 75 * 1000L;
    private static final long SOURCE_COOLDOWN_MS = 60 * 1000L;
    private static final int CACHE_MAX = 1000;
    private static final long DETAIL_TIMEOUT_SECONDS = 4;
    private static final long PLAY_TIMEOUT_SECONDS = 4;
    private static final long NOTIFY_BATCH_MS = 60;

    private static final SourceProbeManager INSTANCE = new SourceProbeManager();

    public static SourceProbeManager get() {
        return INSTANCE;
    }

    private static class LineRef {
        String flag = "";
        String url = "";

        LineRef(String flag, String url) {
            this.flag = flag == null ? "" : flag;
            this.url = url == null ? "" : url;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(MAX_CONCURRENT);
    // Note: LinkedBlockingQueue is unbounded, so corePoolSize must equal the
    // desired concurrency (maxPoolSize alone would never create extra threads).
    private final ThreadPoolExecutor detailPool = new ThreadPoolExecutor(
            MAX_CONCURRENT, MAX_CONCURRENT, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(),
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "probe-detail");
                    t.setDaemon(true);
                    return t;
                }
            });
    private final ExecutorService detailExecutor = createDetailExecutor();

    private ExecutorService createDetailExecutor() {
        detailPool.allowCoreThreadTimeOut(true);
        return detailPool;
    }
    private final AtomicInteger generation = new AtomicInteger(0);
    private final AtomicInteger submitted = new AtomicInteger(0);
    private final List<Call> runningCalls = new ArrayList<>();
    private final Map<String, List<Movie.Video>> resolving = new HashMap<>();
    private final Map<String, List<WeakReference<Movie.Video>>> trackedVideos = new HashMap<>();
    private final Map<String, String> extendCache = new ConcurrentHashMap<>();
    private final Map<String, Long> sourceCooldown = new ConcurrentHashMap<>();
    private final Set<String> probeRecordedSources = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Set<Movie.Video> changedBuffer = Collections.newSetFromMap(new IdentityHashMap<Movie.Video, Boolean>());
    private volatile Object owner;
    private volatile Listener listener;
    private volatile boolean paused = false;
    private boolean flushScheduled = false;

    private final Runnable flushRunnable = new Runnable() {
        @Override
        public void run() {
            List<Movie.Video> copy;
            synchronized (changedBuffer) {
                flushScheduled = false;
                if (changedBuffer.isEmpty()) return;
                copy = new ArrayList<>(changedBuffer);
                changedBuffer.clear();
            }
            final Listener l = listener;
            if (l != null) {
                try {
                    l.onProbeStatesChanged(copy);
                } catch (Throwable t) {
                    Log.w(TAG, "probe listener fail: " + t);
                }
            }
        }
    };

    private final LinkedHashMap<String, long[]> cache = new LinkedHashMap<String, long[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
            return size() > CACHE_MAX;
        }
    };

    // OkHttp 3.12: short timeouts, never retry a failed HEAD/GET (probe must be cheap)
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build();

    private SourceProbeManager() {
    }

    /**
     * Bind this singleton to the currently active search page. Only the owner
     * may pause, cancel or receive state updates, so two search pages cannot
     * clobber each other's listener / probes.
     */
    public synchronized void attach(Object ownerToken, Listener l) {
        if (ownerToken == null) return;
        if (owner != null && owner != ownerToken) {
            // A newer search page takes over: stop the previous page's probes.
            cancelAllInternal();
        }
        owner = ownerToken;
        listener = l;
    }

    public synchronized void detach(Object ownerToken) {
        if (ownerToken == null || owner != ownerToken) return;
        owner = null;
        listener = null;
        paused = false;
        cancelAllInternal();
    }

    public synchronized boolean isOwner(Object ownerToken) {
        return ownerToken != null && owner == ownerToken;
    }

    /** Pause probing while the search itself is still running (no contention). */
    public synchronized void pauseFor(Object ownerToken, boolean p) {
        if (ownerToken == null || owner != ownerToken) return;
        paused = p;
    }

    public boolean isPaused() {
        return paused;
    }

    /** Abort queued/running probes for a new search, resetting stuck LOADING dots. */
    public void cancelAll(Object ownerToken) {
        if (ownerToken == null || owner != ownerToken) return;
        cancelAllInternal();
    }

    private void cancelAllInternal() {
        generation.incrementAndGet();
        submitted.set(0);
        List<Movie.Video> loadingToReset = new ArrayList<>();
        synchronized (trackedVideos) {
            for (List<WeakReference<Movie.Video>> refs : trackedVideos.values()) {
                if (refs == null) continue;
                for (WeakReference<Movie.Video> wr : refs) {
                    Movie.Video v = wr == null ? null : wr.get();
                    if (v != null && v.probeState == STATE_LOADING) loadingToReset.add(v);
                }
            }
            trackedVideos.clear();
        }
        synchronized (resolving) {
            resolving.clear();
        }
        sourceCooldown.clear();
        probeRecordedSources.clear();
        synchronized (changedBuffer) {
            changedBuffer.clear();
        }
        synchronized (runningCalls) {
            for (Call c : runningCalls) {
                try {
                    c.cancel();
                } catch (Throwable ignored) {
                }
            }
            runningCalls.clear();
        }
        // Resetting LOADING must happen after changedBuffer.clear() so the UI
        // receives the revert to gray instead of staying stuck on LOADING.
        for (Movie.Video v : loadingToReset) {
            applyState(v, STATE_UNKNOWN);
        }
    }

    /** Called when real playback succeeded: confirm the candidate as playable. */
    public void markPlayed(String sourceKey, String id) {
        if (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(id)) return;
        final String key = sourceKey + "|" + id;
        putDetailCached(key, STATE_OK);
        List<Movie.Video> videos = new ArrayList<>();
        synchronized (trackedVideos) {
            List<WeakReference<Movie.Video>> refs = trackedVideos.get(key);
            if (refs != null) {
                for (WeakReference<Movie.Video> wr : refs) {
                    Movie.Video v = wr.get();
                    if (v != null) videos.add(v);
                }
            }
        }
        for (Movie.Video v : videos) {
            applyState(v, STATE_OK);
        }
        Log.i(TAG, "probe markPlayed " + key);
    }

    private void trackVideo(Movie.Video v) {
        if (v == null || TextUtils.isEmpty(v.sourceKey) || TextUtils.isEmpty(v.id)) return;
        String key = v.sourceKey + "|" + v.id;
        synchronized (trackedVideos) {
            List<WeakReference<Movie.Video>> list = trackedVideos.get(key);
            if (list == null) {
                if (trackedVideos.size() > 1500) trackedVideos.clear();
                list = new ArrayList<>();
                trackedVideos.put(key, list);
            }
            for (WeakReference<Movie.Video> wr : list) {
                if (wr.get() == v) return;
            }
            list.add(new WeakReference<>(v));
        }
    }

    public void probe(final Movie.Video video) {
        if (video == null) return;
        try {
            trackVideo(video);
            if (!TextUtils.isEmpty(video.sourceKey) && !TextUtils.isEmpty(video.id)) {
                Integer known = getDetailCached(video.sourceKey + "|" + video.id);
                if (known != null && known.intValue() == STATE_OK) {
                    applyState(video, STATE_OK);
                    return;
                }
            }
            if (paused) return;
            final List<String> urls = pickProbeUrls(video);
            if (!urls.isEmpty() && canProbeDirect(video, urls)) {
                probeMediaUrls(video, urls);
            } else {
                probeViaDetail(video);
            }
        } catch (Throwable t) {
            Log.w(TAG, "probe schedule fail: " + t);
        }
    }

    /**
     * Only trust raw episode URLs from the search result when the player itself
     * would feed them straight to the media player: type 3/4 sources always run
     * playerContent / play first (the raw value may be a page URL or a token),
     * and a source-level playerUrl means a web parse is involved.
     */
    private boolean canProbeDirect(Movie.Video video, List<String> urls) {
        try {
            SourceBean sb = ApiConfig.get().getSource(video.sourceKey);
            if (sb == null) return false;
            int type = sb.getType();
            if (type == 3 || type == 4) return false;
            String playerUrl = sb.getPlayerUrl() == null ? "" : sb.getPlayerUrl().trim();
            if (!TextUtils.isEmpty(playerUrl)) return false;
            for (String u : urls) {
                if (isMediaExt(u) || DefaultConfig.isVideoFormat(u)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ------------------------------------------------------------------ direct media URL probe

    private void probeMediaUrls(final Movie.Video video, final List<String> urls) {
        boolean allCached = true;
        int cachedOk = 0;
        for (String u : urls) {
            Integer st = getCached(u);
            if (st == null) {
                allCached = false;
            } else if (st == STATE_OK) {
                cachedOk++;
            }
        }
        if (cachedOk > 0) {
            applyState(video, STATE_OK);
            return;
        }
        if (allCached) {
            applyState(video, STATE_FAIL);
            return;
        }
        if (video.probeState == STATE_LOADING) return;
        if (submitted.get() >= MAX_PROBES_PER_GENERATION) return;
        submitted.incrementAndGet();
        final int gen = generation.get();
        applyState(video, STATE_LOADING);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                if (gen != generation.get()) return;
                int result = STATE_UNKNOWN;
                int probed = 0;
                try {
                    for (String u : urls) {
                        if (gen != generation.get()) return;
                        Integer c = getCached(u);
                        int r;
                        if (c != null) {
                            r = c;
                        } else {
                            r = doProbe(u, null, true);
                            putCached(u, r);
                        }
                        if (r == STATE_OK) {
                            result = STATE_OK;
                            break;
                        }
                        if (r == STATE_FAIL) probed++;
                    }
                    if (result != STATE_OK) {
                        result = probed > 0 ? STATE_FAIL : STATE_UNKNOWN;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "probe error: " + t);
                }
                final int finalResult = result;
                if (gen != generation.get()) return;
                recordProbeResult(video.sourceKey, finalResult);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation.get()) return;
                        applyState(video, finalResult);
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ detail-resolved probe

    private boolean isSourceCooling(String sourceKey) {
        if (TextUtils.isEmpty(sourceKey)) return false;
        Long until = sourceCooldown.get(sourceKey);
        return until != null && System.currentTimeMillis() < until;
    }

    private void markSourceTimeout(String sourceKey) {
        if (TextUtils.isEmpty(sourceKey)) return;
        sourceCooldown.put(sourceKey, System.currentTimeMillis() + SOURCE_COOLDOWN_MS);
    }

    private void probeViaDetail(final Movie.Video video) {
        if (TextUtils.isEmpty(video.sourceKey) || TextUtils.isEmpty(video.id)) {
            return;
        }
        final String sourceKey = video.sourceKey;
        // A source with a single-threaded JS executor must not accumulate deep
        // probes; if it already timed out, give it a cooling-off window.
        if (isSourceCooling(sourceKey)) return;
        final String key = sourceKey + "|" + video.id;
        Integer cached = getDetailCached(key);
        if (cached != null) {
            applyState(video, cached);
            return;
        }
        synchronized (resolving) {
            List<Movie.Video> watchers = resolving.get(key);
            if (watchers != null) {
                if (!containsIdentity(watchers, video)) watchers.add(video);
                setStateSilently(video, STATE_LOADING);
                return;
            }
            if (submitted.get() >= MAX_PROBES_PER_GENERATION) return;
            watchers = new ArrayList<>();
            watchers.add(video);
            resolving.put(key, watchers);
            submitted.incrementAndGet();
        }
        final int gen = generation.get();
        applyState(video, STATE_LOADING);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                int result = STATE_UNKNOWN;
                try {
                    if (gen == generation.get()) {
                        result = resolveAndProbeDetail(video, gen);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "detail probe error: " + t);
                    result = STATE_UNKNOWN;
                }
                Log.i(TAG, "probe detail " + key + " -> " + result);
                finishDetailProbe(key, gen, result);
            }
        });
    }

    private static boolean containsIdentity(List<Movie.Video> list, Movie.Video v) {
        for (Movie.Video x : list) {
            if (x == v) return true;
        }
        return false;
    }

    private void finishDetailProbe(String key, int gen, int result) {
        List<Movie.Video> watchers;
        synchronized (resolving) {
            watchers = resolving.remove(key);
        }
        if (gen != generation.get()) return;
        putDetailCached(key, result);
        int sep = key.indexOf('|');
        if (sep > 0) recordProbeResult(key.substring(0, sep), result);
        final List<Movie.Video> list = watchers;
        final int finalResult = result;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (gen != generation.get()) return;
                if (list != null) {
                    for (Movie.Video v : list) {
                        if (v != null) applyState(v, finalResult);
                    }
                }
            }
        });
    }

    /**
     * Feed a definitive probe result (OK / FAIL, never UNKNOWN) into the
     * persistent source ranking, at most once per source per search round so
     * ten visible cards from one source do not skew the score.
     */
    private void recordProbeResult(String sourceKey, int result) {
        if (TextUtils.isEmpty(sourceKey)) return;
        if (result != STATE_OK && result != STATE_FAIL) return;
        if (!probeRecordedSources.add(sourceKey)) return;
        PlayStatsManager.recordProbe(sourceKey, result == STATE_OK);
    }

    private int resolveAndProbeDetail(Movie.Video video, int gen) {
        SourceBean sb = null;
        try {
            sb = ApiConfig.get().getSource(video.sourceKey);
        } catch (Throwable ignored) {
        }
        if (sb == null) return STATE_UNKNOWN;
        String body = fetchDetailBody(sb, video.id);
        if (gen != generation.get()) return STATE_UNKNOWN;
        if (body == null) {
            Log.i(TAG, "probe detail " + video.sourceKey + "|" + video.id + " type=" + sb.getType() + " detailBody=null");
            return STATE_UNKNOWN;
        }
        List<LineRef> lines = extractLinesFromDetail(body, sb.getType() == 3);
        if (lines.isEmpty()) {
            Log.i(TAG, "probe detail " + video.sourceKey + "|" + video.id + " type=" + sb.getType()
                    + " lines=0 bodyLen=" + body.length() + " head=" + body.substring(0, Math.min(80, body.length())).replace('\n', ' '));
            return STATE_UNKNOWN;
        }

        int probed = 0;
        int unknown = 0;
        int potential = 0;
        int type = sb.getType();
        for (LineRef ln : lines) {
            if (gen != generation.get()) return STATE_UNKNOWN;
            String target = null;
            Map<String, String> headers = null;
            boolean directFlag = true;
            if (type == 3) {
                JSONObject jo = resolvePlayerContent(sb, ln.flag, ln.url);
                if (jo == null) {
                    Log.i(TAG, "probe detail " + video.sourceKey + "|" + video.id
                            + " playerContent=null flag=" + ln.flag);
                    unknown++;
                    continue;
                }
                JSONObject res = extractPlayResult(jo);
                target = res.optString("url", "");
                String prefix = res.optString("playUrl", "");
                headers = parseHeader(res.opt("header"));
                boolean webParse = needsWebParse(res) || prefix.startsWith("parse:") || prefix.startsWith("json:");
                if (!webParse && !TextUtils.isEmpty(prefix) && !prefix.startsWith("json:") && !prefix.startsWith("parse:")) {
                    target = prefix + target;
                }
                if (TextUtils.isEmpty(target) || !isHttp(target)) {
                    // playerContent answered but gave no playable URL (e.g. needs
                    // cloud-drive login, or an unresolved opaque token): the player
                    // would fail with "获取播放信息错误" -> confident failure
                    if (webParse) {
                        unknown++;
                    } else {
                        probed++;
                        String raw = jo.toString();
                        Log.i(TAG, "probe detail " + video.sourceKey + "|" + video.id
                                + " unplayable flag=" + ln.flag
                                + " target=" + (target == null ? "" : target.substring(0, Math.min(60, target.length())))
                                + " raw=" + raw.substring(0, Math.min(160, raw.length())));
                    }
                    continue;
                }
                if (webParse && !isMediaExt(target)) {
                    potential++;
                    continue;
                }
                directFlag = !webParse;
                int r = probeUrlCached(target, headers, gen, directFlag);
                if (r == STATE_OK) return STATE_OK;
                if (r == STATE_FAIL) probed++;
                else unknown++;
                continue;
            } else if (type == 4) {
                JSONObject jo = resolveType4Play(sb, ln.flag, ln.url);
                if (jo == null) {
                    unknown++;
                    continue;
                }
                JSONObject res = extractPlayResult(jo);
                target = res.optString("url", "");
                String prefix4 = res.optString("playUrl", "");
                headers = parseHeader(res.opt("header"));
                boolean webParse4 = needsWebParse(res) || prefix4.startsWith("parse:") || prefix4.startsWith("json:");
                if (!webParse4 && !TextUtils.isEmpty(prefix4) && !prefix4.startsWith("json:") && !prefix4.startsWith("parse:")) {
                    target = prefix4 + target;
                }
                if (TextUtils.isEmpty(target) || !isHttp(target)) {
                    if (webParse4) {
                        unknown++;
                    } else {
                        probed++;
                    }
                    continue;
                }
                if (webParse4 && !isMediaExt(target)) {
                    potential++;
                    continue;
                }
                directFlag = !webParse4;
                int r = probeUrlCached(target, headers, gen, directFlag);
                if (r == STATE_OK) return STATE_OK;
                if (r == STATE_FAIL) probed++;
                else unknown++;
                continue;
            } else {
                // type 0 / type 1: mimic SourceViewModel.getPlay(): a playerUrl or a
                // non-video-format episode URL means the player runs a web parse
                String playerUrl = sb.getPlayerUrl() == null ? "" : sb.getPlayerUrl().trim();
                if (!TextUtils.isEmpty(playerUrl) || !DefaultConfig.isVideoFormat(ln.url)) {
                    if (!isMediaExt(ln.url)) {
                        potential++;
                        continue;
                    }
                }
                target = ln.url;
            }
            if (!isHttp(target)) {
                unknown++;
                continue;
            }
            boolean direct = type != 0 && type != 1
                    ? directFlag
                    : TextUtils.isEmpty(sb.getPlayerUrl() == null ? "" : sb.getPlayerUrl().trim());
            int r = probeUrlCached(target, headers, gen, direct);
            if (r == STATE_OK) return STATE_OK;
            if (r == STATE_FAIL) probed++;
            else unknown++;
        }
        // be conservative: red only when every considered line failed and none was
        // an unverifiable (parse / unresolved / timed-out) line
        int out = (probed > 0 && potential == 0 && unknown == 0) ? STATE_FAIL : STATE_UNKNOWN;
        Log.i(TAG, "probe detail " + video.sourceKey + "|" + video.id + " type=" + type + " lines=" + lines.size()
                + " probed=" + probed + " unknown=" + unknown + " potential=" + potential + " -> " + out);
        return out;
    }

    /** Some APIs wrap the play payload in {"data": {...}} / {"result": {...}}. */
    private static JSONObject extractPlayResult(JSONObject jo) {
        if (jo == null) return new JSONObject();
        JSONObject urlHolder = jo.optJSONObject("data");
        if (urlHolder != null && urlHolder.has("url")) return urlHolder;
        JSONObject res = jo.optJSONObject("result");
        if (res != null && res.has("url")) return res;
        return jo;
    }

    private static boolean needsWebParse(JSONObject res) {
        if (res == null) return false;
        if (!TextUtils.isEmpty(res.optString("jx", ""))) {
            // jx present means the app would try a web parser even when url looks direct
            if (!res.has("parse")) return true;
        }
        Object p = res.opt("parse");
        if (p instanceof Boolean) return (Boolean) p;
        if (p instanceof Number) return ((Number) p).intValue() != 0;
        if (p instanceof String) return "1".equals(p) || "true".equalsIgnoreCase((String) p);
        return false;
    }

    private int probeUrlCached(String url, Map<String, String> headers, int gen, boolean direct) {
        if (gen != generation.get()) return STATE_UNKNOWN;
        String cacheKey = url;
        if (headers != null && !headers.isEmpty()) {
            try {
                cacheKey = url + "#h" + new JSONObject(new LinkedHashMap<>(headers)).toString().hashCode();
            } catch (Throwable ignored) {
            }
        }
        if (!direct) cacheKey = cacheKey + "#w";
        Integer c = getCached(cacheKey);
        if (c != null) return c;
        int r = doProbe(url, headers, direct);
        putCached(cacheKey, r);
        return r;
    }

    private JSONObject resolvePlayerContent(SourceBean sb, String flag, String url) {
        try {
            final Spider sp = ApiConfig.get().getCSP(sb);
            if (sp == null) return null;
            final String f = flag;
            final String u = url;
            Future<String> fut = detailExecutor.submit(new Callable<String>() {
                @Override
                public String call() {
                    try {
                        return sp.playerContent(f, u, ApiConfig.get().getVipParseFlags());
                    } catch (Throwable t) {
                        return null;
                    }
                }
            });
            String json;
            try {
                json = fut.get(PLAY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                try {
                    fut.cancel(true);
                } catch (Throwable ignored) {
                }
                markSourceTimeout(sb.getKey());
                return null;
            } catch (Throwable t) {
                return null;
            }
            if (TextUtils.isEmpty(json)) return null;
            return new JSONObject(json);
        } catch (Throwable t) {
            return null;
        }
    }

    private JSONObject resolveType4Play(SourceBean sb, String flag, String url) {
        Response resp = null;
        Call call = null;
        try {
            HttpUrl base = HttpUrl.parse(sb.getApi());
            if (base == null) return null;
            HttpUrl.Builder b = base.newBuilder();
            b.addQueryParameter("play", url);
            b.addQueryParameter("flag", flag);
            String ext = resolvedExtend(sb.getExt());
            if (!TextUtils.isEmpty(ext)) b.addQueryParameter("extend", ext);
            Request req = new Request.Builder().url(b.build())
                    .header("User-Agent", UA.random())
                    .header("Accept", "*/*")
                    .build();
            call = client.newCall(req);
            track(call);
            resp = call.execute();
            if (resp == null || !resp.isSuccessful() || resp.body() == null) return null;
            return new JSONObject(resp.body().string());
        } catch (Throwable t) {
            return null;
        } finally {
            if (call != null) untrack(call);
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Map<String, String> parseHeader(Object h) {
        if (h == null) return null;
        JSONObject o = null;
        try {
            if (h instanceof JSONObject) {
                o = (JSONObject) h;
            } else {
                String s = String.valueOf(h).trim();
                if (s.startsWith("{")) o = new JSONObject(s);
            }
        } catch (Throwable ignored) {
        }
        if (o == null) return null;
        Map<String, String> out = new HashMap<>();
        try {
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, null);
                if (TextUtils.isEmpty(k) || v == null) continue;
                String tv = v.trim();
                if (tv.isEmpty() || "null".equalsIgnoreCase(tv) || "undefined".equalsIgnoreCase(tv)) continue;
                out.put(k, v);
            }
        } catch (Throwable ignored) {
        }
        return out.isEmpty() ? null : out;
    }

    private String fetchDetailBody(SourceBean sb, String id) {
        int type = sb.getType();
        if (type == 3) {
            try {
                final Spider sp = ApiConfig.get().getCSP(sb);
                if (sp == null) return null;
                final List<String> ids = new ArrayList<>();
                ids.add(id);
                Future<String> f = detailExecutor.submit(new Callable<String>() {
                    @Override
                    public String call() {
                        try {
                            return sp.detailContent(ids);
                        } catch (Throwable t) {
                            return null;
                        }
                    }
                });
                try {
                    return f.get(DETAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    try {
                        f.cancel(true);
                    } catch (Throwable ignored) {
                    }
                    markSourceTimeout(sb.getKey());
                    return null;
                } catch (Throwable t) {
                    return null;
                }
            } catch (Throwable t) {
                return null;
            }
        } else if (type == 0 || type == 1 || type == 4) {
            Response resp = null;
            Call call = null;
            try {
                HttpUrl base = HttpUrl.parse(sb.getApi());
                if (base == null) return null;
                HttpUrl.Builder b = base.newBuilder();
                b.addQueryParameter("ac", type == 0 ? "videolist" : "detail");
                b.addQueryParameter("ids", id);
                String ext = resolvedExtend(sb.getExt());
                if (!TextUtils.isEmpty(ext)) b.addQueryParameter("extend", ext);
                if (type == 4) b.addQueryParameter("quick", "false");
                Request req = new Request.Builder().url(b.build())
                        .header("User-Agent", UA.random())
                        .header("Accept", "*/*")
                        .build();
                call = client.newCall(req);
                track(call);
                resp = call.execute();
                if (resp == null || !resp.isSuccessful() || resp.body() == null) return null;
                return resp.body().string();
            } catch (Throwable t) {
                return null;
            } finally {
                if (call != null) untrack(call);
                if (resp != null) {
                    try {
                        resp.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private String resolvedExtend(String ext) {
        if (TextUtils.isEmpty(ext)) return ext;
        if (!ext.startsWith("http://") && !ext.startsWith("https://")) return ext;
        String cached = extendCache.get(ext);
        if (cached != null) return cached;
        Response resp = null;
        Call call = null;
        try {
            Request req = new Request.Builder().url(ext)
                    .header("User-Agent", UA.random())
                    .header("Accept", "*/*")
                    .build();
            call = client.newCall(req);
            track(call);
            resp = call.execute();
            if (resp == null || !resp.isSuccessful() || resp.body() == null) return ext;
            String s = resp.body().string();
            if (!TextUtils.isEmpty(s)) {
                if (extendCache.size() > 64) extendCache.clear();
                extendCache.put(ext, s);
                return s;
            }
        } catch (Throwable ignored) {
        } finally {
            if (call != null) untrack(call);
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return ext;
    }

    private List<LineRef> extractLinesFromDetail(String body, boolean allowNonHttp) {
        List<LineRef> out = new ArrayList<>();
        if (TextUtils.isEmpty(body)) return out;
        String trimmed = body.trim();
        AbsXml ax = null;
        if (!trimmed.startsWith("<")) {
            // most spiders return the standard JSON vod shape; parse generically first
            // so missing vod_play_from / custom wrappers still yield lines
            extractLinesFromJson(trimmed, allowNonHttp, out);
            if (!out.isEmpty()) return out;
        }
        if (trimmed.startsWith("<")) {
            try {
                XStream xstream = new XStream(new DomDriver());
                xstream.autodetectAnnotations(true);
                xstream.processAnnotations(AbsXml.class);
                xstream.ignoreUnknownElements();
                xstream.allowTypes(new Class[]{AbsXml.class});
                if (trimmed.contains("<year></year>")) {
                    trimmed = trimmed.replace("<year></year>", "<year>0</year>");
                }
                if (trimmed.contains("<state></state>")) {
                    trimmed = trimmed.replace("<state></state>", "<state>0</state>");
                }
                ax = (AbsXml) xstream.fromXML(trimmed);
            } catch (Throwable t) {
                Log.w(TAG, "detail xml parse fail: " + t);
            }
        } else {
            try {
                AbsJson aj = new Gson().fromJson(trimmed, new TypeToken<AbsJson>() {
                }.getType());
                if (aj != null) ax = aj.toAbsXml();
            } catch (Throwable t) {
                Log.w(TAG, "detail json parse fail: " + t);
            }
        }
        if (ax == null || ax.movie == null || ax.movie.videoList == null) return out;
        for (Movie.Video v : ax.movie.videoList) {
            if (v == null) continue;
            if (v.urlBean == null || v.urlBean.infoList == null) continue;
            LinkedHashMap<String, LineRef> direct = new LinkedHashMap<>();
            LinkedHashMap<String, LineRef> others = new LinkedHashMap<>();
            for (Movie.Video.UrlBean.UrlInfo info : v.urlBean.infoList) {
                if (info == null || TextUtils.isEmpty(info.urls)) continue;
                String first = firstEpisodeUrl(info.urls);
                if (TextUtils.isEmpty(first)) continue;
                if (!isHttp(first) && !allowNonHttp) continue;
                if (first.contains("127.0.0.1") || first.contains("localhost")) continue;
                if (first.startsWith("magnet:") || first.startsWith("tvbox-drive://")) continue;
                if (direct.containsKey(first) || others.containsKey(first)) continue;
                LineRef ref = new LineRef(info.flag, first);
                if (isMediaExt(first)) direct.put(first, ref);
                else others.put(first, ref);
            }
            for (LineRef r : direct.values()) {
                if (out.size() >= MAX_URLS_PER_VIDEO) break;
                out.add(r);
            }
            for (LineRef r : others.values()) {
                if (out.size() >= MAX_URLS_PER_VIDEO) break;
                out.add(r);
            }
            if (!out.isEmpty()) break;
        }
        return out;
    }

    private static boolean isHttp(String u) {
        return u != null && (u.startsWith("http://") || u.startsWith("https://"));
    }

    /**
     * Generic JSON detail parser: handles the standard {list:[{vod_play_from,
     * vod_play_url}]} shape even when vod_play_from is missing, plus common
     * wrappers ({data:{list:...}}, bare array) and a few alternate field names.
     */
    private static void extractLinesFromJson(String json, boolean allowNonHttp, List<LineRef> out) {
        try {
            com.google.gson.JsonElement root = JsonParser.parseString(json);
            com.google.gson.JsonArray arr = null;
            if (root.isJsonArray()) {
                arr = root.getAsJsonArray();
            } else if (root.isJsonObject()) {
                com.google.gson.JsonObject o = root.getAsJsonObject();
                if (o.has("list") && o.get("list").isJsonArray()) arr = o.getAsJsonArray("list");
                else if (o.has("data") && o.get("data").isJsonObject()) {
                    com.google.gson.JsonObject d = o.getAsJsonObject("data");
                    if (d.has("list") && d.get("list").isJsonArray()) arr = d.getAsJsonArray("list");
                }
            }
            if (arr == null || arr.size() == 0) return;
            com.google.gson.JsonElement first = arr.get(0);
            if (!first.isJsonObject()) return;
            com.google.gson.JsonObject vod = first.getAsJsonObject();
            String from = optStr(vod, "vod_play_from", optStr(vod, "play_from", ""));
            String urlStr = optStr(vod, "vod_play_url", optStr(vod, "play_url", ""));
            if (!TextUtils.isEmpty(urlStr)) {
                String[] flags = TextUtils.isEmpty(from) ? new String[0] : from.split("\\$\\$\\$");
                String[] lines = urlStr.split("\\$\\$\\$");
                LinkedHashMap<String, LineRef> direct = new LinkedHashMap<>();
                LinkedHashMap<String, LineRef> others = new LinkedHashMap<>();
                for (int i = 0; i < lines.length; i++) {
                    String flag = (i < flags.length && !TextUtils.isEmpty(flags[i])) ? flags[i] : ("线路" + i);
                    String firstEp = firstEpisodeUrl(lines[i]);
                    if (TextUtils.isEmpty(firstEp)) continue;
                    if (!isHttp(firstEp) && !allowNonHttp) continue;
                    if (firstEp.contains("127.0.0.1") || firstEp.contains("localhost")) continue;
                    if (firstEp.startsWith("magnet:") || firstEp.startsWith("tvbox-drive://")) continue;
                    if (direct.containsKey(firstEp) || others.containsKey(firstEp)) continue;
                    LineRef ref = new LineRef(flag, firstEp);
                    if (isMediaExt(firstEp)) direct.put(firstEp, ref);
                    else others.put(firstEp, ref);
                }
                for (LineRef r : direct.values()) {
                    if (out.size() >= MAX_URLS_PER_VIDEO) break;
                    out.add(r);
                }
                for (LineRef r : others.values()) {
                    if (out.size() >= MAX_URLS_PER_VIDEO) break;
                    out.add(r);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String optStr(com.google.gson.JsonObject o, String key, String def) {
        try {
            if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
            com.google.gson.JsonElement e = o.get(key);
            return e.isJsonPrimitive() ? e.getAsString() : def;
        } catch (Throwable t) {
            return def;
        }
    }

    // ------------------------------------------------------------------ state helpers

    private void applyState(Movie.Video v, int state) {
        if (v == null) return;
        if (v.probeState == state) return;
        v.probeState = state;
        queueChanged(v);
    }

    private void setStateSilently(Movie.Video v, int state) {
        if (v == null) return;
        if (v.probeState == STATE_UNKNOWN) v.probeState = state;
    }

    private void queueChanged(Movie.Video v) {
        synchronized (changedBuffer) {
            changedBuffer.add(v);
            if (flushScheduled) return;
            flushScheduled = true;
        }
        main.postDelayed(flushRunnable, NOTIFY_BATCH_MS);
    }

    // ------------------------------------------------------------------ URL picking

    /**
     * Collect candidate URLs from a search result: first episode URL of each
     * line (UrlInfo), media-looking URLs first, deduplicated, capped.
     */
    public static List<String> pickProbeUrls(Movie.Video video) {
        List<String> out = new ArrayList<>();
        if (video == null || video.urlBean == null || video.urlBean.infoList == null) return out;
        List<String> direct = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (Movie.Video.UrlBean.UrlInfo info : video.urlBean.infoList) {
            if (info == null || TextUtils.isEmpty(info.urls)) continue;
            String first = firstEpisodeUrl(info.urls);
            if (TextUtils.isEmpty(first)) continue;
            if (!first.startsWith("http://") && !first.startsWith("https://")) continue;
            if (first.contains("127.0.0.1") || first.contains("localhost")) continue;
            if (direct.contains(first) || others.contains(first)) continue;
            if (isMediaExt(first)) direct.add(first);
            else others.add(first);
        }
        for (String u : direct) {
            if (out.size() >= MAX_URLS_PER_VIDEO) break;
            out.add(u);
        }
        for (String u : others) {
            if (out.size() >= MAX_URLS_PER_VIDEO) break;
            out.add(u);
        }
        return out;
    }

    public static String firstEpisodeUrl(String urls) {
        if (TextUtils.isEmpty(urls)) return null;
        String first = urls.split("#")[0];
        if (first == null) return null;
        first = first.trim();
        if (first.startsWith("http://") || first.startsWith("https://")) return first;
        int idx = first.indexOf('$');
        if (idx >= 0 && idx + 1 < first.length()) {
            return first.substring(idx + 1).trim();
        }
        return first;
    }

    // ------------------------------------------------------------------ cache

    private synchronized Integer getCached(String key) {
        long[] v = cache.get(key);
        if (v == null) return null;
        long ttl = v.length > 2 ? v[2] : CACHE_TTL_MS;
        if (System.currentTimeMillis() - v[1] > ttl) {
            cache.remove(key);
            return null;
        }
        return (int) v[0];
    }

    private synchronized void putCached(String key, int state) {
        // UNKNOWN / LOADING must never be cached: a transient timeout or CDN
        // block would otherwise freeze the card as gray (or red) for 10 minutes.
        long ttl = state == STATE_OK ? CACHE_TTL_MS : (state == STATE_FAIL ? FAIL_CACHE_TTL_MS : 0L);
        if (ttl <= 0L) {
            cache.remove(key);
            return;
        }
        cache.put(key, new long[]{state, System.currentTimeMillis(), ttl});
    }

    private synchronized Integer getDetailCached(String key) {
        return getCached("detail:" + key);
    }

    private synchronized void putDetailCached(String key, int state) {
        putCached("detail:" + key, state);
    }

    // ------------------------------------------------------------------ network probe

    private void track(Call call) {
        synchronized (runningCalls) {
            runningCalls.add(call);
        }
    }

    private void untrack(Call call) {
        synchronized (runningCalls) {
            runningCalls.remove(call);
        }
    }

    private Request.Builder applyHeaders(Request.Builder b, Map<String, String> headers) {
        if (headers != null && !headers.isEmpty()) {
            try {
                Headers.Builder hb = new Headers.Builder();
                boolean hasUA = false;
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    if ("user-agent".equalsIgnoreCase(e.getKey())) hasUA = true;
                    hb.add(e.getKey(), e.getValue());
                }
                if (!hasUA) hb.add("User-Agent", UA.random());
                hb.add("Accept", "*/*");
                b.headers(hb.build());
                return b;
            } catch (Throwable ignored) {
            }
        }
        return b.header("User-Agent", UA.random()).header("Accept", "*/*");
    }

    private int doProbe(String url, Map<String, String> headers, boolean direct) {
        boolean inconclusive = false;
        try {
            Request req = applyHeaders(new Request.Builder().url(url).head(), headers).build();
            Call call = client.newCall(req);
            track(call);
            Response resp = null;
            try {
                resp = call.execute();
                if (resp == null) return STATE_UNKNOWN;
                int code = resp.code();
                String ct = lower(resp.header("Content-Type"));
                long len = -1;
                try {
                    if (resp.body() != null) len = resp.body().contentLength();
                } catch (Throwable ignored) {
                }
                if (code == 200 || code == 206) {
                    if (isMediaContentType(ct)) {
                        return len == 0 ? STATE_UNKNOWN : STATE_OK;
                    }
                    if (ct.contains("text/html") || ct.contains("application/json")
                            || ct.contains("text/xml") || ct.contains("application/xml")) {
                        // anti-leech / error page, or just a mislabeled playlist: verify the first bytes
                        return rangeGetProbe(url, headers, direct);
                    }
                    if (ct.isEmpty() || ct.contains("text/plain") || ct.contains("octet-stream")
                            || ct.contains("binary") || ct.contains("download")) {
                        if (isMediaExt(url) && len != 0) return STATE_OK;
                        return rangeGetProbe(url, headers, direct);
                    }
                    return rangeGetProbe(url, headers, direct);
                }
                if (code == 404 || code == 410 || code == 401) return STATE_FAIL;
                // 400 / 403 / 405 / 416 / 5xx: HEAD may be blocked, verify with a tiny GET
                inconclusive = true;
            } finally {
                untrack(call);
                if (resp != null) {
                    try {
                        resp.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            // DNS / connection / SSL / read timeouts are transient: never mark red.
            // some servers just drop HEAD connections: verify with a tiny GET
            inconclusive = true;
        }
        return inconclusive ? rangeGetProbe(url, headers, direct) : STATE_UNKNOWN;
    }

    private int rangeGetProbe(String url, Map<String, String> headers, boolean direct) {
        int r = rangeGet(url, headers, true, direct);
        if (r == RETRY_WITHOUT_RANGE) {
            r = rangeGet(url, headers, false, direct);
        }
        return r == RETRY_WITHOUT_RANGE ? STATE_UNKNOWN : r;
    }

    private static final int RETRY_WITHOUT_RANGE = -2;

    private int rangeGet(String url, Map<String, String> headers, boolean useRange, boolean direct) {
        Response resp = null;
        Call call = null;
        try {
            Request.Builder rb = new Request.Builder().url(url).get();
            if (useRange) rb.header("Range", "bytes=0-" + (SNIFF_BYTES - 1));
            Request req = applyHeaders(rb, headers).build();
            call = client.newCall(req);
            track(call);
            resp = call.execute();
            if (resp == null) return STATE_UNKNOWN;
            int code = resp.code();
            String ct = lower(resp.header("Content-Type"));
            if (code == 416) return useRange ? RETRY_WITHOUT_RANGE : STATE_UNKNOWN;
            // 403 / 405 / 429 / 5xx / timeouts are inconclusive (anti-leech or
            // transient), not confident failures. Only hard 404/410/401 are red.
            if (code != 200 && code != 206) {
                return (code == 404 || code == 410 || code == 401) ? STATE_FAIL : STATE_UNKNOWN;
            }
            byte[] buf = new byte[SNIFF_BYTES];
            int n = 0;
            ResponseBody body = resp.body();
            if (body != null) {
                InputStream in = body.byteStream();
                try {
                    while (n < buf.length) {
                        int r = in.read(buf, n, buf.length - n);
                        if (r <= 0) break;
                        n += r;
                    }
                } finally {
                    try {
                        body.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            return evaluateContent(code, ct, url, buf, n, direct);
        } catch (Throwable t) {
            return STATE_UNKNOWN;
        } finally {
            if (call != null) untrack(call);
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private int evaluateContent(int code, String ct, String url, byte[] b, int n, boolean direct) {
        if (code != 200 && code != 206) {
            return (code == 404 || code == 410 || code == 401) ? STATE_FAIL : STATE_UNKNOWN;
        }
        boolean mediaUrl = isMediaExt(url);
        if (n <= 0) {
            return isMediaContentType(ct) ? STATE_OK : STATE_UNKNOWN;
        }
        if (startsWithM3u8(b, n)) return STATE_OK;
        if (isImageMagic(b, n)) return (mediaUrl || direct) ? STATE_FAIL : STATE_UNKNOWN;
        if (isHtmlOrJson(b, n)) return (mediaUrl || direct) ? STATE_FAIL : STATE_UNKNOWN;
        if (isMediaMagic(b, n)) return STATE_OK;
        if (isMediaContentType(ct)) return STATE_OK;
        // extensionless signed CDN URLs often come back as octet-stream / binary
        if (ct.contains("octet-stream") || ct.contains("binary") || ct.isEmpty()) {
            return STATE_OK;
        }
        return STATE_UNKNOWN;
    }

    // ------------------------------------------------------------------ format sniffing

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase();
    }

    private static boolean isMediaContentType(String ct) {
        if (ct == null || ct.isEmpty()) return false;
        return ct.contains("video/") || ct.contains("audio/") || ct.contains("mpegurl")
                || ct.contains("m3u8") || ct.contains("mp2t") || ct.contains("dash+xml")
                || ct.contains("x-flv") || ct.contains("flash-video") || ct.contains("vnd.ms-asf");
    }

    private static boolean isMediaExt(String url) {
        if (url == null) return false;
        String u = url.toLowerCase();
        int q = u.indexOf('?');
        if (q > 0) u = u.substring(0, q);
        int h = u.indexOf('#');
        if (h > 0) u = u.substring(0, h);
        String[] exts = {".m3u8", ".mp4", ".m4v", ".mkv", ".flv", ".ts", ".webm", ".mov",
                ".avi", ".rmvb", ".rm", ".mpd", ".wmv", ".mpg", ".mpeg", ".3gp", ".f4v"};
        for (String e : exts) {
            if (u.endsWith(e)) return true;
        }
        return false;
    }

    private static boolean startsWithM3u8(byte[] b, int n) {
        int i = 0;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) i = 3;
        while (i < n && (b[i] == ' ' || b[i] == '\n' || b[i] == '\r' || b[i] == '\t')) i++;
        byte[] magic = "#EXTM3U".getBytes();
        if (n - i < magic.length) return false;
        for (int j = 0; j < magic.length; j++) {
            if (b[i + j] != magic[j]) return false;
        }
        return true;
    }

    private static boolean isImageMagic(byte[] b, int n) {
        if (n >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return true;
        if (n >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return true;
        if (n >= 4 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return true;
        if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return true;
        return false;
    }

    private static boolean isHtmlOrJson(byte[] b, int n) {
        int i = 0;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) i = 3;
        while (i < n && (b[i] == ' ' || b[i] == '\n' || b[i] == '\r' || b[i] == '\t')) i++;
        if (i >= n) return false;
        int c = b[i] & 0xFF;
        return c == '<' || c == '{' || c == '[';
    }

    private static boolean isMediaMagic(byte[] b, int n) {
        // MP4 / MOV / M4V: ....ftyp
        if (n >= 8 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return true;
        // MKV / WebM
        if (n >= 4 && (b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45
                && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) return true;
        // FLV
        if (n >= 3 && b[0] == 'F' && b[1] == 'L' && b[2] == 'V') return true;
        // AVI (RIFF; WEBP rejected earlier by isImageMagic)
        if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') return true;
        // RMVB / RM
        if (n >= 4 && b[0] == '.' && b[1] == 'R' && b[2] == 'M' && b[3] == 'F') return true;
        // MPEG-TS sync byte repeats every 188 bytes; a single 0x47 ('G') is
        // not enough (plain text starting with G would be misread as TS).
        if (n >= 188 && (b[0] & 0xFF) == 0x47 && (b[188] & 0xFF) == 0x47) return true;
        return false;
    }
}
