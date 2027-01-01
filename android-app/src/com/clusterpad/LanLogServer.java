package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * ClusterPad v3.8 LAN Phone Web Studio & Diagnostic Server.
 *
 * Phone scans QR on head unit (same Wi-Fi / hotspot) -> full mobile web console:
 *  1. Remote Control: cockpit presets, Day/Night theme, date, lyrics, font/offset, App picker,
 *     live HD casting toggle, PiP/Fullscreen, aspect ratio, crop presets, PiP size/pos/opacity, Best Layout.
 *  2. Visual Studio: touch-draggable 1280x480 wallpaper cropper (strict 8-bit RGBA PNG),
 *     256x256 drive-mode icons (ECO/STD/SPT) with reset, 30-layer car model ZIP importer,
 *     one-tap Theme Pack (.zip) export & strictly validated import, and unflashed-changes banner.
 *  3. Diagnostics & OTA: module-filtered live logs, copy/.txt download, and OTA extract download.
 */
public final class LanLogServer {
    public static final int DEFAULT_PORT = 18080;
    private static final int MAX_UPLOAD_BYTES = 24 * 1024 * 1024; // 24 MB cap for car-model / theme packs
    private static final LanLogServer INSTANCE = new LanLogServer();
    public static LanLogServer get() { return INSTANCE; }

    private volatile ServerSocket server;
    private volatile boolean running = false;
    private final ExecutorService workers = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "clusterpad-lan-req");
        t.setDaemon(true);
        return t;
    });
    private volatile int listenPort = DEFAULT_PORT;
    private volatile String token = "";
    private volatile Context appCtx;

    private LanLogServer() {}

    public synchronized String start(Context ctx) throws IOException {
        if (ctx == null) throw new IOException("无上下文");
        appCtx = ctx.getApplicationContext();
        if (running && server != null && !server.isClosed()) {
            return primaryUrl();
        }
        token = randomToken();
        IOException lastErr = null;
        ServerSocket ss = null;
        for (int p = DEFAULT_PORT; p < DEFAULT_PORT + 10; p++) {
            try {
                ServerSocket cand = new ServerSocket();
                cand.setReuseAddress(true);
                cand.bind(new InetSocketAddress(p));
                ss = cand;
                listenPort = p;
                break;
            } catch (IOException e) {
                lastErr = e;
            }
        }
        if (ss == null) throw (lastErr != null ? lastErr : new IOException("端口绑定失败"));
        server = ss;
        running = true;
        Thread t = new Thread(this::acceptLoop, "clusterpad-lan-web");
        t.setDaemon(true);
        t.start();
        String url = primaryUrl();
        AppLog.log(appCtx, "LAN", "手机控台已启动: " + url);
        return url;
    }

    public synchronized void stop() {
        running = false;
        ServerSocket ss = server;
        server = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        if (appCtx != null) AppLog.log(appCtx, "LAN", "手机控台已停止");
    }

    public boolean isRunning() { return running; }

    public String primaryUrl() {
        List<String> ips = detectLanIps();
        String ip = ips.isEmpty() ? "127.0.0.1" : ips.get(0);
        return "http://" + ip + ":" + listenPort + "/?t=" + token;
    }

    public List<String> allUrls() {
        List<String> ips = detectLanIps();
        List<String> out = new ArrayList<>();
        for (String ip : ips) {
            out.add("http://" + ip + ":" + listenPort + "/?t=" + token);
        }
        return out;
    }

    public static List<String> detectLanIps() {
        List<String> preferred = new ArrayList<>();
        List<String> secondary = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                NetworkInterface ni = nics.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null) continue;
                    boolean isWifi = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("softap");
                    boolean isClusterUsb = ip.startsWith("192.168.2.") || ip.startsWith("192.168.225.");
                    if (isWifi || !isClusterUsb) preferred.add(ip);
                    else secondary.add(ip);
                }
            }
        } catch (Throwable ignored) {}
        preferred.addAll(secondary);
        return preferred;
    }

    public static Bitmap renderQrBitmap(String url, int targetPx) {
        QrCode qr = QrCode.encodeText(url);
        int quiet = 4;
        int total = qr.size + quiet * 2;
        int scale = Math.max(4, targetPx / total);
        int imgSize = total * scale;
        int[] px = new int[imgSize * imgSize];
        java.util.Arrays.fill(px, Color.WHITE);
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) {
                if (!qr.get(x, y)) continue;
                int x0 = (x + quiet) * scale;
                int y0 = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int row = (y0 + dy) * imgSize + x0;
                    for (int dx = 0; dx < scale; dx++) px[row + dx] = Color.BLACK;
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(px, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    private static String randomToken() {
        byte[] b = new byte[4];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(8);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket ss = server;
            if (ss == null || ss.isClosed()) break;
            try {
                final Socket s = ss.accept();
                try {
                    workers.execute(() -> handleClient(s));
                } catch (Throwable t) {
                    try { s.close(); } catch (Exception ignored) {}
                }
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    // ------------------------------------------------------------ binary-safe HTTP reader
    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int prev = -1, c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                byte[] b = bos.toByteArray();
                int len = b.length;
                if (len > 0 && b[len - 1] == '\r') len--;
                return new String(b, 0, len, StandardCharsets.US_ASCII);
            }
            bos.write(c);
            if (bos.size() > 8192) throw new IOException("Header line too long");
            prev = c;
        }
        if (prev < 0 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(out, off, len - off);
            if (n < 0) throw new IOException("Unexpected EOF");
            off += n;
        }
        return out;
    }

    private void handleClient(Socket s) {
        try {
            s.setSoTimeout(20000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 16384);
            OutputStream out = s.getOutputStream();

            String reqLine = readHeaderLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readHeaderLine(in)) != null && !line.isEmpty()) {
                int col = line.indexOf(':');
                if (col > 0) {
                    headers.put(line.substring(0, col).trim().toLowerCase(Locale.ROOT),
                            line.substring(col + 1).trim());
                }
            }

            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String fullPath = parts[1];
            String path = fullPath;
            String query = "";
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                query = fullPath.substring(qIdx + 1);
            }

            String reqToken = queryParam(query, "t");
            if (!token.equals(reqToken)) {
                sendText(out, "403 Forbidden", "text/plain; charset=utf-8",
                        "403: 请在车机 ClusterPad 上扫描最新二维码打开。\n", null);
                return;
            }

            int contentLen = 0;
            String cl = headers.get("content-length");
            if (cl != null) {
                try { contentLen = Integer.parseInt(cl); } catch (Exception ignored) {}
            }
            if (contentLen < 0 || contentLen > MAX_UPLOAD_BYTES) {
                sendJson(out, "413 Payload Too Large", jsonErr("上传文件过大（上限 24 MB）"));
                return;
            }

            // ---- GET / POST API routes ----
            if ("/api/state".equals(path)) {
                sendJson(out, "200 OK", buildStateJson(appCtx).toString());
                return;
            }
            if ("/api/apps".equals(path)) {
                sendJson(out, "200 OK", buildAppsJson(appCtx).toString());
                return;
            }
            if ("/api/config".equals(path) && "POST".equalsIgnoreCase(method)) {
                byte[] body = contentLen > 0 ? readExact(in, contentLen) : new byte[0];
                String res = handleConfigPost(appCtx, new String(body, StandardCharsets.UTF_8));
                sendJson(out, "200 OK", res);
                return;
            }
            if ("/api/action".equals(path) && "POST".equalsIgnoreCase(method)) {
                byte[] body = contentLen > 0 ? readExact(in, contentLen) : new byte[0];
                String res = handleActionPost(appCtx, new String(body, StandardCharsets.UTF_8));
                sendJson(out, "200 OK", res);
                return;
            }
            if ("/api/upload/wallpaper".equals(path) && "POST".equalsIgnoreCase(method)) {
                String slot = "day".equals(queryParam(query, "slot")) ? "day" : "night";
                float cx = parseFloatParam(queryParam(query, "cx"), 0.5f);
                float cy = parseFloatParam(queryParam(query, "cy"), 0.5f);
                float zoom = parseFloatParam(queryParam(query, "zoom"), 1.0f);
                if (contentLen <= 0) { sendJson(out, "400 Bad Request", jsonErr("空文件")); return; }
                byte[] raw = readExact(in, contentLen);
                String res = handleWallpaperUpload(appCtx, slot, cx, cy, zoom, raw);
                Cpv5Transport.get().invalidateAssets();
                sendJson(out, "200 OK", res);
                return;
            }
            if ("/api/upload/icon".equals(path) && "POST".equalsIgnoreCase(method)) {
                String slot = queryParam(query, "slot");
                if (!"eco".equals(slot) && !"std".equals(slot) && !"spt".equals(slot)) {
                    sendJson(out, "400 Bad Request", jsonErr("图标槽位无效")); return;
                }
                if (contentLen <= 0) { sendJson(out, "400 Bad Request", jsonErr("空文件")); return; }
                byte[] raw = readExact(in, contentLen);
                String res = handleIconUpload(appCtx, slot, raw);
                Cpv5Transport.get().invalidateAssets();
                sendJson(out, "200 OK", res);
                return;
            }
            if ("/api/upload/nomcar".equals(path) && "POST".equalsIgnoreCase(method)) {
                if (contentLen <= 0) { sendJson(out, "400 Bad Request", jsonErr("空文件")); return; }
                byte[] raw = readExact(in, contentLen);
                String res = handleNomCarUpload(appCtx, raw);
                Cpv5Transport.get().invalidateAssets();
                sendJson(out, "200 OK", res);
                return;
            }
            if ("/api/asset".equals(path)) {
                handleAssetPreview(appCtx, queryParam(query, "name"), out);
                return;
            }
            if ("/api/pack/export".equals(path)) {
                handlePackExport(appCtx, out);
                return;
            }
            if ("/api/pack/import".equals(path) && "POST".equalsIgnoreCase(method)) {
                if (contentLen <= 0) { sendJson(out, "400 Bad Request", jsonErr("空套装文件")); return; }
                byte[] raw = readExact(in, contentLen);
                String res = handlePackImport(appCtx, raw);
                Cpv5Transport.get().invalidateAssets();
                sendJson(out, "200 OK", res);
                return;
            }
            if ("/api/clear".equals(path) && "POST".equalsIgnoreCase(method)) {
                AppLog.clear(appCtx);
                AppLog.log(appCtx, "LAN", "用户已通过手机网页清空日志");
                sendText(out, "200 OK", "text/plain; charset=utf-8", "OK", null);
                return;
            }
            if ("/api/bundle".equals(path)) {
                String tag = queryParam(query, "tag");
                sendText(out, "200 OK", "text/plain; charset=utf-8", buildDiagnosticBundle(appCtx, tag), null);
                return;
            }
            if ("/api/ota/scan".equals(path) && "POST".equalsIgnoreCase(method)) {
                byte[] body = contentLen > 0 ? readExact(in, contentLen) : new byte[0];
                JSONObject req = body.length > 0 ? new JSONObject(new String(body, StandardCharsets.UTF_8)) : new JSONObject();
                boolean incOta = req.optBoolean("includeOta", true);
                boolean redact = req.optBoolean("redact", false);
                String extraDir = req.optString("extraDir", "");
                OtaExtractor.ExtractResult er = OtaExtractor.extract(appCtx, incOta, redact, extraDir, null);
                JSONObject ok = new JSONObject();
                ok.put("ok", er.ok);
                ok.put(er.ok ? "msg" : "error", er.message);
                ok.put("count", er.otaFileCount);
                ok.put("state", buildStateJson(appCtx));
                sendJson(out, "200 OK", ok.toString());
                return;
            }
            if ("/api/ota/download".equals(path)) {
                File f = OtaExtractor.latestExtractZip(appCtx);
                if (f == null || !f.isFile()) {
                    sendText(out, "404 Not Found", "text/plain; charset=utf-8", "尚未生成 OTA 提取包，请先点击扫描提取。", null);
                    return;
                }
                sendFileStream(out, "application/zip", f, "attachment; filename=\"" + f.getName() + "\"");
                return;
            }
            if ("/api/update/apk".equals(path)) {
                File f = UpdateChecker.latestDownloadedApk(appCtx);
                if (f == null || !f.isFile()) {
                    sendText(out, "404 Not Found", "text/plain; charset=utf-8", "车机暂无已下载的更新 APK。", null);
                    return;
                }
                sendFileStream(out, "application/vnd.android.package-archive", f,
                        "attachment; filename=\"ClusterPad_update.apk\"");
                return;
            }
            if ("/api/assets/spec".equals(path)) {
                sendJson(out, "200 OK", AssetSpec.toJsonString());
                return;
            }
            if ("/api/cast/probe".equals(path) && "POST".equalsIgnoreCase(method)) {
                String report = StreamingController.runCastDiagnosticProbe(appCtx);
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("report", report);
                sendJson(out, "200 OK", ok.toString());
                return;
            }
            if ("/api/v5/preview.jpg".equals(path)) {
                byte[] jpg = Cpv5Transport.get().getLastJpeg();
                if (jpg == null || jpg.length == 0) {
                    sendText(out, "503 Service Unavailable", "text/plain; charset=utf-8", "v5 renderer warming up", null);
                    return;
                }
                sendBytes(out, "200 OK", "image/jpeg", jpg, null);
                return;
            }
            if ("/api/v5/layout".equals(path)) {
                if ("POST".equalsIgnoreCase(method)) {
                    byte[] rawBody = contentLen > 0 ? readExact(in, contentLen) : new byte[0];
                    String bodyStr = new String(rawBody, StandardCharsets.UTF_8);
                    ClusterLayoutConfig cfg = ClusterLayoutConfig.fromJson(bodyStr);
                    Cpv5Transport.get().setLayout(cfg);
                    sendJson(out, "200 OK", "{\"ok\":true,\"layout\":" + cfg.toJson() + "}");
                } else {
                    sendJson(out, "200 OK", Cpv5Transport.get().getLayout().toJson());
                }
                return;
            }
            if ("/api/v5/preset".equals(path) && "POST".equalsIgnoreCase(method)) {
                byte[] rawBody = contentLen > 0 ? readExact(in, contentLen) : new byte[0];
                JSONObject req = new JSONObject(new String(rawBody, StandardCharsets.UTF_8));
                if (req.has("preset") || req.has("style")) {
                    String sid = req.optString("preset", req.optString("style", ""));
                    if (!ClusterStyleRegistry.exists(sid)) return;
                    ClusterStateStore.get().setActiveStyle(appCtx, sid);
                }
                if (req.has("display")) ClusterStateStore.get().setDisplayEnabled(appCtx, req.optBoolean("display", true));
                if (req.optBoolean("cycleInfo", false)) Cpv5Transport.get().cycleInfoCardPage();
                sendJson(out, "200 OK", "{\"ok\":true,\"layout\":" + Cpv5Transport.get().getLayout().toJson() + "}");
                return;
            }
            if ("/download".equals(path)) {
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                sendText(out, "200 OK", "text/plain; charset=utf-8", buildDiagnosticBundle(appCtx, ""),
                        "attachment; filename=\"clusterpad_diag_" + ts + ".txt\"");
                return;
            }
            // Main responsive Phone Studio Web App
            sendText(out, "200 OK", "text/html; charset=utf-8", buildMobileHtml(token), null);
        } catch (Throwable ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------ API implementations
    private static JSONObject buildStateJson(Context ctx) {
        JSONObject j = new JSONObject();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            ReverseChannel rev = ReverseChannel.get();
            j.put("appVersion", AppConfig.APP_VERSION);
            j.put("online", rev.isActive() || (Cpv5Transport.get().isCtrlConnected() && Cpv5Transport.get().isVidConnected()));
            j.put("fw", rev.firmwareVersionLabel());
            j.put("oemTheme", rev.oemThemeLabel());
            j.put("themeMode", sp.getString(ThemeState.KEY_THEME_MODE, ThemeState.THEME_MODE_AUTO));
            j.put("effectiveTheme", ThemeState.effectiveTheme(ctx));
            j.put("preset", UiStyle.currentPreset(ctx));
            j.put("syncDate", sp.getBoolean(ThemeState.KEY_SYNC_DATE, true));
            j.put("btLyrics", sp.getBoolean(ThemeState.KEY_BT_LYRICS, true));
            j.put("showAlbum", UiStyle.showAlbum(ctx));
            j.put("amapNav", sp.getBoolean(ThemeState.KEY_AMAP_NAV, true));
            j.put("lyricFont", UiStyle.rawLyricFont(ctx));
            j.put("lyricOffsetMs", sp.getInt("lyric_offset_ms", 0));
            j.put("casting", StreamingController.isRunning());
            j.put("castLabel", StreamingController.modeLabel());
            j.put("castEngine", StreamingController.castEngine(ctx));
            j.put("liveWpSupported", rev.supportsLiveWallpaper());
            j.put("liveWpStatus", LiveWallpaperPusher.statusSummary());
            j.put("nativeSubpages", rev.supportsNativeSubpages());
            j.put("subpagePos", TripHistoryStore.getSubpagePos());
            j.put("subpageTotal", TripHistoryStore.getSubpageTotal());
            j.put("subpageLabel", TripHistoryStore.subpageKindLabel(TripHistoryStore.getSubpageKind(), TripHistoryStore.getSubpageChrg()));
            j.put("lyricMode", sp.getString(NavNotificationService.KEY_LYRIC_MODE, "both"));
            j.put("subpageTrip", sp.getBoolean(NavNotificationService.KEY_SUBPAGE_TRIP, true));
            j.put("elecPrice", TripHistoryStore.getPricePerKwh(ctx));
            TripHistoryStore.TripSnapshot ts = TripHistoryStore.getLatest();
            if (ts != null) {
                j.put("tripSummary", String.format(Locale.US,
                        "%.1fkm · 净%.2fkWh · 回收%.2f · %.1f/百km · 峰%.1fkW · %dV %dA · SOC %d%%",
                        ts.tripKm(), ts.netKwh(), ts.regenKwh(), ts.avgKwhPer100Km(),
                        ts.peakPwrW / 1000.0, ts.voltV, ts.currA, ts.socPct));
                j.put("tripPeakKw", ts.peakPwrW / 1000.0);
                j.put("tripRawPwr", ts.rawPwr);
                j.put("tripRawCurr", ts.rawCurr);
            } else {
                j.put("tripSummary", "等待仪表遥测…");
            }
            j.put("pipMode", StreamingController.pipModeEnabled(ctx));
            int[] pr = StreamingController.pipRect(ctx);
            j.put("pipX", pr[0]); j.put("pipY", pr[1]); j.put("pipW", pr[2]); j.put("pipH", pr[3]);
            j.put("pipOpacity", StreamingController.pipOpacity(ctx));
            j.put("scaleMode", StreamingController.scaleMode(ctx));
            j.put("regionLabel", StreamingController.regionLabel(ctx));
            j.put("fps", StreamingController.fps(ctx));
            j.put("targetPkg", StreamingController.targetAppPackage(ctx));
            j.put("targetLabel", StreamingController.targetAppLabel(ctx));
            j.put("song", NavNotificationService.formatDisplayTitle(NavNotificationService.lastSongTitle()));
            j.put("artist", NavNotificationService.formatDisplayArtist(NavNotificationService.lastSongArtist()));
            File wd = new File(ctx.getFilesDir(), "wallpapers");
            File idir = new File(ctx.getFilesDir(), "icons");
            File nc = new File(new File(ctx.getFilesDir(), "nomcar"), "NomCar.png");
            j.put("hasDayWp", new File(wd, "day.png").isFile());
            j.put("hasNightWp", new File(wd, "night.png").isFile());
            j.put("hasEcoIcon", new File(idir, "eco.png").isFile());
            j.put("hasStdIcon", new File(idir, "std.png").isFile());
            j.put("hasSptIcon", new File(idir, "spt.png").isFile());
            j.put("hasCarModel", nc.isFile());
            j.put("dirty", AssetOptions.isDirtySinceFlash(ctx));
            j.put("needsRebuild", AssetOptions.needsRebuild(ctx));
            j.put("assetSummary", AssetOptions.summary(ctx));
            j.put("vehicleSummary", VehicleIdentity.capture(ctx).compactSummary());
            File ota = OtaExtractor.latestExtractZip(ctx);
            j.put("otaReady", ota != null && ota.isFile());
            j.put("otaName", ota != null ? ota.getName() : "");
            j.put("otaSizeKb", ota != null ? (ota.length() / 1024L) : 0L);
            File upd = UpdateChecker.latestDownloadedApk(ctx);
            j.put("updateApkReady", upd != null && upd.isFile());

            // ---- v6.0 live v5 renderer state (single source of truth) ----
            Cpv5Transport v5 = Cpv5Transport.get();
            ClusterLayoutConfig v5Cfg = v5.getLayout();
            ClusterSceneState sc = v5.getScene();
            boolean v5Online = v5.isCtrlConnected() && v5.isVidConnected();
            j.put("v5Online", v5Online);
            j.put("v5CtrlConnected", v5.isCtrlConnected());
            j.put("v5VidConnected", v5.isVidConnected());
            j.put("v5VideoActive", v5.isClusterVideoActive());
            j.put("v5State", v5.getConnState().name());
            j.put("v5StateLabel", v5.connStateLabel());
            j.put("v5Status", v5.statusSummary());
            j.put("v5DisplayOn", v5.isDisplayEnabled());
            j.put("v5Fps", sc.liveFps);
            j.put("v5Preset", v5Cfg.getPresetId());
            j.put("v5StyleId", v5Cfg.getPresetId());
            j.put("v5DecodedFrames", v5.getClusterDecodedFrames());
            j.put("v5ErrFrames", v5.getClusterErrFrames());
            j.put("v5NativeJpeg", v5.isNativeJpegActive());
            j.put("v5JpegChroma", v5.getJpegChromaMode() == 1 ? "4:4:4" : "4:2:2");
            j.put("v5Layout", new JSONObject(v5Cfg.toJson()));
            JSONArray styles = new JSONArray();
            for (ClusterStyle stl : ClusterStyleRegistry.all()) {
                JSONObject so = new JSONObject();
                so.put("id", stl.id());
                so.put("name", stl.displayName());
                so.put("subtitle", stl.subtitle());
                so.put("badge", stl.badge());
                so.put("accentNight", String.format("#%06X", stl.cardAccent(true) & 0xFFFFFF));
                so.put("accentDay", String.format("#%06X", stl.cardAccent(false) & 0xFFFFFF));
                styles.put(so);
            }
            j.put("v5Styles", styles);
            j.put("styles", styles);
            j.put("wpSettings", WallpaperManager.toJson(ctx));
            j.put("wpSyncDayNight", WallpaperManager.syncDayNight(ctx));
            j.put("lyricScale", ClusterStateStore.get().lyricScale(ctx));
            j.put("lyricLines", ClusterStateStore.get().lyricLines(ctx));
            j.put("jpegQuality", ClusterStateStore.get().jpegQuality(ctx));
            j.put("targetFps", ClusterStateStore.get().targetFps(ctx));
            j.put("v5ShowAlbum", ClusterStateStore.get().showAlbum(ctx));
            j.put("showDate", ClusterStateStore.get().showDate(ctx));
            j.put("castPipStyle", StreamingController.pipStyle(ctx));
            j.put("pipHasCustomRegion", StreamingController.hasCustomRegion(ctx));
            JSONObject stats = new JSONObject();
            stats.put("enabled", UsageStats.isEnabled(ctx));
            stats.put("status", UsageStats.statusLabel(ctx));
            j.put("stats", stats);
            j.put("liveMetrics", new JSONObject().put("fps", sc.liveFps)
                    .put("decoded", v5.getClusterDecodedFrames()).put("errors", v5.getClusterErrFrames())
                    .put("speedKmh", sc.signals.speedKmh).put("socPct", sc.signals.socPct)
                    .put("encodeMs", v5.getLastEncodeMs()).put("avgEncodeMs", v5.getAvgEncodeMs())
                    .put("sendMs", v5.getLastSendMs()).put("jpegQuality", v5.getLastJpegQuality())
                    .put("targetFps", v5.getTargetFps()));
        } catch (Throwable ignored) {}
        return j;
    }

    private static JSONObject buildAppsJson(Context ctx) {
        JSONObject j = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (String[] a : MainActivity.queryLaunchableApps(ctx)) {
                JSONObject o = new JSONObject();
                o.put("pkg", a[0]);
                o.put("label", a[1]);
                arr.put(o);
            }
            j.put("ok", true);
            j.put("apps", arr);
        } catch (Throwable ignored) {}
        return j;
    }

    private static String handleConfigPost(Context ctx, String body) {
        try {
            JSONObject j = new JSONObject(body);
            SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
            Protocol.Sender sender = Protocol.fromPrefs(ctx);

            if (j.has("preset")) {
                UiStyle.applyLayoutPreset(ctx, j.optString("preset", UiStyle.PRESET_SKY_BALANCED));
            }
            if (j.has("themeMode")) {
                String m = j.optString("themeMode", ThemeState.THEME_MODE_AUTO);
                ClusterStateStore.get().setThemeMode(ctx, m);
                boolean v5On = Cpv5Transport.get().isCtrlConnected() || Cpv5Transport.get().isVidConnected();
                if (!v5On) {
                    ThemeState.applyCurrent(sender, ctx);
                    if (sp.getBoolean(ThemeState.KEY_SYNC_DATE, true)) {
                        ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(ctx));
                        List<byte[]> df = new ArrayList<>(3);
                        df.add(Protocol.setColor(Protocol.ID_DATE, p.date));
                        df.add(Protocol.setText(Protocol.ID_DATE, ThemeState.todayLabel()));
                        df.add(Protocol.setVisible(Protocol.ID_DATE, true));
                        sender.sendAllForce(df);
                    }
                    NavNotificationService.onThemeChanged(ctx);
                }
            }
            if (j.has("style") || j.has("v5Preset")) {
                String sid = j.optString("style", j.optString("v5Preset", ""));
                if (!ClusterStyleRegistry.exists(sid)) return jsonErr("未知仪表风格: " + sid);
                ClusterStateStore.get().setActiveStyle(ctx, sid);
            }
            if (j.has("displayEnabled")) {
                ClusterStateStore.get().setDisplayEnabled(ctx, j.optBoolean("displayEnabled", true));
            }
            if (j.has("wpSettings") || j.has("wpDimNight") || j.has("wpDimDay") || j.has("wpBlur")
                    || j.has("wpCardOpacity") || j.has("wpSyncDayNight")) {
                JSONObject wp = j.optJSONObject("wpSettings");
                if (wp == null) wp = new JSONObject();
                if (j.has("wpDimNight")) wp.put("dimNight", j.optInt("wpDimNight"));
                if (j.has("wpDimDay")) wp.put("dimDay", j.optInt("wpDimDay"));
                if (j.has("wpBlur")) wp.put("blur", j.optInt("wpBlur"));
                if (j.has("wpCardOpacity")) wp.put("cardOpacity", j.optInt("wpCardOpacity"));
                if (j.has("wpSyncDayNight")) wp.put("syncDayNight", j.optBoolean("wpSyncDayNight"));
                WallpaperManager.applyJson(ctx, wp);
            }
            if (j.has("lyricScale")) ClusterStateStore.get().setLyricScale(ctx, j.optInt("lyricScale", 100));
            if (j.has("lyricLines")) ClusterStateStore.get().setLyricLines(ctx, j.optInt("lyricLines", 3));
            if (j.has("jpegQuality")) ClusterStateStore.get().setJpegQuality(ctx, j.optInt("jpegQuality", 92));
            if (j.has("targetFps")) {
                int tf = j.optInt("targetFps", 30);
                ClusterStateStore.get().setTargetFps(ctx, tf);
                StreamingController.setFps(ctx, tf);
            }
            if (j.has("showAlbum")) ClusterStateStore.get().setShowAlbum(ctx, j.optBoolean("showAlbum", true));
            if (j.has("showDate")) ClusterStateStore.get().setShowDate(ctx, j.optBoolean("showDate", false));
            if (j.has("pipStyle")) StreamingController.setPipStyle(ctx, j.optInt("pipStyle", 0));
            if (j.has("syncDate")) {
                boolean on = j.optBoolean("syncDate", true);
                sp.edit().putBoolean(ThemeState.KEY_SYNC_DATE, on).apply();
                if (on) {
                    ThemeState.Profile p = ThemeState.forName(ThemeState.effectiveTheme(ctx));
                    List<byte[]> df = new ArrayList<>(3);
                    df.add(Protocol.setColor(Protocol.ID_DATE, p.date));
                    df.add(Protocol.setText(Protocol.ID_DATE, ThemeState.todayLabel()));
                    df.add(Protocol.setVisible(Protocol.ID_DATE, true));
                    sender.sendAllForce(df);
                } else {
                    sender.sendForce(Protocol.setVisible(Protocol.ID_DATE, false));
                }
            }
            if (j.has("btLyrics")) {
                ClusterStateStore.get().setBtLyrics(ctx, j.optBoolean("btLyrics", true));
            }
            if (j.has("amapNav")) {
                ClusterStateStore.get().setAmapNav(ctx, j.optBoolean("amapNav", true));
            }
            if (j.has("lyricFont")) {
                int v = PixelOps.clamp(j.optInt("lyricFont", 32), 18, 44);
                sp.edit().putInt(UiStyle.KEY_LYRIC_FONT, v).apply();
                UiStyle.sendLyricStyleForce(ctx);
            }
            if (j.has("lyricOffsetMs")) {
                ClusterStateStore.get().setLyricOffsetMs(ctx, j.optInt("lyricOffsetMs", 0));
            }
            if (j.has("lyricMode")) {
                String lm = j.optString("lyricMode", "both");
                if ("both".equals(lm) || "native".equals(lm) || "overlay".equals(lm)) {
                    sp.edit().putString(NavNotificationService.KEY_LYRIC_MODE, lm).apply();
                    NavNotificationService.syncSubpageConfig(ctx);
                }
            }
            if (j.has("subpageTrip")) {
                sp.edit().putBoolean(NavNotificationService.KEY_SUBPAGE_TRIP, j.optBoolean("subpageTrip", true)).apply();
                NavNotificationService.syncSubpageConfig(ctx);
            }
            if (j.has("elecPrice")) {
                TripHistoryStore.setPricePerKwh(ctx, j.optDouble("elecPrice", TripHistoryStore.DEFAULT_PRICE));
            }
            if (j.has("pipMode")) {
                StreamingController.setPipMode(ctx, j.optBoolean("pipMode", true));
            }
            if (j.has("pipX") || j.has("pipY") || j.has("pipW") || j.has("pipH")) {
                int[] cur = StreamingController.pipRect(ctx);
                StreamingController.setPipRect(ctx,
                        j.optInt("pipX", cur[0]), j.optInt("pipY", cur[1]),
                        j.optInt("pipW", cur[2]), j.optInt("pipH", cur[3]));
            }
            if (j.has("pipOpacity")) {
                StreamingController.setPipOpacity(ctx, j.optInt("pipOpacity", 95));
            }
            if (j.has("scaleMode")) {
                StreamingController.setScaleMode(ctx, j.optString("scaleMode", StreamingController.SCALE_COVER));
            }
            if (j.has("fps")) {
                StreamingController.setFps(ctx, j.optInt("fps", 12));
            }
            if (j.has("castEngine")) {
                StreamingController.setCastEngine(ctx, j.optString("castEngine", StreamingController.ENGINE_AUTO));
            }
            if (j.has("targetPkg")) {
                String newPkg = j.optString("targetPkg", "");
                String newLbl = j.optString("targetLabel", "当前车机屏幕");
                StreamingController.setTargetApp(ctx, newPkg, newLbl);
                if (StreamingController.isRunning() && !newPkg.isEmpty() && !StreamingController.hasCustomRegion(ctx)) {
                    new Thread(() -> StreamingController.launchTargetAppIfSelected(ctx), "lan-switch-cast").start();
                }
            }
            if (j.has("regionPreset")) {
                String rp = j.optString("regionPreset", "full");
                if ("split_map".equals(rp) || "left67".equals(rp) || "right33".equals(rp)) {
                    float[] pr = StreamingController.presetRegionForName(rp);
                    StreamingController.setRegion(ctx, pr[0], pr[1], pr[2], pr[3]);
                } else {
                    StreamingController.resetRegion(ctx);
                }
            }
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("state", buildStateJson(ctx));
            return ok.toString();
        } catch (Throwable t) {
            return jsonErr("设置失败: " + t.getMessage());
        }
    }

    private static String handleActionPost(Context ctx, String body) {
        try {
            JSONObject j = new JSONObject(body);
            String act = j.optString("action", "");
            if ("cast_start".equals(act)) {
                if (UpgradeService.isRunning()) return jsonErr("正在刷写固件，暂不可投屏");
                String fwErr = StreamingController.checkFirmwareSafety();
                if (fwErr != null) return jsonErr(fwErr);
                StreamingController.startAdb(ctx, null);
            } else if ("cast_stop".equals(act)) {
                StreamingController.stop(ctx);
            } else if ("best_pip".equals(act)) {
                StreamingController.applyBestPipLayout(ctx);
            } else if ("live_wp_push".equals(act)) {
                LiveWallpaperPusher.pushCurrentThemeAsync(ctx, true);
            } else if ("live_wp_clear".equals(act)) {
                LiveWallpaperPusher.clearAsync(ctx, ThemeState.isNight(ctx) ? 1 : 2);
            } else if ("subpage_jump".equals(act)) {
                Protocol.fromPrefs(ctx).send(Protocol.subpageJump(j.optInt("pos", 0)));
            } else if ("trip_reset".equals(act)) {
                Cpv5Transport v5 = Cpv5Transport.get();
                if (v5.isCtrlConnected() || v5.isVidConnected()) {
                    v5.resetAndArchiveTrip(ctx);
                } else {
                    TripHistoryStore.archiveCurrent(ctx);
                    Protocol.fromPrefs(ctx).send(Protocol.tripReset());
                }
            } else if ("cycle_subpage".equals(act)) {
                Cpv5Transport.get().cycleInfoCardPage();
            } else if ("display_toggle".equals(act)) {
                boolean next = !Cpv5Transport.get().isDisplayEnabled();
                ClusterStateStore.get().setDisplayEnabled(ctx, next);
            } else if ("display_on".equals(act)) {
                ClusterStateStore.get().setDisplayEnabled(ctx, true);
            } else if ("display_off".equals(act)) {
                ClusterStateStore.get().setDisplayEnabled(ctx, false);
            } else if ("reset_wp_all".equals(act)) {
                WallpaperManager.resetAll(ctx);
            } else if ("reset_car_default".equals(act)) {
                WallpaperManager.resetCarModelDefault(ctx);
            } else if ("stats_test".equals(act)) {
                UsageStats.reportNow(ctx);
            } else if ("set_jpeg_chroma".equals(act)) {
                Cpv5Transport.get().setJpegChromaMode("444".equals(j.optString("mode", "422")) ? 1 : 0);
            } else if ("set_jpeg_native".equals(act)) {
                Cpv5Transport.get().setJpegNativeEnabled(j.optBoolean("on", false));
            } else if ("vhal_probe".equals(act)) {
                String rep = VhalProbe.runReadOnlyProbe(ctx);
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("report", rep);
                ok.put("state", buildStateJson(ctx));
                return ok.toString();
            } else if ("reset_wp_day".equals(act)) {
                WallpaperManager.deleteSlot(ctx, "day");
            } else if ("reset_wp_night".equals(act)) {
                WallpaperManager.deleteSlot(ctx, "night");
            } else if ("reset_icon_eco".equals(act)) {
                deleteQuiet(new File(new File(ctx.getFilesDir(), "icons"), "eco.png"));
                AssetOptions.markDirty(ctx);
            } else if ("reset_icon_std".equals(act)) {
                deleteQuiet(new File(new File(ctx.getFilesDir(), "icons"), "std.png"));
                AssetOptions.markDirty(ctx);
            } else if ("reset_icon_spt".equals(act)) {
                deleteQuiet(new File(new File(ctx.getFilesDir(), "icons"), "spt.png"));
                AssetOptions.markDirty(ctx);
            } else if ("test_lyric".equals(act)) {
                NavNotificationService.sendTestLyric(ctx);
            } else {
                return jsonErr("未知指令: " + act);
            }
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("state", buildStateJson(ctx));
            return ok.toString();
        } catch (Throwable t) {
            return jsonErr("操作失败: " + t.getMessage());
        }
    }

    private static String handleWallpaperUpload(Context ctx, String slot, float cx, float cy, float zoom, byte[] raw) {
        File tmp = null;
        Bitmap src = null, rendered = null;
        try {
            tmp = File.createTempFile("lan_wp_" + slot + "_", ".tmp", ctx.getCacheDir());
            writeFileBytes(tmp, raw);
            if (ImagePipeline.detectFormat(tmp) == null) {
                if (ImagePipeline.isHeicFormat(tmp)) {
                    return jsonErr("检测到 iPhone HEIC/HEIF 格式，暂不支持；请截图或转成 JPG/PNG 后再上传");
                }
                return jsonErr("图片格式无效（仅支持 PNG / JPG / WebP / BMP）");
            }
            src = ImagePipeline.decodeOriented(tmp, 3840);
            ImagePipeline.CropSpec spec = new ImagePipeline.CropSpec(cx, cy, zoom);
            rendered = ImagePipeline.renderWallpaper(src, spec, ImagePipeline.loadAdj(ctx));
            if (rendered.getWidth() != ImagePipeline.WALLPAPER_W || rendered.getHeight() != ImagePipeline.WALLPAPER_H) {
                return jsonErr("裁剪输出尺寸异常");
            }
            WallpaperManager.saveRendered(ctx, slot, rendered, raw, spec, "upload");
            AppLog.log(ctx, "LAN", "手机控台更新" + ("day".equals(slot) ? "白天" : "夜间")
                    + "壁纸 (1280x480 RGBA PNG) · v5.0 实时生效");
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("msg", ("day".equals(slot) ? "白天" : "夜间") + "壁纸已保存并实时生效 ✓（无需刷写）");
            ok.put("state", buildStateJson(ctx));
            return ok.toString();
        } catch (Throwable t) {
            return jsonErr("壁纸处理失败: " + t.getMessage());
        } finally {
            if (rendered != null && !rendered.isRecycled()) rendered.recycle();
            if (src != null && !src.isRecycled()) src.recycle();
            deleteQuiet(tmp);
        }
    }

    private static String handleIconUpload(Context ctx, String slot, byte[] raw) {
        File tmp = null;
        Bitmap icon = null;
        try {
            File d = new File(ctx.getFilesDir(), "icons");
            if (!d.exists()) d.mkdirs();
            tmp = File.createTempFile("lan_icon_" + slot + "_", ".tmp", ctx.getCacheDir());
            writeFileBytes(tmp, raw);
            if (ImagePipeline.detectFormat(tmp) == null) {
                if (ImagePipeline.isHeicFormat(tmp)) {
                    return jsonErr("检测到 iPhone HEIC/HEIF 格式，暂不支持；请改为 PNG/JPG 后上传");
                }
                return jsonErr("图标格式无效（请上传 PNG / JPG / WebP）");
            }
            icon = ImagePipeline.normalizeIcon(tmp, ImagePipeline.ICON_SIZE);
            byte[] png = ImagePipeline.encodeRgbaPng(icon);
            ImagePipeline.atomicWrite(new File(d, slot + ".png"), png);
            AssetOptions.setIconSource(ctx, AssetOptions.SRC_CUSTOM);
            AssetOptions.markDirty(ctx);
            AppLog.log(ctx, "LAN", "手机控台更新模式图标 " + slot + " (256x256 RGBA PNG，待重新打包刷写)");
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("msg", slot.toUpperCase(Locale.US) + " 图标已保存 (256×256) ✓ 需在车机「③ 刷写仪表」重新打包刷写后生效");
            ok.put("state", buildStateJson(ctx));
            return ok.toString();
        } catch (Throwable t) {
            return jsonErr("图标处理失败: " + t.getMessage());
        } finally {
            if (icon != null && !icon.isRecycled()) icon.recycle();
            deleteQuiet(tmp);
        }
    }

    private static String handleNomCarUpload(Context ctx, byte[] raw) {
        File tmp = null;
        try {
            tmp = File.createTempFile("lan_nomcar_", ".zip", ctx.getCacheDir());
            writeFileBytes(tmp, raw);
            File dst = new File(ctx.getFilesDir(), "nomcar");
            CarModelImporter.Result r = CarModelImporter.importFrom(tmp, dst,
                    msg -> AppLog.log(ctx, "LAN", msg));
            if (!r.ok) return jsonErr("车模校验未通过: " + r.message);
            AssetOptions.setCarSource(ctx, AssetOptions.SRC_CUSTOM);
            AssetOptions.markDirty(ctx);
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("msg", "30/30 车模图层已导入并实时生效 ✓");
            ok.put("state", buildStateJson(ctx));
            return ok.toString();
        } catch (Throwable t) {
            return jsonErr("车模导入失败: " + t.getMessage());
        } finally {
            deleteQuiet(tmp);
        }
    }

    private static void handleAssetPreview(Context ctx, String name, OutputStream out) throws IOException {
        File f = null;
        if ("day".equals(name)) f = new File(new File(ctx.getFilesDir(), "wallpapers"), "day.png");
        else if ("night".equals(name)) f = new File(new File(ctx.getFilesDir(), "wallpapers"), "night.png");
        else if ("common".equals(name)) f = new File(new File(ctx.getFilesDir(), "wallpapers"), "common.png");
        else if ("eco".equals(name)) f = new File(new File(ctx.getFilesDir(), "icons"), "eco.png");
        else if ("std".equals(name)) f = new File(new File(ctx.getFilesDir(), "icons"), "std.png");
        else if ("spt".equals(name)) f = new File(new File(ctx.getFilesDir(), "icons"), "spt.png");
        else if ("car".equals(name)) f = new File(new File(ctx.getFilesDir(), "nomcar"), "NomCar.png");
        if (f == null || !f.isFile()) {
            sendText(out, "404 Not Found", "text/plain", "not found", null);
            return;
        }
        sendBytes(out, "200 OK", "image/png", readFileBytes(f), null);
    }

    /** Export current wallpapers + mode icons + 30-layer car model into a clean shareable ZIP theme pack. */
    private static void handlePackExport(Context ctx, OutputStream out) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(256 * 1024);
        int count = 0;
        JSONArray items = new JSONArray();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            File wd = new File(ctx.getFilesDir(), "wallpapers");
            for (String slot : new String[]{"day", "night"}) {
                File f = new File(wd, slot + ".png");
                if (f.isFile()) {
                    addZipEntry(zos, "wallpapers/" + slot + ".png", readFileBytes(f));
                    items.put("wallpapers/" + slot + ".png (1280x480 RGBA PNG)");
                    count++;
                }
            }
            File idir = new File(ctx.getFilesDir(), "icons");
            for (String slot : new String[]{"eco", "std", "spt"}) {
                File f = new File(idir, slot + ".png");
                if (f.isFile()) {
                    addZipEntry(zos, "icons/" + slot + ".png", readFileBytes(f));
                    items.put("icons/" + slot + ".png (256x256 RGBA PNG)");
                    count++;
                }
            }
            File ncd = new File(ctx.getFilesDir(), "nomcar");
            if (ncd.isDirectory()) {
                File[] files = ncd.listFiles();
                if (files != null) {
                    java.util.Arrays.sort(files);
                    for (File f : files) {
                        if (f.isFile() && f.getName().endsWith(".png")) {
                            addZipEntry(zos, "nomcar/" + f.getName(), readFileBytes(f));
                            count++;
                        }
                    }
                    items.put("nomcar/*.png (30-layer car model)");
                }
            }
            if (count == 0) {
                String readme = "当前车机尚无自定义壁纸/图标/车模（均使用内置或原厂资源）。\n"
                        + "如需制作主题套装，请放入：\n"
                        + "  wallpapers/day.png (1280x480)\n"
                        + "  wallpapers/night.png (1280x480)\n"
                        + "  icons/eco.png, std.png, spt.png (256x256)\n"
                        + "  nomcar/*.png (30 图层)\n";
                addZipEntry(zos, "README.txt", readme.getBytes(StandardCharsets.UTF_8));
            }
            JSONObject manifest = new JSONObject();
            try {
                manifest.put("format", "clusterpad_theme_pack_v1");
                manifest.put("created", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
                manifest.put("wallpaper_spec", "1280x480 8-bit RGBA PNG");
                manifest.put("icon_spec", "256x256 8-bit RGBA PNG");
                manifest.put("file_count", count);
                manifest.put("items", items);
            } catch (Throwable ignored) {}
            addZipEntry(zos, "manifest.json", manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            sendText(out, "500 Internal Server Error", "text/plain; charset=utf-8", "打包失败: " + t.getMessage(), null);
            return;
        }
        String ts = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date());
        sendBytes(out, "200 OK", "application/zip", bos.toByteArray(),
                "attachment; filename=\"clusterpad_pack_" + ts + ".zip\"");
    }

    /** Strictly validated ZIP theme pack importer (checks magic, dimensions, 8-bit RGBA PNG, Zip Slip!). */
    private static String handlePackImport(Context ctx, byte[] raw) {
        File tmpDir = null;
        try {
            if (raw.length < 4 || raw[0] != 'P' || raw[1] != 'K') {
                return jsonErr("不是有效的 .zip 主题套装文件");
            }
            tmpDir = new File(ctx.getCacheDir(), "lan_pack_" + System.currentTimeMillis());
            File nomTmp = new File(tmpDir, "nomcar");
            nomTmp.mkdirs();
            int wpImported = 0, iconImported = 0, nomCount = 0;

            try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(raw))) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    if (ze.isDirectory()) continue;
                    String name = ze.getName().replace('\\', '/');
                    if (name.contains("..") || name.startsWith("/")) continue;
                    byte[] entryBytes = readLimited(zis, 12 * 1024 * 1024);
                    String low = name.toLowerCase(Locale.ROOT);
                    String base = low.contains("/") ? low.substring(low.lastIndexOf('/') + 1) : low;

                    if (low.endsWith("wallpapers/day.png") || base.equals("day.png") || base.equals("bg_2.png")) {
                        if (validateAndSavePackWallpaper(ctx, "day", entryBytes)) wpImported++;
                    } else if (low.endsWith("wallpapers/night.png") || base.equals("night.png") || base.equals("bg_1.png")) {
                        if (validateAndSavePackWallpaper(ctx, "night", entryBytes)) wpImported++;
                    } else if (low.endsWith("icons/eco.png") || base.equals("eco.png")) {
                        if (validateAndSavePackIcon(ctx, "eco", entryBytes)) iconImported++;
                    } else if (low.endsWith("icons/std.png") || base.equals("std.png")) {
                        if (validateAndSavePackIcon(ctx, "std", entryBytes)) iconImported++;
                    } else if (low.endsWith("icons/spt.png") || base.equals("spt.png")) {
                        if (validateAndSavePackIcon(ctx, "spt", entryBytes)) iconImported++;
                    } else if (low.contains("nomcar/") && low.endsWith(".png")) {
                        String baseName = name.substring(name.lastIndexOf('/') + 1);
                        if (!baseName.isEmpty() && !baseName.startsWith(".")) {
                            writeFileBytes(new File(nomTmp, baseName), entryBytes);
                            nomCount++;
                        }
                    }
                }
            }

            String carMsg = "";
            if (nomCount > 0) {
                CarModelImporter.Result r = CarModelImporter.importFrom(
                        nomTmp, new File(ctx.getFilesDir(), "nomcar"),
                        msg -> AppLog.log(ctx, "LAN", msg));
                if (!r.ok) return jsonErr("套装车模校验失败: " + r.message);
                AssetOptions.setCarSource(ctx, AssetOptions.SRC_CUSTOM);
                carMsg = " · 车模 30/30 ✓";
            }
            if (wpImported == 0 && iconImported == 0 && nomCount == 0) {
                return jsonErr("套装内未找到可识别的壁纸(day/night.png)、图标(eco/std/spt.png)或车模(nomcar/*.png)");
            }
            if (wpImported > 0) AssetOptions.setWpSource(ctx, AssetOptions.SRC_CUSTOM);
            if (iconImported > 0) AssetOptions.setIconSource(ctx, AssetOptions.SRC_CUSTOM);
            AssetOptions.markDirty(ctx);
            MainActivity.notifyExternalConfigChanged();
            String summary = "套装导入成功：壁纸 " + wpImported + " 张 · 图标 "
                    + iconImported + " 个" + carMsg + "（请到车机「③ 刷写仪表」重新打包刷写生效）";
            AppLog.log(ctx, "LAN", summary);
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("msg", summary);
            ok.put("state", buildStateJson(ctx));
            return ok.toString();
        } catch (Throwable t) {
            return jsonErr("套装导入失败: " + t.getMessage());
        } finally {
            deleteRecursive(tmpDir);
        }
    }

    private static boolean validateAndSavePackWallpaper(Context ctx, String slot, byte[] raw) throws Exception {
        File tmp = File.createTempFile("pk_wp_", ".tmp", ctx.getCacheDir());
        Bitmap src = null, out = null;
        try {
            writeFileBytes(tmp, raw);
            if (ImagePipeline.detectFormat(tmp) == null) throw new IOException(slot + " 壁纸格式无效");
            src = ImagePipeline.decodeOriented(tmp, 3840);
            out = ImagePipeline.renderWallpaper(src, new ImagePipeline.CropSpec(), new ImagePipeline.ColorAdj());
            byte[] png = ImagePipeline.encodeRgbaPng(out);
            File wd = new File(ctx.getFilesDir(), "wallpapers");
            if (!wd.exists()) wd.mkdirs();
            ImagePipeline.atomicWrite(new File(wd, slot + ".png"), png);
            ImagePipeline.atomicWrite(new File(wd, slot + "_src"), raw);
            return true;
        } finally {
            if (out != null && !out.isRecycled()) out.recycle();
            if (src != null && !src.isRecycled()) src.recycle();
            deleteQuiet(tmp);
        }
    }

    private static boolean validateAndSavePackIcon(Context ctx, String slot, byte[] raw) throws Exception {
        File tmp = File.createTempFile("pk_ic_", ".tmp", ctx.getCacheDir());
        Bitmap icon = null;
        try {
            writeFileBytes(tmp, raw);
            if (ImagePipeline.detectFormat(tmp) == null) throw new IOException(slot + " 图标格式无效");
            icon = ImagePipeline.normalizeIcon(tmp, ImagePipeline.ICON_SIZE);
            byte[] png = ImagePipeline.encodeRgbaPng(icon);
            File d = new File(ctx.getFilesDir(), "icons");
            if (!d.exists()) d.mkdirs();
            ImagePipeline.atomicWrite(new File(d, slot + ".png"), png);
            return true;
        } finally {
            if (icon != null && !icon.isRecycled()) icon.recycle();
            deleteQuiet(tmp);
        }
    }

    // ------------------------------------------------------------ IO & HTTP helpers
    private static void addZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry ze = new ZipEntry(name);
        zos.putNextEntry(ze);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bos.size() + n > max) throw new IOException("条目超过大小限制");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static byte[] readFileBytes(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            return readLimited(in, MAX_UPLOAD_BYTES);
        }
    }

    private static void writeFileBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }

    private static void deleteQuiet(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteRecursive(c);
        }
        deleteQuiet(f);
    }

    private static float parseFloatParam(String s, float def) {
        try { return s == null || s.isEmpty() ? def : Float.parseFloat(s); } catch (Exception e) { return def; }
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && kv.substring(0, eq).equals(key)) {
                try { return URLDecoder.decode(kv.substring(eq + 1), "UTF-8"); }
                catch (Exception e) { return kv.substring(eq + 1); }
            }
        }
        return "";
    }

    private static String jsonErr(String msg) {
        try {
            JSONObject j = new JSONObject();
            j.put("ok", false);
            j.put("error", msg == null ? "未知错误" : msg);
            return j.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"error\"}";
        }
    }

    private static void sendJson(OutputStream out, String status, String json) throws IOException {
        sendText(out, status, "application/json; charset=utf-8", json, null);
    }

    private static void sendText(OutputStream out, String status, String contentType,
                                 String body, String disposition) throws IOException {
        sendBytes(out, status, contentType, (body == null ? "" : body).getBytes(StandardCharsets.UTF_8), disposition);
    }

    private static void sendBytes(OutputStream out, String status, String contentType,
                                  byte[] payload, String disposition) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append("\r\n");
        h.append("Content-Type: ").append(contentType).append("\r\n");
        h.append("Content-Length: ").append(payload.length).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        if (disposition != null) h.append("Content-Disposition: ").append(disposition).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    private static void sendFileStream(OutputStream out, String contentType, File f, String disposition) throws IOException {
        long len = f.length();
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(contentType).append("\r\n");
        h.append("Content-Length: ").append(len).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        if (disposition != null) h.append("Content-Disposition: ").append(disposition).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
        }
        out.flush();
    }

    // ------------------------------------------------------------ diagnostics
    public static String buildDiagnosticBundle(Context ctx, String filterTag) {
        StringBuilder sb = new StringBuilder();
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        ReverseChannel rev = ReverseChannel.get();
        Protocol.Sender sender = Protocol.fromPrefs(ctx);
        sb.append("========================================\n");
        sb.append("ClusterPad v").append(AppConfig.APP_VERSION).append(" 诊断报告  ").append(now).append("\n");
        sb.append("========================================\n");
        sb.append("车型指纹: ").append(VehicleIdentity.capture(ctx).compactSummary()).append("\n");
        sb.append("仪表通道: ").append(rev.isActive() ? "在线 (" + rev.endpoint() + ")" : "离线")
                .append(" | 固件: ").append(rev.firmwareVersionLabel())
                .append(" | 仪表日夜: ").append(rev.oemThemeLabel())
                .append(" | 心跳: ").append(rev.getConnBeats())
                .append(" | 丢帧: ").append(rev.getFramesDropped())
                .append(" | 拒连: ").append(rev.getRejectedPeers()).append("\n");
        sb.append("发送统计: sent=").append(sender.getFramesSent())
                .append(" dedup=").append(sender.getFramesDeduped())
                .append(" drop=").append(sender.getFramesDropped())
                .append(" err=").append(sender.getWriteErrors()).append("\n");
        sb.append("投屏状态: ").append(StreamingController.modeLabel())
                .append(" | 主题: ").append(ThemeState.effectiveTheme(ctx))
                .append(" | 风格: ").append(UiStyle.currentPreset(ctx)).append("\n");
        sb.append("打包素材: ").append(AssetOptions.summary(ctx))
                .append(" | 未刷写变更: ").append(AssetOptions.isDirtySinceFlash(ctx) ? "是" : "否").append("\n");
        sb.append("回滚备份: ").append(BackupManager.hasValidBackup(ctx)
                ? ("有效 (" + BackupManager.originLabel(ctx) + ")") : "未就绪").append("\n");
        sb.append("权限状态: 通知=").append(PermissionAutoGrant.notificationStatusLabel(ctx))
                .append(" | 无障碍=").append(PermissionAutoGrant.accessibilityStatusLabel(ctx))
                .append(" | WRITE_SECURE=").append(PermissionAutoGrant.isWriteSecureGranted(ctx)).append("\n");
        sb.append("当前媒体: ").append(NavNotificationService.lastSongTitle())
                .append(" - ").append(NavNotificationService.lastSongArtist()).append("\n");
        sb.append("\n--- 导航通道详情 ---\n");
        sb.append(NavController.diagnostics(ctx));
        sb.append("\n--- 运行日志");
        if (filterTag != null && !filterTag.isEmpty()) sb.append(" [过滤: ").append(filterTag).append("]");
        sb.append(" ---\n");

        String logs = AppLog.tail(ctx, 200_000);
        if (filterTag == null || filterTag.isEmpty()) {
            sb.append(logs);
        } else {
            String needle = "[" + filterTag + "]";
            int matched = 0;
            for (String l : logs.split("\n")) {
                if (l.contains(needle)) {
                    sb.append(l).append('\n');
                    matched++;
                }
            }
            if (matched == 0) sb.append("(该分类暂无日志)\n");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ Full Phone Web Studio HTML
    private static String buildMobileHtml(String tok) {
        return MobileConsoleHtml.build(tok);
    }
}
