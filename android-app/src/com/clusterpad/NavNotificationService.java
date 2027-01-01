package com.clusterpad;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * First-principles media & universal navigation listener:
 *  1) Universal navigation: captures both known map packages AND any Android
 *     CATEGORY_NAVIGATION notification (auto-hides on removal).
 *  2) Smart Media Classification:
 *     - Video / browser / non-music apps -> zero LRC lookup, shows clean single-line
 *       "▶ <title>" with smooth marquee.
 *     - Music / Bluetooth AVRCP -> strict title+artist LRC match (never shows random
 *       wrong song lyrics for phone videos!), in-memory LRU + disk cache, borderless
 *       3-line floating lyrics with smooth 280ms horizontal marquee.
 *  3) Zero-freeze watchdog: actively re-polls active MediaSessions every 2s so
 *     switching players or Bluetooth AVRCP reconnects never stall lyrics.
 */
public class NavNotificationService extends NotificationListenerService {
    private static final Set<String> NAV_PKGS = new HashSet<>(Arrays.asList(
            "com.autonavi.amapauto", "com.sgmw.psmap", "com.baidu.baidumap",
            "com.baidu.navi", "com.tencent.map", "com.autonavi.minimap",
            "com.amap.auto", "com.google.android.apps.maps"));

    private static final Set<String> VIDEO_PKGS = new HashSet<>(Arrays.asList(
            "tv.danmaku.bili", "com.bilibili.app.in", "com.ss.android.ugc.aweme",
            "com.ss.android.ugc.aweme.lite", "com.smile.gifmaker", "com.kuaishou.nebula",
            "com.google.android.youtube", "com.qiyi.video", "com.qiyi.video.pad",
            "com.tencent.qqlive", "com.youku.phone", "com.hunantv.imgo.activity",
            "com.android.chrome", "org.mozilla.firefox", "com.UCMobile",
            "com.quark.browser", "com.sgmw.lingos.video", "com.mxtech.videoplayer.ad",
            "com.mxtech.videoplayer.pro", "org.videolan.vlc", "com.netflix.mediaclient"));

    private static final Set<String> IGNORED_MEDIA_PKGS = new HashSet<>(Arrays.asList(
            "com.autonavi.amapauto", "com.sgmw.psmap", "com.baidu.baidumap",
            "com.baidu.navi", "com.iflytek.cutefly.speechclient"));

    private static final Pattern LRC_LINE = Pattern.compile("\\[(\\d+):(\\d+(?:[.:]\\d+)?)\\](.*)");

    private final Handler ui = new Handler(Looper.getMainLooper());
    private MediaSessionManager msm;
    private ComponentName cn;
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener = this::attachSessions;
    private MediaController current;
    private String currentPkg = "";
    private final Map<MediaController, MediaController.Callback> attached = new HashMap<>();

    // In-memory LRU cache (32 songs) for <1ms lyric switching
    private final Map<String, LrcData> memLrcCache = Collections.synchronizedMap(
            new LinkedHashMap<String, LrcData>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, LrcData> eldest) {
                    return size() > 32;
                }
            });

    private volatile boolean playing = false;
    private volatile boolean isVideoMode = false;
    private volatile long posBase = 0, wallBase = 0;
    private volatile float speed = 1f;
    private volatile String curKey = "", curTitle = "", curArtist = "";
    private volatile String metaLyric = "";
    private volatile long curDuration = 0;
    private volatile LrcData lrc = LrcData.EMPTY;
    private volatile boolean lrcLoading = false;
    private volatile long lastStateCallbackAt = 0;
    private volatile long lastStateUpdateTime = -1;
    private static volatile boolean styleDirty = true;

    private String lastShownKey = "";
    private long pauseSince = 0;
    private boolean lyricBoxShown = false;
    private String curLineShown = "", lastMarqueeDisp = "";
    private int marqueeOffset = 0;
    private long marqueeNextAt = 0;
    private boolean ticking = false;
    private int tickCount = 0;

    public static final String KEY_LYRIC_MODE = "lyric_display_mode"; // "both" | "native" | "overlay"
    public static final String KEY_SUBPAGE_TRIP = "subpage_trip_enabled";

    private static volatile boolean listenerConnected = false;
    public static boolean isListenerConnected() { return listenerConnected; }
    private long lastProgSentAt = 0;

    public static void syncSubpageConfig(Context ctx) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        String mode = sp.getString(KEY_LYRIC_MODE, "both");
        boolean lyricOn = !"overlay".equals(mode);
        boolean tripOn = sp.getBoolean(KEY_SUBPAGE_TRIP, true);
        boolean hideGlobal = "native".equals(mode);
        int flags = (lyricOn ? 1 : 0) | (tripOn ? 2 : 0);
        Protocol.Sender s = Protocol.fromPrefs(ctx);
        s.send(Protocol.subpageConfig(flags, hideGlobal));
        if (hideGlobal) {
            s.send(Protocol.setVisible(Protocol.ID_LYRIC_BOX, false));
        }
    }

    /** Last lyric lines pushed to the cluster, for the live preview. */
    private static volatile String lastPrev2 = "", lastPrev = "", lastCur = "", lastNext = "", lastNext2 = "";
    /** 9-line window: indices 0..8 = offsets -4..+4 around the current line. */
    private static volatile String[] lastWindow = new String[]{"", "", "", "", "", "", "", "", ""};
    private static volatile long lastLyricAt = 0;
    /** Legacy 5-line view: [prev2, prev, cur, next, next2]. */
    public static String[] lastLyricLines() {
        return new String[]{lastPrev2, lastPrev, lastCur, lastNext, lastNext2};
    }
    /** Full 9-line window: [prev4, prev3, prev2, prev, cur, next, next2, next3, next4]. */
    public static String[] lastLyricWindow() {
        String[] w = lastWindow;
        return w == null ? new String[]{"", "", "", "", "", "", "", "", ""} : w.clone();
    }
    public static long lastLyricAt() { return lastLyricAt; }

    private final java.util.concurrent.ExecutorService lrcExec =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "clusterpad-lrc");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.ExecutorService artExec =
            java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "clusterpad-art");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.atomic.AtomicInteger lrcGen = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger artGen = new java.util.concurrent.atomic.AtomicInteger();

    private void slog(String m) { AppLog.log(this, "MEDIA", m); }

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            (sp, key) -> {
                if (ThemeState.KEY_BT_LYRICS.equals(key)) {
                    if (!sp.getBoolean(ThemeState.KEY_BT_LYRICS, true)) hideLyricBox();
                } else if (KEY_LYRIC_MODE.equals(key) || KEY_SUBPAGE_TRIP.equals(key)) {
                    syncSubpageConfig(this);
                    styleDirty = true;
                    lastShownKey = "";
                    ui.post(this::mediaTick);
                } else if (ThemeState.KEY_THEME.equals(key)
                        || ThemeState.KEY_THEME_AUTO.equals(key)
                        || ThemeState.KEY_THEME_MODE.equals(key)) {
                    styleDirty = true;
                    lastShownKey = ""; // re-apply text colors on theme change
                    ui.post(this::mediaTick);
                } else if (UiStyle.KEY_LYRIC_FIVE.equals(key)
                        || UiStyle.KEY_LYRIC_FONT.equals(key)
                        || UiStyle.KEY_LYRIC_OPACITY.equals(key)
                        || UiStyle.KEY_SHOW_ALBUM.equals(key)) {
                    styleDirty = true;
                    lastShownKey = "";
                    ui.post(() -> {
                        mediaTick();
                        replayMediaMeta(this);
                    });
                } else if ("lyric_choice_ver".equals(key)) {
                    reloadChosenLyric();
                } else if ("lyric_offset_ms".equals(key)) {
                    lastShownKey = "";
                    ui.post(this::mediaTick);
                }
            };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!ticking) return;
            try {
                // Every ~2.8s (35 * 80ms): refresh active sessions & playback state so nothing ever stalls
                if (tickCount++ % 35 == 0) syncTick();
                mediaTick();
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 80);
        }
    };

    public static class LrcData {
        static final LrcData EMPTY = new LrcData(new long[0], new String[0]);
        public final long[] times;
        public final String[] lines;
        LrcData(long[] t, String[] l) { times = t; lines = l; }
        int lineAt(long pos) {
            int lo = 0, hi = times.length - 1, ans = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (times[mid] <= pos) { ans = mid; lo = mid + 1; }
                else hi = mid - 1;
            }
            return ans;
        }
    }

    // ------------------------------------------------------------ lifecycle
    @Override public void onCreate() {
        super.onCreate();
        slog("service onCreate");
        ClusterBridgeService.ensureRunning(this);
        getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(prefListener);
    }

    @Override public void onDestroy() {
        slog("service onDestroy");
        listenerConnected = false;
        ticking = false;
        ui.removeCallbacks(ticker);
        lrcExec.shutdownNow();
        try {
            getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .unregisterOnSharedPreferenceChangeListener(prefListener);
        } catch (Exception ignored) {}
        if (msm != null) {
            try { msm.removeOnActiveSessionsChangedListener(sessionsListener); } catch (Exception ignored) {}
        }
        for (Map.Entry<MediaController, MediaController.Callback> e : attached.entrySet()) {
            try { e.getKey().unregisterCallback(e.getValue()); } catch (Exception ignored) {}
        }
        attached.clear();
        current = null;
        super.onDestroy();
    }

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        listenerConnected = true;
        slog("onListenerConnected");
        try {
            cn = new ComponentName(this, NavNotificationService.class);
            msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            msm.addOnActiveSessionsChangedListener(sessionsListener, cn);
            attachSessions(msm.getActiveSessions(cn));
        } catch (Exception e) {
            slog("init MediaSessionManager 失败: " + e.getMessage());
        }
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (isNavNotification(sbn)) onNotificationPosted(sbn);
                }
            }
        } catch (Throwable ignored) {}
        if (!ticking) {
            ticking = true;
            tickCount = 0;
            ui.post(ticker);
        }
    }

    @Override public void onListenerDisconnected() {
        super.onListenerDisconnected();
        listenerConnected = false;
        slog("onListenerDisconnected -> requestRebind");
        try {
            requestRebind(new ComponentName(this, NavNotificationService.class));
        } catch (Throwable ignored) {}
    }

    private static boolean isVideoPackage(String pkg) {
        if (pkg == null) return false;
        if (VIDEO_PKGS.contains(pkg)) return true;
        String low = pkg.toLowerCase();
        return low.contains("video") || low.contains("youtube") || low.contains("bili")
                || low.contains("douyin") || low.contains("browser") || low.contains("player.tv");
    }

    /**
     * Detect short-video / podcast titles relayed over Bluetooth AVRCP through com.sgmw.lingos.music
     * so we don't waste HTTP requests looking up music lyrics for Douyin/Bilibili clips.
     */
    static boolean looksLikeNonMusicTitle(String title, String artist) {
        if (title == null) return false;
        String t = title.trim();
        if (t.isEmpty()) return false;
        int hashes = 0;
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) == '#') hashes++;
        }
        if (hashes >= 2) return true;
        if (hashes == 1 && t.length() >= 14) return true;
        if (t.length() >= 28 && (t.contains("，") || t.contains("。") || t.contains("？") || t.contains("?"))) {
            return true;
        }
        return t.contains("？") && t.length() >= 14 && (t.contains("“") || t.contains("”") || t.contains("哪些") || t.contains("为什么") || t.contains("如何"));
    }

    private static int mediaPriority(String pkg) {
        if (pkg == null) return 0;
        if ("com.sgmw.lingos.music".equals(pkg)) return 3;
        if ("com.android.bluetooth".equals(pkg)) return 1;
        String low = pkg.toLowerCase(Locale.ROOT);
        if (low.contains("music") || low.contains("kugou") || low.contains("qqmusic")
                || low.contains("netease") || low.contains("qitune")) return 2;
        return 0;
    }

    private void attachSessions(List<MediaController> sessions) {
        if (sessions == null) return;
        final List<MediaController> alive = new ArrayList<>();
        MediaController bestPlaying = null;
        int bestPrio = -1;
        MediaController bestAny = null;
        for (MediaController c : sessions) {
            String pkg = c.getPackageName();
            if (IGNORED_MEDIA_PKGS.contains(pkg)) continue;
            alive.add(c);
            if (!attached.containsKey(c)) {
                MediaController.Callback cb = new MediaController.Callback() {
                    @Override public void onMetadataChanged(MediaMetadata md) {
                        if (sameToken(c, current)) handleMeta(md, c.getPackageName());
                    }
                    @Override public void onPlaybackStateChanged(PlaybackState st) {
                        if (sameToken(c, current)) handleState(st);
                        else if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                            // Defer to the stable session chooser; never fight a playing current session.
                            ui.postDelayed(() -> {
                                if (current == null || !playing) syncTick();
                            }, 150);
                        }
                    }
                };
                attached.put(c, cb);
                try { c.registerCallback(cb, ui); } catch (Exception ignored) {}
            }
            PlaybackState ps = c.getPlaybackState();
            if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                int prio = mediaPriority(pkg);
                if (bestPlaying == null || prio > bestPrio) {
                    bestPlaying = c;
                    bestPrio = prio;
                }
            }
            if (bestAny == null) bestAny = c;
        }

        List<MediaController> dead = new ArrayList<>();
        for (MediaController c : attached.keySet()) if (!alive.contains(c)) dead.add(c);
        for (MediaController c : dead) {
            MediaController.Callback cb = attached.remove(c);
            try { c.unregisterCallback(cb); } catch (Exception ignored) {}
        }

        boolean curAlive = current != null && alive.contains(current);
        boolean curPlaying = false;
        if (curAlive) {
            PlaybackState cs = current.getPlaybackState();
            curPlaying = cs != null && cs.getState() == PlaybackState.STATE_PLAYING;
        }
        MediaController chosen;
        if (curAlive && curPlaying) {
            // Keep the current playing session unless a clearly higher-priority player takes over
            // (local music > third-party music > Bluetooth AVRCP mirror).
            if (bestPlaying != null
                    && mediaPriority(bestPlaying.getPackageName()) > mediaPriority(current.getPackageName())) {
                chosen = bestPlaying;
            } else {
                chosen = current;
            }
        } else if (bestPlaying != null) {
            chosen = bestPlaying;
        } else if (curAlive) {
            chosen = current;
        } else {
            chosen = bestAny;
        }
        if (chosen == null) {
            if (current != null && !alive.contains(current)) { current = null; currentPkg = ""; }
        } else if (chosen != current) {
            if (sameSessionContent(chosen, current)) {
                // Same player + same metadata (MediaController object was recreated): keep state.
                current = chosen;
                currentPkg = chosen.getPackageName() == null ? "" : chosen.getPackageName();
                isVideoMode = isVideoPackage(currentPkg);
                try {
                    MediaMetadata md = chosen.getMetadata();
                    if (md != null) handleMeta(md, currentPkg);
                    PlaybackState st = chosen.getPlaybackState();
                    if (st != null) handleState(st);
                } catch (Throwable ignored) {}
            } else {
                switchToSession(chosen);
            }
        }
        if (!ticking) {
            ticking = true;
            tickCount = 0;
            ui.post(ticker);
        }
    }

    private static String metaSig(MediaController c) {
        try {
            MediaMetadata md = c.getMetadata();
            if (md == null) return "";
            return s(md.getText(MediaMetadata.METADATA_KEY_TITLE)) + "|" + s(md.getText(MediaMetadata.METADATA_KEY_ARTIST));
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean sameToken(MediaController a, MediaController b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        try {
            return a.getSessionToken().equals(b.getSessionToken());
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean sameSessionContent(MediaController a, MediaController b) {
        if (a == null || b == null) return false;
        String pa = a.getPackageName(), pb = b.getPackageName();
        if (pa == null || !pa.equals(pb)) return false;
        String sa = metaSig(a), sb = metaSig(b);
        if (sa.isEmpty() || sb.isEmpty()) return true;
        return sa.equals(sb);
    }

    private void switchToSession(MediaController c) {
        current = c;
        currentPkg = c.getPackageName() == null ? "" : c.getPackageName();
        isVideoMode = isVideoPackage(currentPkg);
        slog("切换媒体会话: " + currentPkg + (isVideoMode ? " [视频模式]" : " [音乐模式]"));
        lastShownKey = "";
        pauseSince = 0;
        handleMeta(c.getMetadata(), currentPkg);
        handleState(c.getPlaybackState());
    }

    // ------------------------------------------------------------ periodic watchdog
    private void syncTick() {
        // Always re-poll active sessions even if current != null (prevents stale/paused session lockup)
        if (msm != null && cn != null) {
            try {
                List<MediaController> list = msm.getActiveSessions(cn);
                if (list != null) attachSessions(list);
            } catch (Exception ignored) {}
        }
        // Proactive playback state & metadata refresh if callbacks went quiet (BT AVRCP quirk)
        if (current != null && SystemClock.uptimeMillis() - lastStateCallbackAt > 4000) {
            try {
                PlaybackState st = current.getPlaybackState();
                if (st != null) handleState(st);
                MediaMetadata md = current.getMetadata();
                if (md != null) handleMeta(md, currentPkg);
            } catch (Exception ignored) {}
        }
    }

    private boolean btEnabled() {
        return getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getBoolean(ThemeState.KEY_BT_LYRICS, true);
    }

    private static boolean isCreditLine(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        String low = t.toLowerCase();
        String[] prefixes = {"作词", "作曲", "编曲", "制作人", "词：", "曲：", "词:", "曲:",
                "混音", "母带", "录音", "和声", "吉他", "贝斯", "出品", "监制", "发行",
                "企划", "统筹", "音乐总监", "版权", "本歌曲来自", "网易云音乐特别企划", "特别企划",
                "op:", "op：", "sp:", "sp：", "isrc", "produced", "written", "composed",
                "arranged", "lyrics", "lyricist", "composer", "arranger", "producer",
                "mixing", "mastering", "mix by", "mixed by", "master by", "mastered by",
                "recorded by", "beat by", "prod."};
        for (String x : prefixes) if (low.startsWith(x)) return true;
        return low.contains("网易云音乐特别企划") || low.contains("本歌曲来自");
    }

    private static String cleanSongTitle(String s) {
        if (s == null) return "";
        return s.replace("\uD83C\uDD74", "").trim();
    }

    private static String stripParen(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s*[(（\\[【].*?[)）\\]】]", "").trim();
    }

    private static String normLine(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(Character.toLowerCase(c));
            else if (c > 0x2E7F) b.append(c);
        }
        return b.toString();
    }

    private static int findLine(String[] lines, String target) {
        String want = normLine(target);
        if (want.isEmpty()) return -1;
        int best = -1;
        for (int i = 0; i < lines.length; i++) {
            String n = normLine(lines[i]);
            if (n.equals(want)) return i;
            if (!n.isEmpty() && (n.contains(want) || want.contains(n))) {
                if (best < 0) best = i;
            }
        }
        return best;
    }

    private void mediaTick() {
        if (current == null || !btEnabled()) {
            if (lyricBoxShown) hideLyricBox();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!playing) {
            if (pauseSince == 0) pauseSince = now;
            if (now - pauseSince > 5000 && lyricBoxShown) hideLyricBox();
            return;
        }
        pauseSince = 0;

        // Video mode or no verified LRC -> clean single-line "▶ Title"
        LrcData data = lrc;
        if (isVideoMode || data.lines.length == 0) {
            String shortTitle = formatDisplayTitle(curTitle);
            String line;
            if (isVideoMode) {
                line = shortTitle.isEmpty() ? "" : ("▶ " + shortTitle);
            } else {
                line = !metaLyric.isEmpty() ? metaLyric : (shortTitle.isEmpty() ? "" : ("▶ " + shortTitle));
            }
            if (line.isEmpty()) return;
            String sig = "||" + line + "||";
            if (!sig.equals(lastShownKey) || !lyricBoxShown || styleDirty) {
                lastShownKey = sig;
                lastWindow = new String[]{"", "", "", "", line, "", "", "", ""};
                showLyrics("", "", line, "", "");
            }
        } else {
            int offset = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .getInt("lyric_offset_ms", 0);
            long pos = Math.max(0, posBase + (long) ((now - wallBase) * speed) + offset);
            int idx = data.lineAt(pos);
            if (!metaLyric.isEmpty()) {
                int m = findLine(data.lines, metaLyric);
                if (m >= 0) idx = m;
            }
            if (idx < 0) idx = 0;
            String prev2 = idx > 1 ? data.lines[idx - 2] : "";
            String prev = idx > 0 ? data.lines[idx - 1] : "";
            String cur = idx < data.lines.length ? data.lines[idx] : "";
            String next = (idx + 1 < data.lines.length) ? data.lines[idx + 1] : "";
            String next2 = (idx + 2 < data.lines.length) ? data.lines[idx + 2] : "";
            if (!metaLyric.isEmpty()) cur = metaLyric;
            String sig = prev2 + "|" + prev + "|" + cur + "|" + next + "|" + next2;
            if (!sig.equals(lastShownKey) || !lyricBoxShown || styleDirty) {
                lastShownKey = sig;
                String[] win = new String[9];
                for (int k = 0; k < 9; k++) {
                    int j = idx + k - 4;
                    win[k] = (j >= 0 && j < data.lines.length) ? data.lines[j] : "";
                }
                if (!metaLyric.isEmpty()) win[4] = metaLyric;
                lastWindow = win;
                showLyrics(prev2, prev, cur, next, next2);
            }
        }
        if (now - lastProgSentAt >= 1000L) {
            lastProgSentAt = now;
            long posMs = Math.max(0L, posBase + (long) ((now - wallBase) * speed));
            long durMs = Math.max(0L, curDuration);
            int pm = durMs > 0 ? (int) Math.min(1000L, (posMs * 1000L) / durMs) : 0;
            int ps = (int) Math.min(65535L, posMs / 1000L);
            int ds = (int) Math.min(65535L, durMs / 1000L);
            lastLyricPermille = pm;
            lastLyricPosSec = ps;
            lastLyricDurSec = ds;
            Cpv5Transport.get().markDirty();
            if (ReverseChannel.get().supportsNativeSubpages()) {
                Protocol.fromPrefs(this).send(Protocol.lyricProgress(pm, ps, ds));
            }
        }
        runMarquee(now);
    }

    private double maxUnitsFor(int widthPx, int fontPx) {
        // Reserve ~14% margin so AWTK never clips the right edge or wraps onto a second line
        return Math.max(8.0, (widthPx * 0.86) / Math.max(10, fontPx));
    }

    private static double unitOf(char c) {
        if (c == ' ') return 0.34;
        if (c > 0x2E7F) return 1.0;
        if (c >= 'A' && c <= 'Z') return 0.68;
        return 0.56;
    }

    private static double textUnits(String s) {
        double u = 0;
        if (s == null) return 0;
        for (int i = 0; i < s.length(); i++) u += unitOf(s.charAt(i));
        return u;
    }

    private static String clipSingleLine(String s, double maxUnits) {
        if (s == null || s.isEmpty()) return "";
        if (textUnits(s) <= maxUnits) return s;
        StringBuilder sb = new StringBuilder();
        double u = 0;
        double limit = Math.max(4.0, maxUnits - 1.0);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            double cw = unitOf(c);
            if (u + cw > limit) break;
            sb.append(c);
            u += cw;
        }
        return sb.toString().trim() + "…";
    }

    private static String marqueeSlice(String s, int startChar, double maxUnits) {
        if (s == null || s.isEmpty()) return "";
        if (textUnits(s) <= maxUnits) return s;
        String loop = s + "     ";
        int n = loop.length();
        int st = ((startChar % n) + n) % n;
        StringBuilder sb = new StringBuilder();
        double u = 0;
        for (int k = 0; k < n; k++) {
            char c = loop.charAt((st + k) % n);
            double cw = unitOf(c);
            if (u + cw > maxUnits) break;
            sb.append(c);
            u += cw;
        }
        return sb.toString();
    }

    private void runMarquee(long now) {
        if (!lyricBoxShown || curLineShown.isEmpty()) return;
        int curW = UiStyle.geometry(this, Protocol.ID_LYRIC2)[2];
        double curMax = maxUnitsFor(curW, UiStyle.lyricFont(this));
        if (textUnits(curLineShown) <= curMax) return;
        if (now < marqueeNextAt) return;
        marqueeOffset++;
        String disp = marqueeSlice(curLineShown, marqueeOffset, curMax);
        marqueeNextAt = now + 180; // silky-smooth horizontal scrolling
        if (!disp.equals(lastMarqueeDisp)) {
            lastMarqueeDisp = disp;
            java.util.List<byte[]> mf = new java.util.ArrayList<>(2);
            mf.add(Protocol.setText(Protocol.ID_LYRIC2, disp));
            mf.add(Protocol.setVisible(Protocol.ID_LYRIC2B, false));
            Protocol.fromPrefs(this).sendAll(mf);
        }
    }

    private void showLyrics(String prev2, String prev, String cur, String next, String next2) {
        boolean five = UiStyle.lyricLines(this) == 5;
        int curW = UiStyle.geometry(this, Protocol.ID_LYRIC2)[2];
        int sideW = UiStyle.geometry(this, Protocol.ID_LYRIC1)[2];
        int farW = UiStyle.geometry(this, Protocol.ID_LYRIC4)[2];
        double curMax = maxUnitsFor(curW, UiStyle.lyricFont(this));
        double sideMax = maxUnitsFor(sideW, UiStyle.lyricSideFont(this));
        double farMax = maxUnitsFor(farW, UiStyle.lyricFarFont(this));

        prev2 = five ? clipSingleLine(prev2 == null ? "" : prev2, farMax) : "";
        prev = clipSingleLine(prev == null ? "" : prev, sideMax);
        cur = cur == null ? "" : cur;
        next = clipSingleLine(next == null ? "" : next, sideMax);
        next2 = five ? clipSingleLine(next2 == null ? "" : next2, farMax) : "";

        curLineShown = cur;
        lastPrev2 = prev2; lastPrev = prev; lastCur = cur; lastNext = next; lastNext2 = next2;
        lastLyricAt = SystemClock.elapsedRealtime();
        marqueeOffset = 0;
        lastMarqueeDisp = marqueeSlice(cur, 0, curMax);
        marqueeNextAt = SystemClock.elapsedRealtime() + 500;
        Protocol.Sender s = Protocol.fromPrefs(this);
        List<byte[]> f = new ArrayList<>();
        // Only send full style/geometry/color frames on first show or style/theme change;
        // normal lyric line transitions send ONLY the 5 compact text frames for zero stutter!
        boolean needStyle = styleDirty || !lyricBoxShown;
        if (needStyle) {
            styleDirty = false;
            ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(this));
            f.addAll(UiStyle.lyricStyleFrames(this));
            f.add(Protocol.setColor(Protocol.ID_LYRIC1, p.lyricOth));
            f.add(Protocol.setColor(Protocol.ID_LYRIC2, p.lyricCur));
            f.add(Protocol.setColor(Protocol.ID_LYRIC2B, p.lyricCur));
            f.add(Protocol.setColor(Protocol.ID_LYRIC3, p.lyricOth));
            f.add(Protocol.setColor(Protocol.ID_LYRIC4, p.lyricOth));
            f.add(Protocol.setColor(Protocol.ID_LYRIC5, p.lyricOth));
        }
        f.add(Protocol.setText(Protocol.ID_LYRIC4, prev2));
        f.add(Protocol.setText(Protocol.ID_LYRIC1, prev));
        f.add(Protocol.setText(Protocol.ID_LYRIC2, lastMarqueeDisp));
        f.add(Protocol.setText(Protocol.ID_LYRIC2B, ""));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC2B, false));
        f.add(Protocol.setText(Protocol.ID_LYRIC3, next));
        f.add(Protocol.setText(Protocol.ID_LYRIC5, next2));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC_BOX, true));
        lyricBoxShown = true;
        if (needStyle) s.sendAllForce(f);
        else s.sendAll(f);
    }

    private void hideLyricBox() {
        if (!lyricBoxShown) return;
        lyricBoxShown = false;
        styleDirty = true;
        lastShownKey = "";
        curLineShown = "";
        lastMarqueeDisp = "";
        lastPrev2 = lastPrev = lastCur = lastNext = lastNext2 = "";
        lastWindow = new String[]{"", "", "", "", "", "", "", "", ""};
        lastLyricAt = 0;
        Protocol.fromPrefs(this).send(Protocol.setVisible(Protocol.ID_LYRIC_BOX, false));
    }

    /** Push a sample lyric layout so the user can verify fonts/positions on the cluster. */
    public static void sendTestLyric(Context ctx) {
        if (ctx == null) return;
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(ctx));
        List<byte[]> f = new ArrayList<>();
        f.addAll(UiStyle.lyricStyleFrames(ctx));
        f.add(Protocol.setColor(Protocol.ID_LYRIC1, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2B, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC3, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC4, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC5, p.lyricOth));
        String[] s = {"上一句的上一句", "上一句歌词", "当前这一句歌词", "下一句歌词", "下一句的下一句"};
        f.add(Protocol.setText(Protocol.ID_LYRIC4, s[0]));
        f.add(Protocol.setText(Protocol.ID_LYRIC1, s[1]));
        f.add(Protocol.setText(Protocol.ID_LYRIC2, s[2]));
        f.add(Protocol.setText(Protocol.ID_LYRIC2B, ""));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC2B, false));
        f.add(Protocol.setText(Protocol.ID_LYRIC3, s[3]));
        f.add(Protocol.setText(Protocol.ID_LYRIC5, s[4]));
        f.add(Protocol.setVisible(Protocol.ID_LYRIC_BOX, true));
        lastPrev2 = s[0]; lastPrev = s[1]; lastCur = s[2]; lastNext = s[3]; lastNext2 = s[4];
        lastWindow = new String[]{"", "", s[0], s[1], s[2], s[3], s[4], "", ""};
        lastLyricAt = SystemClock.elapsedRealtime();
        Protocol.fromPrefs(ctx).sendAllForce(f);
    }

    // ------------------------------------------------------------ media session
    private static String s(CharSequence cs) { return cs == null ? "" : cs.toString().trim(); }

    private void handleMeta(MediaMetadata md, String pkg) {
        if (md == null) return;
        String t = s(md.getText(MediaMetadata.METADATA_KEY_TITLE));
        String a = s(md.getText(MediaMetadata.METADATA_KEY_ARTIST));
        if (t.isEmpty() && md.getDescription() != null) {
            t = s(md.getDescription().getTitle());
            if (a.isEmpty()) a = s(md.getDescription().getSubtitle());
        }
        if (t.isEmpty()) return;
        long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);

        boolean video = isVideoPackage(pkg) || looksLikeNonMusicTitle(t, a);
        isVideoMode = video;

        if (!video && a.isEmpty() && isCreditLine(t)) {
            return; // Skip standalone songwriter credit frames relayed over BT AVRCP
        }

        String song, singer;
        boolean slash = !video && a.contains("/");
        if (slash) {
            String prevSong = curTitle == null ? "" : curTitle.trim();
            String normA = normLine(a), normPrev = normLine(prevSong);
            if (!prevSong.isEmpty() && !normPrev.isEmpty() && normA.contains(normPrev)) {
                // The artist field keeps the "artist/album" form while the title carries the
                // live lyric line; keep the already identified song to avoid resetting lyrics.
                song = prevSong;
                int idx = a.indexOf(prevSong);
                String pre = idx > 0 ? a.substring(0, idx) : "";
                pre = pre.replaceAll("[/\\s]+$", "").trim();
                singer = pre.isEmpty() ? a : pre;
            } else {
                int k = a.lastIndexOf('/');
                singer = a.substring(0, k).trim();
                song = a.substring(k + 1).trim();
            }
        } else {
            song = t;
            singer = a;
        }
        String id = (video ? "V|" : "M|") + singer + "|" + song;
        boolean durChanged = dur > 2000 && curDuration > 2000 && Math.abs(dur - curDuration) > 1500;
        boolean newSong = !id.equals(curKey) || durChanged;
        if (!newSong) {
            if (slash) {
                if (curDuration <= 0 && dur > 0) curDuration = dur;
                if (!t.equals(song) && !isCreditLine(t) && !t.equals(metaLyric)) {
                    metaLyric = t;
                    lastShownKey = "";
                }
            }
            return;
        }
        if (dur > 0) curDuration = dur;
        curKey = id;
        curTitle = song;
        curArtist = singer;
        metaLyric = (slash && !t.equals(song) && !isCreditLine(t)) ? t : "";
        lastShownKey = "";
        pushSongMetaAndAlbumArt(md, song, singer);

        if (video) {
            lrc = LrcData.EMPTY;
            lrcLoading = false;
            slog("视频播放: " + song + " (" + pkg + ")");
            return;
        }

        // Check in-memory LRU cache first (<1ms)
        LrcData cached = memLrcCache.get(id);
        if (cached != null) {
            lrc = cached;
            lrcLoading = false;
            slog("歌词命中内存缓存: " + song + " lines=" + cached.lines.length);
            return;
        }

        slog("切歌: " + song + " - " + singer + " (" + pkg + ")");
        getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE).edit()
                .putString("current_song_key", id)
                .putString("current_song_title", song)
                .putString("current_song_artist", singer)
                .putLong("current_song_duration", curDuration).apply();
        lrc = LrcData.EMPTY;
        lrcLoading = true;
        final String title = cleanSongTitle(song), artist = singer, key = id;
        final long durSnap = curDuration;
        final int gen = lrcGen.incrementAndGet();
        lrcExec.submit(() -> {
            if (gen != lrcGen.get()) return;
            SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(LyricProviders.prefKey(key), null);
            boolean chosen = raw != null && !raw.trim().isEmpty();
            boolean fromDisk = false;
            if (!chosen) {
                raw = LrcCache.get(getApplicationContext(), key);
                fromDisk = raw != null;
            }
            if (raw == null && gen == lrcGen.get()) {
                raw = LyricProviders.fetchBest(title, artist, durSnap);
                // Fallback if Bluetooth AVRCP stuffed "artist/song" into artist field
                if ((raw == null || raw.isEmpty()) && artist.contains("/") && gen == lrcGen.get()) {
                    int k = artist.lastIndexOf('/');
                    String fbArtist = artist.substring(0, k).trim();
                    String fbTitle = artist.substring(k + 1).trim();
                    if (!fbTitle.isEmpty()) {
                        raw = LyricProviders.fetchBest(fbTitle, fbArtist, durSnap);
                    }
                }
                if (raw != null && !raw.isEmpty()) LrcCache.put(getApplicationContext(), key, raw);
            }
            if (gen != lrcGen.get()) return;
            final LrcData parsed = (raw == null || raw.isEmpty()) ? LrcData.EMPTY : parseLrc(raw);
            if (parsed.lines.length > 0) memLrcCache.put(key, parsed);
            final boolean fChosen = chosen, fDisk = fromDisk;
            ui.post(() -> {
                if (gen == lrcGen.get() && key.equals(curKey)) {
                    lrc = parsed;
                    lrcLoading = false;
                    lastShownKey = "";
                    slog("歌词加载: " + title + " (" + (fChosen ? "chosen" : fDisk ? "disk" : "net") + ") lines=" + parsed.lines.length);
                }
            });
        });
    }

    private void handleState(PlaybackState st) {
        if (st == null) return;
        long nowEl = SystemClock.elapsedRealtime();
        lastStateCallbackAt = SystemClock.uptimeMillis();
        boolean wasPlaying = playing;
        boolean nowPlaying = st.getState() == PlaybackState.STATE_PLAYING;
        float spd = st.getPlaybackSpeed() > 0 ? st.getPlaybackSpeed() : 1f;
        long upd = st.getLastPositionUpdateTime();
        long reported = Math.max(0L, st.getPosition());
        long realPos = reported;
        if (nowPlaying && upd > 0 && nowEl > upd) {
            realPos += (long) ((nowEl - upd) * spd);
        }
        // If we are polling the exact same stale PlaybackState snapshot while playing,
        // keep our smoothly extrapolated clock instead of jumping backwards!
        if (wasPlaying && nowPlaying && upd > 0 && upd == lastStateUpdateTime && wallBase > 0) {
            long est = posBase + (long) ((nowEl - wallBase) * speed);
            if (Math.abs(realPos - est) < 2500L) {
                speed = spd;
                pauseSince = 0;
                return;
            }
        }
        lastStateUpdateTime = upd;
        playing = nowPlaying;
        posBase = realPos;
        wallBase = nowEl;
        speed = spd;
        if (nowPlaying) pauseSince = 0;
    }

    private void reloadChosenLyric() {
        final String key = curKey;
        if (key == null || key.isEmpty()) return;
        SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString(LyricProviders.prefKey(key), null);
        if (raw != null && !raw.trim().isEmpty()) {
            lrcGen.incrementAndGet();
            LrcData parsed = parseLrc(raw);
            lrc = parsed;
            lrcLoading = false;
            lastShownKey = "";
            if (parsed.lines.length > 0) memLrcCache.put(key, parsed);
            slog("应用已选歌词 lines=" + parsed.lines.length);
            return;
        }
        // Cleared manual choice: re-run automatic lookup.
        lrc = LrcData.EMPTY;
        lrcLoading = true;
        lastShownKey = "";
        final String title = cleanSongTitle(curTitle), artist = curArtist;
        final long durSnap = curDuration;
        final int gen = lrcGen.incrementAndGet();
        lrcExec.submit(() -> {
            if (gen != lrcGen.get()) return;
            String fresh = LyricProviders.fetchBest(title, artist, durSnap);
            if (fresh != null && !fresh.isEmpty()) LrcCache.put(getApplicationContext(), key, fresh);
            if (gen != lrcGen.get()) return;
            final LrcData parsed = (fresh == null || fresh.isEmpty()) ? LrcData.EMPTY : parseLrc(fresh);
            if (parsed.lines.length > 0) memLrcCache.put(key, parsed);
            ui.post(() -> {
                if (gen == lrcGen.get() && key.equals(curKey)) {
                    lrc = parsed;
                    lrcLoading = false;
                    lastShownKey = "";
                    slog("恢复自动歌词 lines=" + parsed.lines.length);
                }
            });
        });
    }

    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern LRC_OFFSET_TAG = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern LRC_HTML_TAG = Pattern.compile("<[^>]{1,32}>");
    private static final int LRC_MAX_LINES = 240;

    /** Pure-Java multi-timestamp LRC parser (handles [00:12.00][00:45.00]Chorus and [offset:±ms]). */
    public static LrcData parseLrc(String text) {
        if (text == null || text.isEmpty()) return new LrcData(new long[0], new String[0]);
        String src = text.replace("\uFEFF", "");
        long offsetMs = 0L;
        Matcher om = LRC_OFFSET_TAG.matcher(src);
        if (om.find()) {
            try { offsetMs = Long.parseLong(om.group(1)); } catch (Exception ignored) {}
        }
        List<long[]> ts = new ArrayList<>();
        List<String> ls = new ArrayList<>();
        for (String raw : src.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher m = LRC_TAG.matcher(line);
            List<Long> times = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                if (m.start() > lastEnd && !line.substring(lastEnd, m.start()).trim().isEmpty()) {
                    break;
                }
                long minutes = Long.parseLong(m.group(1));
                long seconds = Long.parseLong(m.group(2));
                if (seconds < 0 || seconds > 59) { lastEnd = m.end(); continue; }
                String frac = m.group(3);
                long millis = 0L;
                if (frac != null && !frac.isEmpty()) {
                    long f = Long.parseLong(frac);
                    if (frac.length() == 1) millis = f * 100L;
                    else if (frac.length() == 2) millis = f * 10L;
                    else millis = Long.parseLong(frac.substring(0, 3));
                }
                long ms = Math.max(0L, minutes * 60000L + seconds * 1000L + millis - offsetMs);
                times.add(ms);
                lastEnd = m.end();
            }
            if (times.isEmpty()) continue;
            String body = line.substring(lastEnd).trim();
            body = LRC_HTML_TAG.matcher(body).replaceAll("");
            body = decodeLrcEntities(body).replaceAll("\\s+", " ").trim();
            if (body.length() > 96) body = body.substring(0, 96);
            if (body.isEmpty() || isCreditLine(body)) continue;
            for (long ms : times) {
                ts.add(new long[]{ms});
                ls.add(body);
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < ts.size(); i++) order.add(i);
        Collections.sort(order, (x, y) -> Long.compare(ts.get(x)[0], ts.get(y)[0]));
        int n = Math.min(order.size(), LRC_MAX_LINES);
        long[] tt = new long[n];
        String[] ss = new String[n];
        for (int i = 0; i < n; i++) {
            int j = order.get(i);
            tt[i] = ts.get(j)[0];
            ss[i] = ls.get(j);
        }
        return new LrcData(tt, ss);
    }

    private static String decodeLrcEntities(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        return s.replace("&apos;", "'").replace("&#39;", "'")
                .replace("&quot;", "\"").replace("&#34;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&nbsp;", " ").replace("&amp;", "&");
    }

    // ------------------------------------------------------------ universal navigation notifications
    private static boolean isNavNotification(StatusBarNotification sbn) {
        if (sbn == null) return false;
        String pkg = sbn.getPackageName();
        if (pkg == null || "android".equals(pkg) || "com.android.systemui".equals(pkg) || "com.clusterpad".equals(pkg)) {
            return false;
        }
        if (NAV_PKGS.contains(pkg)) return true;
        String low = pkg.toLowerCase(Locale.ROOT);
        if (low.contains("autonavi") || low.contains("amap") || low.contains("psmap") || low.contains("naviauto")) return true;
        Notification n = sbn.getNotification();
        return n != null && Notification.CATEGORY_NAVIGATION.equals(n.category);
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (!isNavNotification(sbn)) return;
        SharedPreferences sp = getSharedPreferences(ThemeState.PREFS, MODE_PRIVATE);
        if (!sp.getBoolean(ThemeState.KEY_AMAP_NAV, true)) return;
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        android.os.Bundle e = n.extras;
        StringBuilder sb = new StringBuilder();
        Object title = e.getCharSequence(Notification.EXTRA_TITLE);
        Object text = e.getCharSequence(Notification.EXTRA_TEXT);
        Object big = e.getCharSequence(Notification.EXTRA_BIG_TEXT);
        Object sub = e.getCharSequence(Notification.EXTRA_SUB_TEXT);
        if (title != null) sb.append(title);
        if (text != null && !text.toString().equals(String.valueOf(title))) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(text);
        }
        if (big != null && !big.toString().contentEquals(sb)) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(big);
        }
        if (sub != null && !sub.toString().isEmpty() && !sb.toString().contains(sub.toString())) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(sub);
        }
        // Extract text from custom RemoteViews when map apps (Amap Auto / Baidu) use custom nav notification layouts!
        if (sb.length() < 4) {
            String rv = extractRemoteViewsText(n.bigContentView != null ? n.bigContentView : n.contentView);
            if (!rv.isEmpty()) {
                if (sb.length() > 0) sb.append(" ");
                sb.append(rv);
            }
        }
        String msg = sb.toString().trim();
        if (NavController.isIgnoredStatusNotification(msg)) return;
        NavController.applyNotification(this, msg);
    }

    private String extractRemoteViewsText(android.widget.RemoteViews rv) {
        if (rv == null) return "";
        try {
            android.view.View v = rv.apply(this, new android.widget.FrameLayout(this));
            StringBuilder out = new StringBuilder();
            collectViewTexts(v, out);
            return out.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void collectViewTexts(android.view.View v, StringBuilder out) {
        if (v == null || out.length() > 240) return;
        if (v instanceof android.widget.TextView) {
            CharSequence cs = ((android.widget.TextView) v).getText();
            if (cs != null) {
                String t = cs.toString().trim();
                if (!t.isEmpty() && t.length() <= 60 && !out.toString().contains(t)) {
                    if (out.length() > 0) out.append(" ");
                    out.append(t);
                }
            }
        } else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) collectViewTexts(vg.getChildAt(i), out);
        }
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        if (isNavNotification(sbn)) {
            NavController.clearSource(this, NavController.SRC_NOTIF, "通知移除");
        }
    }

    private static volatile int lastAlbumHash = 0;
    private static volatile android.graphics.Bitmap lastAlbumThumb = null;
    private static volatile byte[] lastAlbumWrappedJpeg = null;
    private static volatile String lastSongTitle = "", lastSongArtist = "";
    private static volatile int lastLyricPermille = 0, lastLyricPosSec = 0, lastLyricDurSec = 0;
    private final Map<String, byte[]> memArtCache = Collections.synchronizedMap(
            new LinkedHashMap<String, byte[]>(24, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > 24;
                }
            });

    public static android.graphics.Bitmap lastAlbumArtBitmap() { return lastAlbumThumb; }
    public static String lastSongTitle() { return lastSongTitle; }
    public static String lastSongArtist() { return lastSongArtist; }
    public static int lastLyricPermille() { return lastLyricPermille; }
    public static int lastLyricPosSec() { return lastLyricPosSec; }
    public static int lastLyricDurSec() { return lastLyricDurSec; }

    /** Truncate long song titles/artists to a clean fixed display width with ellipsis so centered layouts stay tidy. */
    public static String truncateDisplay(String s, double maxUnits) {
        if (s == null) return "";
        String clean = s.trim().replaceAll("\\s+", " ");
        if (clean.isEmpty()) return "";
        if (textUnits(clean) <= maxUnits) return clean;
        double limit = Math.max(2.0, maxUnits - 1.0);
        StringBuilder sb = new StringBuilder();
        double u = 0;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            double w = unitOf(c);
            if (u + w > limit) break;
            sb.append(c);
            u += w;
        }
        return sb.toString().trim() + "…";
    }

    /** Clean noisy brackets/prod tags when title is long and clamp to clean display width (~11 CJK / ~20 ASCII). */
    public static String formatDisplayTitle(String title) {
        if (title == null) return "";
        String t = title.trim();
        if (textUnits(t) > 11.5) {
            String stripped = t.replaceAll("\\s*[\\[(【（](?:Prod\\.|feat\\.|ft\\.|Live|live|伴奏|纯音乐|DJ|Remix|remix)[^\\])】）]*[\\])】）]", "").trim();
            if (!stripped.isEmpty()) t = stripped;
        }
        return truncateDisplay(t, 11.5);
    }

    /** Clamp long multi-artist lists (e.g. A/B/C/D) cleanly with ellipsis (~11.5 CJK / ~20 ASCII). */
    public static String formatDisplayArtist(String artist) {
        if (artist == null) return "";
        return truncateDisplay(artist.trim(), 11.5);
    }

    /** Immediately refresh all lyric + song title/artist colors when Day/Night theme flips. */
    public static void onThemeChanged(Context ctx) {
        if (ctx == null) return;
        styleDirty = true;
        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(ctx));
        Protocol.Sender s = Protocol.fromPrefs(ctx);
        java.util.List<byte[]> f = new java.util.ArrayList<>(8);
        f.add(Protocol.setColor(Protocol.ID_LYRIC1, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC2B, p.lyricCur));
        f.add(Protocol.setColor(Protocol.ID_LYRIC3, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC4, p.lyricOth));
        f.add(Protocol.setColor(Protocol.ID_LYRIC5, p.lyricOth));
        s.sendAllForce(f);
        replayMediaMeta(ctx);
    }

    /** Re-push current song title/artist/album artwork (called on reconnect or toggle change). */
    public static void replayMediaMeta(Context ctx) {
        if (ctx == null || !ReverseChannel.get().supportsSafeBitmap()) return;
        boolean show = UiStyle.showAlbum(ctx) && !lastSongTitle.isEmpty();
        ThemeState.Profile prof = ThemeState.forName(ThemeState.effectiveTheme(ctx));
        Protocol.Sender sender = Protocol.fromPrefs(ctx);
        java.util.List<byte[]> f = new java.util.ArrayList<>(10);
        f.add(Protocol.setVisible(Protocol.ID_ALBUM_ART, show));
        f.add(Protocol.setVisible(Protocol.ID_ALBUM_FRAME, show));
        f.add(Protocol.setVisible(Protocol.ID_SONG_TITLE, show));
        f.add(Protocol.setVisible(Protocol.ID_SONG_ARTIST, show));
        if (show) {
            f.add(Protocol.setColor(Protocol.ID_SONG_TITLE, prof.lyricCur));
            f.add(Protocol.setColor(Protocol.ID_SONG_ARTIST, prof.lyricOth));
            f.add(Protocol.setText(Protocol.ID_SONG_TITLE, formatDisplayTitle(lastSongTitle)));
            f.add(Protocol.setText(Protocol.ID_SONG_ARTIST, formatDisplayArtist(lastSongArtist)));
            f.add(Protocol.setImage(Protocol.ID_ALBUM_FRAME, prof.albumFrame));
            byte[] wrapped = lastAlbumWrappedJpeg;
            if (wrapped != null) {
                sender.sendAllForce(f);
                sender.sendForce(Protocol.albumArt(wrapped));
                return;
            }
            f.add(Protocol.setImage(Protocol.ID_ALBUM_ART, "AlbumDefault"));
        }
        sender.sendAllForce(f);
    }

    /**
     * Extract live album cover art from:
     *   1) Local MediaMetadata bitmap (ALBUM_ART / ART / DISPLAY_ICON)
     *   2) MediaMetadata URI (ALBUM_ART_URI / ART_URI)
     *   3) Automatic online NetEase / QQ Music / iTunes cover fetch (critical for BT AVRCP!)
     * Center-crops to 96x96 Baseline JPEG (~3 KB) and pushes via subtype 23 ("ALBM") with
     * GPU BITMAP_FLAG_CHANGED refresh. Respects user's independent show_album_art toggle!
     */
    private void pushSongMetaAndAlbumArt(MediaMetadata md, String song, String singer) {
        lastSongTitle = song == null ? "" : song;
        lastSongArtist = singer == null ? "" : singer;
        final boolean show = UiStyle.showAlbum(this);
        if (ReverseChannel.get().supportsV3()) {
            Protocol.Sender sender = Protocol.fromPrefs(this);
            ThemeState.Profile prof = ThemeState.forName(ThemeState.effectiveTheme(this));
            java.util.List<byte[]> metaFrames = new java.util.ArrayList<>(10);
            metaFrames.add(Protocol.setVisible(Protocol.ID_ALBUM_ART, show));
            metaFrames.add(Protocol.setVisible(Protocol.ID_ALBUM_FRAME, show));
            metaFrames.add(Protocol.setVisible(Protocol.ID_SONG_TITLE, show));
            metaFrames.add(Protocol.setVisible(Protocol.ID_SONG_ARTIST, show));
            if (show) {
                metaFrames.add(Protocol.setColor(Protocol.ID_SONG_TITLE, prof.lyricCur));
                metaFrames.add(Protocol.setColor(Protocol.ID_SONG_ARTIST, prof.lyricOth));
                metaFrames.add(Protocol.setText(Protocol.ID_SONG_TITLE, formatDisplayTitle(lastSongTitle)));
                metaFrames.add(Protocol.setText(Protocol.ID_SONG_ARTIST, formatDisplayArtist(lastSongArtist)));
                metaFrames.add(Protocol.setImage(Protocol.ID_ALBUM_FRAME, prof.albumFrame));
            }
            sender.sendAllForce(metaFrames);
        }
        if (!show) return;

        android.graphics.Bitmap localArt = null;
        String artUri = null;
        try {
            localArt = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (localArt == null) localArt = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (localArt == null) localArt = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            artUri = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
            if (artUri == null || artUri.isEmpty()) artUri = md.getString(MediaMetadata.METADATA_KEY_ART_URI);
        } catch (Throwable ignored) {}

        final android.graphics.Bitmap fLocal = localArt;
        final String fUri = artUri;
        final String fKey = curKey;
        final String fSong = lastSongTitle;
        final String fSinger = lastSongArtist;
        final int myGen = artGen.incrementAndGet();

        artExec.submit(() -> {
            try {
                if (myGen != artGen.get()) return;
                // Fast path: in-memory cache hit
                byte[] cached = memArtCache.get(fKey);
                if (cached != null) {
                    if (myGen == artGen.get() && fKey.equals(curKey)) {
                        deliverAlbumJpeg(cached, fSong);
                    }
                    return;
                }
                android.graphics.Bitmap src = fLocal;
                boolean ownSrc = false;
                if ((src == null || src.isRecycled()) && fUri != null && !fUri.isEmpty()) {
                    try {
                        if (fUri.startsWith("https://") && LyricProviders.isAllowedCoverUrl(fUri)) {
                            byte[] raw = LyricProviders.httpGetBytes(fUri, null, 512 * 1024);
                            src = decodeSampledBytes(raw, 192);
                            ownSrc = (src != null);
                        } else if (fUri.startsWith("content://") || fUri.startsWith("file://")) {
                            byte[] raw = readUriLimited(android.net.Uri.parse(fUri), 2 * 1024 * 1024);
                            if (raw != null) {
                                src = decodeSampledBytes(raw, 192);
                                ownSrc = (src != null);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if (myGen != artGen.get()) {
                    if (ownSrc && src != null) src.recycle();
                    return;
                }
                // Online album cover lookup (NetEase / QQ / iTunes) for Bluetooth AVRCP tracks!
                if ((src == null || src.isRecycled()) && !isVideoMode && !fSong.isEmpty()) {
                    String url = LyricProviders.fetchAlbumCoverUrl(fSong, fSinger);
                    if (url != null && myGen == artGen.get()) {
                        try {
                            byte[] raw = LyricProviders.httpGetBytes(url, null, 512 * 1024);
                            src = decodeSampledBytes(raw, 192);
                            ownSrc = (src != null);
                        } catch (Throwable ignored) {}
                    }
                }
                if (myGen != artGen.get()) {
                    if (ownSrc && src != null) src.recycle();
                    return;
                }
                if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) {
                    if (myGen == artGen.get() && fKey.equals(curKey)) {
                        lastAlbumHash = 0;
                        lastAlbumThumb = null;
                        lastAlbumWrappedJpeg = null;
                        if (ReverseChannel.get().supportsV3()) {
                            Protocol.fromPrefs(getApplicationContext())
                                    .sendForce(Protocol.setImage(Protocol.ID_ALBUM_ART, "AlbumDefault"));
                        }
                    }
                    return;
                }
                int sw = src.getWidth(), sh = src.getHeight();
                int side = Math.min(sw, sh);
                int sx = (sw - side) / 2, sy = (sh - side) / 2;
                android.graphics.Rect cropSrc = new android.graphics.Rect(sx, sy, sx + side, sy + side);
                android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG | android.graphics.Paint.ANTI_ALIAS_FLAG);
                android.graphics.Bitmap hdArt = android.graphics.Bitmap.createBitmap(256, 256, android.graphics.Bitmap.Config.ARGB_8888);
                new android.graphics.Canvas(hdArt).drawBitmap(src, cropSrc, new android.graphics.Rect(0, 0, 256, 256), pt);
                android.graphics.Bitmap sq = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.RGB_565);
                new android.graphics.Canvas(sq).drawBitmap(src, cropSrc, new android.graphics.Rect(0, 0, 96, 96), pt);
                if (ownSrc) src.recycle();
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(4096);
                sq.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, bos);
                sq.recycle();
                byte[] jb = bos.toByteArray();
                byte[] wrapped = VideoEncoderV3.wrapJpegFrame(96, 96, jb);
                if (myGen == artGen.get() && fKey.equals(curKey)) {
                    lastAlbumThumb = hdArt;
                    Cpv5Transport.get().markDirty();
                    if (wrapped != null && wrapped.length <= 16384) {
                        memArtCache.put(fKey, wrapped);
                        deliverAlbumJpeg(wrapped, fSong);
                    }
                } else {
                    hdArt.recycle();
                }
            } catch (Throwable t) {
                slog("专辑封面处理失败: " + t.getMessage());
            }
        });
    }

    private static android.graphics.Bitmap decodeSampledBytes(byte[] raw, int reqMinSide) {
        if (raw == null || raw.length < 16) return null;
        android.graphics.BitmapFactory.Options b = new android.graphics.BitmapFactory.Options();
        b.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, b);
        int ow = b.outWidth, oh = b.outHeight;
        if (ow <= 0 || oh <= 0 || (long) ow * oh > 16_000_000L) return null;
        int sample = 1;
        int shortSide = Math.min(ow, oh);
        while (shortSide / (sample * 2) >= reqMinSide) sample *= 2;
        android.graphics.BitmapFactory.Options opt = new android.graphics.BitmapFactory.Options();
        opt.inSampleSize = sample;
        opt.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
        return android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, opt);
    }

    private byte[] readUriLimited(android.net.Uri uri, int maxBytes) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                if (bos.size() + n > maxBytes) return null;
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void deliverAlbumJpeg(byte[] wrapped, String title) {
        lastAlbumWrappedJpeg = wrapped;
        int h = java.util.Arrays.hashCode(wrapped);
        if (!ReverseChannel.get().supportsSafeBitmap()) return;
        lastAlbumHash = h;
        Protocol.fromPrefs(getApplicationContext()).sendForce(Protocol.albumArt(wrapped));
        slog("已推送实时专辑封面 (" + wrapped.length + " B): " + title);
    }
}
