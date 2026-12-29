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
                Socket s = ss.accept();
                Thread worker = new Thread(() -> handleClient(s), "clusterpad-lan-req");
                worker.setDaemon(true);
                worker.start();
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
                if (req.has("preset")) Cpv5Transport.get().setPreset(req.optString("preset"));
                if (req.has("display")) Cpv5Transport.get().setDisplayEnabled(req.optBoolean("display", true));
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
            j.put("online", rev.isActive());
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
                j.put("tripSummary", "等待 v4.0+ 仪表遥测…");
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
                sp.edit().putString(ThemeState.KEY_THEME_MODE, m).apply();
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
                sp.edit().putBoolean(ThemeState.KEY_BT_LYRICS, j.optBoolean("btLyrics", true)).apply();
            }
            if (j.has("showAlbum")) {
                UiStyle.setShowAlbum(ctx, j.optBoolean("showAlbum", true));
            }
            if (j.has("amapNav")) {
                boolean on = j.optBoolean("amapNav", true);
                sp.edit().putBoolean(ThemeState.KEY_AMAP_NAV, on).apply();
                if (!on) NavController.hideCard(ctx);
            }
            if (j.has("lyricFont")) {
                int v = PixelOps.clamp(j.optInt("lyricFont", 32), 18, 44);
                sp.edit().putInt(UiStyle.KEY_LYRIC_FONT, v).apply();
                UiStyle.sendLyricStyleForce(ctx);
            }
            if (j.has("lyricOffsetMs")) {
                int v = PixelOps.clamp(j.optInt("lyricOffsetMs", 0), -10000, 10000);
                sp.edit().putInt("lyric_offset_ms", v).apply();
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
                TripHistoryStore.archiveCurrent(ctx);
                Protocol.fromPrefs(ctx).send(Protocol.tripReset());
            } else if ("vhal_probe".equals(act)) {
                String rep = VhalProbe.runReadOnlyProbe(ctx);
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("report", rep);
                ok.put("state", buildStateJson(ctx));
                return ok.toString();
            } else if ("reset_wp_day".equals(act)) {
                deleteQuiet(new File(new File(ctx.getFilesDir(), "wallpapers"), "day.png"));
                deleteQuiet(new File(new File(ctx.getFilesDir(), "wallpapers"), "day_src"));
                AssetOptions.markDirty(ctx);
                LiveWallpaperPusher.pushCurrentThemeAsync(ctx, false);
            } else if ("reset_wp_night".equals(act)) {
                deleteQuiet(new File(new File(ctx.getFilesDir(), "wallpapers"), "night.png"));
                deleteQuiet(new File(new File(ctx.getFilesDir(), "wallpapers"), "night_src"));
                AssetOptions.markDirty(ctx);
                LiveWallpaperPusher.pushCurrentThemeAsync(ctx, false);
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
            File wd = new File(ctx.getFilesDir(), "wallpapers");
            if (!wd.exists()) wd.mkdirs();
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
            byte[] png = ImagePipeline.encodeRgbaPng(rendered);
            ImagePipeline.atomicWrite(new File(wd, slot + ".png"), png);
            ImagePipeline.atomicWrite(new File(wd, slot + "_src"), raw);
            ImagePipeline.saveCropSpec(ctx, slot, spec);
            AssetOptions.setWpSource(ctx, AssetOptions.SRC_CUSTOM);
            AssetOptions.markDirty(ctx);
            AppLog.log(ctx, "LAN", "手机控台更新" + ("day".equals(slot) ? "白天" : "夜间")
                    + "壁纸 (1280x480 RGBA PNG, " + (png.length / 1024) + " KB，触发实时热推预览并提醒刷写固定)");
            LiveWallpaperPusher.pushCurrentThemeAsync(ctx, true);
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("msg", ("day".equals(slot) ? "白天" : "夜间")
                    + "壁纸已保存并触发实时热推预览（仅内存生效，满意后请到车机「③ 刷写」固定！）");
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
            File base = new File(ctx.getFilesDir(), "base_update.bin");
            if (!base.isFile()) return jsonErr("车机底包未就绪，请先打开 ClusterPad 主界面等待初始化");
            tmp = File.createTempFile("lan_nomcar_", ".zip", ctx.getCacheDir());
            writeFileBytes(tmp, raw);
            File dst = new File(ctx.getFilesDir(), "nomcar");
            CarModelImporter.Result r = CarModelImporter.importFrom(base, tmp, dst,
                    msg -> AppLog.log(ctx, "LAN", msg));
            if (!r.ok) return jsonErr("车模校验未通过: " + r.message);
            AssetOptions.setCarSource(ctx, AssetOptions.SRC_CUSTOM);
            AssetOptions.markDirty(ctx);
            MainActivity.notifyExternalConfigChanged();
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("msg", "30/30 车模图层已导入 ✓ 需在车机「③ 刷写仪表」重新打包刷写后生效");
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
                File base = new File(ctx.getFilesDir(), "base_update.bin");
                if (!base.isFile()) {
                    carMsg = "（车模跳过：底包未就绪）";
                } else {
                    CarModelImporter.Result r = CarModelImporter.importFrom(
                            base, nomTmp, new File(ctx.getFilesDir(), "nomcar"),
                            msg -> AppLog.log(ctx, "LAN", msg));
                    if (!r.ok) return jsonErr("套装车模校验失败: " + r.message);
                    AssetOptions.setCarSource(ctx, AssetOptions.SRC_CUSTOM);
                    carMsg = " · 车模 30/30 ✓";
                }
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
        return "<!DOCTYPE html><html lang='zh-CN'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'>"
                + "<title>ClusterPad v" + AppConfig.APP_VERSION + " 手机控台</title>"
                + "<style>"
                + "*{box-sizing:border-box}body{margin:0;background:#070e18;color:#e6f0ff;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:12px 12px 60px;}"
                + ".top{display:flex;justify-content:space-between;align-items:center;margin-bottom:10px;}"
                + "h1{font-size:18px;margin:0;color:#fff}.pill{font-size:12px;padding:4px 10px;border-radius:12px;background:#1d2e46;color:#9fc5f8;}"
                + ".pill.ok{background:#0f2e22;color:#72eea2;border:1px solid #267050;}"
                + ".warnbar{background:#3a270c;border:1px solid #b87c24;color:#ffd899;border-radius:12px;padding:10px 12px;font-size:13px;line-height:1.45;margin-bottom:10px;display:none;}"
                + ".tabs{display:flex;gap:6px;margin-bottom:12px;}"
                + ".tab{flex:1;padding:10px 6px;border-radius:10px;background:#122033;color:#9db7d6;border:1px solid #233a56;font-size:14px;font-weight:600;cursor:pointer;}"
                + ".tab.act{background:#2575fc;color:#fff;border-color:#63a8ff;}"
                + ".card{background:#0e1928;border:1px solid #1e324c;border-radius:14px;padding:12px;margin-bottom:10px;}"
                + ".ct{font-size:14px;font-weight:700;color:#8cc2ff;margin:0 0 8px;}"
                + ".row{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-bottom:8px;}"
                + ".row:last-child{margin-bottom:0}"
                + "button,a.btn,label.btn{background:#182a42;color:#e6f0ff;border:1px solid #2e4b70;border-radius:10px;padding:9px 12px;"
                + "font-size:13px;font-weight:600;text-decoration:none;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;}"
                + "button.pri,a.pri{background:#2575fc;border-color:#63a8ff;color:#fff;}"
                + "button.on,a.on{background:#174736;border-color:#3ec98c;color:#9ff7cf;}"
                + "button.dan{background:#3a1b20;border-color:#8a3b44;color:#ffb4ae;}"
                + ".flex1{flex:1}select,input[type=range]{width:100%;}"
                + "select{background:#081220;color:#e6f0ff;border:1px solid #2c4668;border-radius:9px;padding:9px;font-size:13px;}"
                + ".slrow{display:grid;grid-template-columns:76px 1fr 48px;gap:8px;align-items:center;margin:6px 0;font-size:12px;color:#b8cde6;}"
                + ".slval{text-align:right;font-weight:700;color:#fff;}"
                + ".hint{font-size:12px;color:#829cb8;line-height:1.45;margin-top:4px;}"
                + ".cropBox{width:100%;aspect-ratio:8/3;background:#04080f;border:1px solid #355884;border-radius:10px;overflow:hidden;touch-action:none;position:relative;}"
                + "canvas{width:100%;height:100%;display:block;}"
                + ".icgrid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;}"
                + ".iccard{background:#091320;border:1px solid #1f334d;border-radius:10px;padding:8px;text-align:center;}"
                + ".icimg{width:52px;height:52px;object-fit:contain;border-radius:8px;background:#122033;display:block;margin:0 auto 6px;}"
                + ".chips{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:8px;}"
                + ".chip{padding:6px 10px;font-size:12px;border-radius:8px;}"
                + ".chip.act{background:#2575fc;border-color:#63a8ff;}"
                + "pre{background:#040911;border:1px solid #1d314a;border-radius:12px;padding:10px;font-size:11px;line-height:1.45;overflow:auto;max-height:60vh;white-space:pre-wrap;word-break:break-all;color:#cfe2fa;}"
                + ".pane{display:none}.pane.act{display:block}"
                + "#toast{position:fixed;bottom:16px;left:50%;transform:translateX(-50%);background:#2575fc;color:#fff;padding:9px 18px;border-radius:20px;font-size:13px;display:none;z-index:99;box-shadow:0 4px 16px rgba(0,0,0,.55);max-width:92vw;text-align:center;}"
                + "</style></head><body>"
                + "<div class='top'><h1>ClusterPad v" + AppConfig.APP_VERSION + "</h1><span id='pill' class='pill'>连接中…</span></div>"
                + "<div id='dirtyBanner' class='warnbar'>⚠️ 壁纸 / 图标 / 车模已修改，尚未刷入仪表！请到车机 <b>「③ 刷写仪表」</b> 点击生成并刷写后才会在仪表盘生效（刷写前请挂 P 档拉手刹）。</div>"
                + "<div class='tabs'>"
                + "<button class='tab act' onclick='showTab(0,this)'>⚡ 遥控设置</button>"
                + "<button class='tab' onclick='showTab(1,this)'>🎨 壁纸/图标/套装</button>"
                + "<button class='tab' onclick='showTab(2,this)'>📋 日志/OTA</button>"
                + "</div>"

                // ---------------- TAB 0: REMOTE CONTROL ----------------
                + "<div id='p0' class='pane act'>"
                + "<div class='card'><div class='ct'>座舱风格 & 日夜配色</div>"
                + "<div class='row'>"
                + "<button id='pr_sky_balanced' class='flex1' onclick=\"cfg({preset:'sky_balanced'})\">极简全景</button>"
                + "<button id='pr_fusion_pro' class='flex1' onclick=\"cfg({preset:'fusion_pro'})\">全能融合</button>"
                + "<button id='pr_lyric_cinema' class='flex1' onclick=\"cfg({preset:'lyric_cinema'})\">歌词剧场</button>"
                + "</div>"
                + "<div class='row'>"
                + "<button id='th_auto' class='flex1' onclick=\"cfg({themeMode:'auto'})\">跟随车机</button>"
                + "<button id='th_day' class='flex1' onclick=\"cfg({themeMode:'day'})\">白天(黑字)</button>"
                + "<button id='th_night' class='flex1' onclick=\"cfg({themeMode:'night'})\">夜间(白字)</button>"
                + "</div>"
                + "<div class='row'>"
                + "<button id='btnDate' class='flex1' onclick='toggleFlag(\"syncDate\")'>底部日期</button>"
                + "<button id='btnNav' class='flex1' onclick='toggleFlag(\"amapNav\")'>导航卡片</button>"
                + "</div>"
                + "<div id='oemInfo' class='hint'>仪表原生日夜状态读取中…</div></div>"

                + "<div class='card'><div class='ct'>车机 App / 画面投屏到仪表</div>"
                + "<div class='row'><select id='appSel' onchange='pickApp()'><option value=''>当前车机屏幕（不自动跳转）</option></select></div>"
                + "<div class='row'><select id='engSel' onchange=\"cfg({castEngine:this.value})\">"
                + "<option value='auto'>引擎：自动优选（后台优先，失败兜底）</option>"
                + "<option value='amap_surface'>引擎：高德离屏（真后台不抢前台）</option>"
                + "<option value='virtual_display'>引擎：虚拟副屏（实验 · 任意App后台）</option>"
                + "<option value='mediaprojection'>引擎：录屏高速（前台需车机点授权）</option>"
                + "<option value='adb_screencap'>引擎：ADB 截图（兜底优化版）</option>"
                + "</select></div>"
                + "<div class='row'>"
                + "<button id='btnCast' class='pri flex1' onclick='toggleCast()'>开启投屏</button>"
                + "<button id='btnPip' class='flex1' onclick='toggleFlag(\"pipMode\")'>样式：画中画</button>"
                + "<button onclick=\"act('best_pip')\">最佳布局</button>"
                + "<button onclick='probeCast()'>🧪探测</button>"
                + "</div>"
                + "<div class='row'>"
                + "<button id='btnScale' class='flex1' onclick='toggleScale()'>比例：居中裁满</button>"
                + "<button onclick=\"cfg({regionPreset:'full'})\">整屏</button>"
                + "<button onclick=\"cfg({regionPreset:'left67'})\">左侧地图</button>"
                + "<button onclick=\"cfg({regionPreset:'right33'})\">右侧卡片</button>"
                + "</div>"
                + "<div class='slrow'><span>画中画宽</span><input id='slW' type='range' min='220' max='960' oninput='pipChange()'><span id='vW' class='slval'>544</span></div>"
                + "<div class='slrow'><span>画中画高</span><input id='slH' type='range' min='140' max='440' oninput='pipChange()'><span id='vH' class='slval'>300</span></div>"
                + "<div class='slrow'><span>左右位置</span><input id='slX' type='range' min='0' max='1060' oninput='pipChange()'><span id='vX' class='slval'>368</span></div>"
                + "<div class='slrow'><span>上下位置</span><input id='slY' type='range' min='0' max='340' oninput='pipChange()'><span id='vY' class='slval'>108</span></div>"
                + "<div class='slrow'><span>透明度</span><input id='slOp' type='range' min='30' max='100' oninput='pipChange()'><span id='vOp' class='slval'>95%</span></div>"
                + "<div class='slrow'><span>目标帧率</span><input id='slFps' type='range' min='2' max='25' onchange=\"cfg({fps:+this.value})\" oninput=\"document.getElementById('vFps').textContent=this.value+'fps'\"><span id='vFps' class='slval'>12fps</span></div>"
                + "<div id='castInfo' class='hint'>未运行</div>"
                + "<div class='hint'>高德离屏/虚拟副屏可真后台不抢前台；若回退 ADB 截图则抓取当前前台屏幕。点「🧪探测」会把完整能力与测速写入日志。</div></div>"

                + "<div class='card'><div class='ct'>歌词与专辑封面</div>"
                + "<div class='row'>"
                + "<button id='btnLyr' class='flex1' onclick='toggleFlag(\"btLyrics\")'>同步歌词</button>"
                + "<button id='btnAlb' class='flex1' onclick='toggleFlag(\"showAlbum\")'>专辑封面/歌名</button>"
                + "<button onclick=\"act('test_lyric')\">测试歌词</button>"
                + "</div>"
                + "<div class='slrow'><span>歌词字号</span><input id='slFont' type='range' min='18' max='44' onchange=\"cfg({lyricFont:+this.value})\" oninput=\"document.getElementById('vFont').textContent=this.value+'px'\"><span id='vFont' class='slval'>32px</span></div>"
                + "<div class='row'>"
                + "<button class='flex1' onclick='stepOff(-500)'>偏移 -0.5s</button>"
                + "<span id='vOff' style='min-width:60px;text-align:center;font-weight:700'>0.0s</span>"
                + "<button class='flex1' onclick='stepOff(500)'>偏移 +0.5s</button>"
                + "</div>"
                + "<div id='songInfo' class='hint'>当前歌曲：无</div></div>"
                + "<div id='vehCard' class='card'><div class='ct'>当前车型与风险提示</div>"
                + "<div id='vehInfo' class='hint'>读取中…</div>"
                + "<div class='hint'>仅限个人学习研究，行车切勿操作；异常黑屏可用 FAT32 U 盘 + 官方回滚包恢复。</div></div>"
                + "</div>"

                // ---------------- TAB 1: WALLPAPER CROPPER / ICONS / CAR MODEL / THEME PACKS ----------------
                + "<div id='p1' class='pane'>"
                + "<div class='card'><div class='ct'>1. 仪表壁纸裁切上传（严格 1280×480 · 8-bit RGBA PNG）</div>"
                + "<div class='row'>"
                + "<button id='slotDay' class='pri flex1' onclick=\"setWpSlot('day')\">白天壁纸 (Bg_2)</button>"
                + "<button id='slotNight' class='flex1' onclick=\"setWpSlot('night')\">夜间壁纸 (Bg_1)</button>"
                + "</div>"
                + "<div class='row'>"
                + "<label class='btn flex1'>📷 从手机相册选图<input id='wpFile' type='file' accept='image/png,image/jpeg,image/webp,image/gif,image/bmp' style='display:none' onchange='onWpFile(this)'></label>"
                + "<button class='pri flex1' onclick='uploadWp()'>✂️ 裁切并上传到车机</button>"
                + "</div>"
                + "<div class='cropBox'><canvas id='cropCv' width='640' height='240'></canvas></div>"
                + "<div class='slrow'><span>缩放比例</span><input id='cropZoom' type='range' min='100' max='400' value='100' oninput='setCropZoom(this.value/100)'><span id='vZoom' class='slval'>1.00×</span></div>"
                + "<div class='row'>"
                + "<button class='flex1' onclick='resetCrop()'>自动居中</button>"
                + "<button class='dan flex1' onclick=\"act(wpSlot==='day'?'reset_wp_day':'reset_wp_night')\">恢复内置壁纸</button>"
                + "</div>"
                + "<div class='row'>"
                + "<button class='on flex1' onclick=\"act('live_wp_push')\">⚡ 热推预览到仪表(v3.9+)</button>"
                + "<button class='flex1' onclick=\"act('live_wp_clear')\">恢复刷写底图</button>"
                + "</div>"
                + "<div id='liveWpHint' class='hint'>上传后自动尝试热推预览（仅内存生效，断电重启需重连补推）；满意后请到车机「③ 刷写」固定。iPhone 请用 JPG/PNG。</div></div>"

                + "<div class='card'><div class='ct'>2. 驾驶模式图标（收 256×256 → 自动合成 158×39 / 67×25）</div>"
                + "<div class='icgrid'>"
                + "<div class='iccard'><img id='img_eco' class='icimg'><div style='font-size:12px;margin-bottom:6px'>经济 ECO</div>"
                + "<label class='btn' style='width:100%;padding:6px;margin-bottom:4px'>选图<input type='file' accept='image/png,image/jpeg,image/webp,image/bmp' style='display:none' onchange=\"uploadIcon('eco',this)\"></label>"
                + "<button class='dan' style='width:100%;padding:4px;font-size:11px' onclick=\"act('reset_icon_eco')\">恢复默认</button></div>"
                + "<div class='iccard'><img id='img_std' class='icimg'><div style='font-size:12px;margin-bottom:6px'>标准 STD</div>"
                + "<label class='btn' style='width:100%;padding:6px;margin-bottom:4px'>选图<input type='file' accept='image/png,image/jpeg,image/webp,image/bmp' style='display:none' onchange=\"uploadIcon('std',this)\"></label>"
                + "<button class='dan' style='width:100%;padding:4px;font-size:11px' onclick=\"act('reset_icon_std')\">恢复默认</button></div>"
                + "<div class='iccard'><img id='img_spt' class='icimg'><div style='font-size:12px;margin-bottom:6px'>运动 SPT</div>"
                + "<label class='btn' style='width:100%;padding:6px;margin-bottom:4px'>选图<input type='file' accept='image/png,image/jpeg,image/webp,image/bmp' style='display:none' onchange=\"uploadIcon('spt',this)\"></label>"
                + "<button class='dan' style='width:100%;padding:4px;font-size:11px' onclick=\"act('reset_icon_spt')\">恢复默认</button></div>"
                + "</div>"
                + "<div class='hint'>同样需在车机「③ 刷写仪表」重新打包并刷写后生效。</div></div>"

                + "<div class='card'><div class='ct'>3. 30 层车模 & 完整主题套装 (.zip)</div>"
                + "<div class='row'>"
                + "<label class='btn flex1'>🚗 上传 30 层车模 (.zip)<input type='file' accept='.zip,application/zip' style='display:none' onchange='uploadNomCar(this)'></label>"
                + "</div>"
                + "<div class='row'>"
                + "<a class='btn pri flex1' href='/api/pack/export?t=" + tok + "'>📦 打包下载当前套装 (.zip)</a>"
                + "<label class='btn on flex1'>📥 导入主题套装 (.zip)<input type='file' accept='.zip,application/zip' style='display:none' onchange='importPack(this)'></label>"
                + "</div>"
                + "<div class='row'><button class='flex1' onclick='toggleSpec()'>📐 展开/收起 全部素材尺寸与 30 层车灯坐标偏移表</button></div>"
                + "<pre id='specBox' style='display:none;max-height:260px'></pre>"
                + "<div id='packHint' class='hint'>套装支持 wallpapers/day|night.png、icons/eco|std|spt.png、nomcar/*.png（也兼容子目录里的 Bg_1/Bg_2.png）。</div></div>"

                + "<div class='card'><div class='ct'>4. 在线主题套装库（敬请期待）</div>"
                + "<div class='hint'>后续版本将提供多套精选壁纸 / 图标 / 30 层车模一键下载切换。</div></div>"
                + "</div>"

                // ---------------- TAB 2: DIAGNOSTICS & OTA EXTRACT ----------------
                + "<div id='p2' class='pane'>"
                + "<div class='card'><div class='ct'>提取 OTA 仪表盘包 & 车型指纹发给作者</div>"
                + "<div class='row'>"
                + "<button class='pri flex1' onclick='scanOta(true)'>📦 扫描并提取 OTA 包</button>"
                + "<button class='flex1' onclick='scanOta(false)'>🪪 仅导出车型指纹</button>"
                + "</div>"
                + "<div class='row' style='font-size:12px'><label style='display:flex;align-items:center;gap:6px'><input id='cbRedact' type='checkbox'> 脱敏导出（隐藏 VIN / MAC / 序列号，发公开群/Issue 建议勾选）</label></div>"
                + "<div class='row'><a id='btnDlOta' class='btn on flex1' href='/api/ota/download?t=" + tok + "' style='display:none'>⬇️ 下载最新 OTA 提取包到手机</a></div>"
                + "<div class='row'><a id='btnDlApk' class='btn pri flex1' href='/api/update/apk?t=" + tok + "' style='display:none'>⬇️ 下载车机缓存的新版 APK</a></div>"
                + "<div id='otaHint' class='hint'>默认不脱敏；下载后可通过网盘 / 群 / 邮箱发给作者用于新车型适配。</div></div>"

                + "<div class='row'>"
                + "<button class='pri' onclick='copyAll()'>📋 一键复制日志</button>"
                + "<a class='btn' href='/download?t=" + tok + "'>⬇️ 下载 .txt</a>"
                + "<button onclick='loadLogs()'>🔄 刷新</button>"
                + "<button id='btnAuto' onclick='toggleAuto()'>⚡ 自动刷新: 关</button>"
                + "<button class='dan' onclick='clearLogs()'>🗑 清空</button>"
                + "</div>"
                + "<div class='chips'>"
                + "<button class='chip act' onclick=\"setTag(this,'')\">全部</button>"
                + "<button class='chip' onclick=\"setTag(this,'REV')\">仪表通道</button>"
                + "<button class='chip' onclick=\"setTag(this,'NAV')\">导航</button>"
                + "<button class='chip' onclick=\"setTag(this,'MEDIA')\">歌词封面</button>"
                + "<button class='chip' onclick=\"setTag(this,'MIRROR')\">投屏</button>"
                + "<button class='chip' onclick=\"setTag(this,'LAN')\">手机控台</button>"
                + "<button class='chip' onclick=\"setTag(this,'OTA')\">OTA提取</button>"
                + "<button class='chip' onclick=\"setTag(this,'MAPSURF')\">离屏地图</button>"
                + "<button class='chip' onclick=\"setTag(this,'VDISP')\">虚拟副屏</button>"
                + "<button class='chip' onclick=\"setTag(this,'WP_LIVE')\">壁纸热推</button>"
                + "<button class='chip' onclick=\"setTag(this,'CAST_PROBE')\">投屏探测</button>"
                + "<button class='chip' onclick=\"setTag(this,'UPDATE')\">更新</button>"
                + "<button class='chip' onclick=\"setTag(this,'UPGRADE')\">刷写</button>"
                + "</div>"
                + "<pre id='log'>正在加载诊断日志…</pre>"
                + "</div>"

                + "<div id='toast'></div>"
                + "<script>"
                + "const TOK='" + tok + "'; let ST={}; let curTag=''; let autoTimer=null; let lastText=''; let pipTimer=null; let specLoaded=false;"
                + "let wpSlot='day', wpFileObj=null, wpImg=null, cCx=0.5, cCy=0.5, cZoom=1.0, dragging=false, lx=0, ly=0;"
                + "function toast(m){const t=document.getElementById('toast');t.textContent=m;t.style.display='block';clearTimeout(t._tm);t._tm=setTimeout(()=>t.style.display='none',3600);}"
                + "function showTab(i,el){document.querySelectorAll('.pane').forEach((p,idx)=>p.classList.toggle('act',idx===i));document.querySelectorAll('.tab').forEach(b=>b.classList.remove('act'));el.classList.add('act');if(i===1)refreshAssets();if(i===2)loadLogs();}"
                + "async function api(p,body){const r=await fetch(p+(p.includes('?')?'&':'?')+'t='+TOK,body!==undefined?{method:'POST',body:typeof body==='string'?body:JSON.stringify(body)}:{});return r.json();}"
                + "async function refreshState(){try{ST=await api('/api/state');renderState();}catch(e){}}"
                + "function setOn(id,on){const e=document.getElementById(id);if(e)e.classList.toggle('on',!!on);}"
                + "function setPri(id,on){const e=document.getElementById(id);if(e)e.classList.toggle('pri',!!on);}"
                + "function renderState(){"
                + "const pl=document.getElementById('pill');pl.textContent=ST.online?('在线 · '+ST.fw):'等待仪表连入';pl.className='pill'+(ST.online?' ok':'');"
                + "document.getElementById('dirtyBanner').style.display=ST.dirty?'block':'none';"
                + "['sky_balanced','fusion_pro','lyric_cinema'].forEach(p=>setPri('pr_'+p,ST.preset===p));"
                + "['auto','day','night'].forEach(m=>setPri('th_'+m,ST.themeMode===m));"
                + "setOn('btnDate',ST.syncDate);setOn('btnNav',ST.amapNav);setOn('btnLyr',ST.btLyrics);setOn('btnAlb',ST.showAlbum);"
                + "document.getElementById('oemInfo').textContent='仪表硬件日夜: '+ST.oemTheme+' · 当前生效: '+(ST.effectiveTheme==='day'?'白天(黑字)':'夜间(白字)');"
                + "const bc=document.getElementById('btnCast');bc.textContent=ST.casting?'停止投屏':'开启投屏';bc.className=(ST.casting?'dan':'pri')+' flex1';"
                + "document.getElementById('btnPip').textContent=ST.pipMode?'样式：画中画':'样式：全屏';"
                + "document.getElementById('btnScale').textContent=ST.scaleMode==='contain'?'比例：完整不变形':'比例：居中裁满';"
                + "document.getElementById('slW').value=ST.pipW||544;document.getElementById('vW').textContent=(ST.pipW||544)+'px';"
                + "document.getElementById('slH').value=ST.pipH||300;document.getElementById('vH').textContent=(ST.pipH||300)+'px';"
                + "document.getElementById('slX').value=ST.pipX||368;document.getElementById('vX').textContent=ST.pipX||0;"
                + "document.getElementById('slY').value=ST.pipY||108;document.getElementById('vY').textContent=ST.pipY||0;"
                + "document.getElementById('slOp').value=ST.pipOpacity||95;document.getElementById('vOp').textContent=(ST.pipOpacity||95)+'%';"
                + "document.getElementById('slFps').value=ST.fps||12;document.getElementById('vFps').textContent=(ST.fps||12)+'fps';"
                + "document.getElementById('slFont').value=ST.lyricFont||32;document.getElementById('vFont').textContent=(ST.lyricFont||32)+'px';"
                + "const off=(ST.lyricOffsetMs||0)/1000;document.getElementById('vOff').textContent=(off>0?'+':'')+off.toFixed(1)+'s';"
                + "document.getElementById('castInfo').textContent='状态: '+ST.castLabel+' · 区域: '+ST.regionLabel+' · 目标: '+ST.targetLabel;"
                + "document.getElementById('engSel').value=ST.castEngine||'auto';"
                + "const lw=document.getElementById('liveWpHint');if(lw&&ST.liveWpStatus)lw.textContent=ST.liveWpStatus;"
                + "document.getElementById('songInfo').textContent='当前歌曲: '+(ST.song?ST.song+(ST.artist?' - '+ST.artist:''):'无');"
                + "document.getElementById('vehInfo').textContent=(ST.vehicleSummary||'未知')+' | 打包素材: '+(ST.assetSummary||'');"
                + "const bo=document.getElementById('btnDlOta');bo.style.display=ST.otaReady?'inline-flex':'none';if(ST.otaReady)bo.textContent='⬇️ 下载 '+ST.otaName+' ('+ST.otaSizeKb+' KB)';"
                + "document.getElementById('btnDlApk').style.display=ST.updateApkReady?'inline-flex':'none';"
                + "const sel=document.getElementById('appSel');if(sel.options.length>1)sel.value=ST.targetPkg||'';"
                + "}"
                + "async function probeCast(){toast('正在探测高德离屏/虚拟副屏/截图速度…');const r=await api('/api/cast/probe',{});if(r.ok){toast('探测完成，已写入日志！');document.getElementById('castInfo').textContent=(r.report||'').split('\\n').slice(1,4).join(' | ');}}"
                + "async function toggleSpec(){const box=document.getElementById('specBox');if(box.style.display!=='none'){box.style.display='none';return;}box.style.display='block';if(specLoaded)return;box.textContent='加载中…';try{const d=await api('/api/assets/spec');let s='=== 壁纸/装饰/图标 ===\\n';d.general.forEach(x=>s+=x.name+' | '+x.size+' | '+x.pos+' | '+x.note+'\\n');s+='\\n=== 30层车模与车灯 (原厂 → 定制 | Δ偏移) ===\\n';d.nomcar.forEach(x=>s+=x.name+' | '+x.size+' | '+x.stock+' → '+x.custom+' | Δ'+x.shift+'\\n');box.textContent=s;specLoaded=true;}catch(e){box.textContent='加载失败';}}"
                + "async function cfg(obj){const r=await api('/api/config',obj);if(r.ok){ST=r.state;renderState();toast('已同步到车机与仪表');}else toast(r.error||'失败');}"
                + "async function act(a){const r=await api('/api/action',{action:a});if(r.ok){ST=r.state;renderState();refreshAssets();toast('操作完成');}else toast(r.error||'失败');}"
                + "function toggleFlag(k){const o={};o[k]=!ST[k];cfg(o);}"
                + "function toggleCast(){act(ST.casting?'cast_stop':'cast_start');}"
                + "function toggleScale(){cfg({scaleMode:ST.scaleMode==='contain'?'cover':'contain'});}"
                + "function stepOff(d){cfg({lyricOffsetMs:(ST.lyricOffsetMs||0)+d});}"
                + "function pipChange(){const w=+document.getElementById('slW').value,h=+document.getElementById('slH').value,x=+document.getElementById('slX').value,y=+document.getElementById('slY').value,op=+document.getElementById('slOp').value;"
                + "document.getElementById('vW').textContent=w+'px';document.getElementById('vH').textContent=h+'px';document.getElementById('vX').textContent=x;document.getElementById('vY').textContent=y;document.getElementById('vOp').textContent=op+'%';"
                + "clearTimeout(pipTimer);pipTimer=setTimeout(()=>cfg({pipW:w,pipH:h,pipX:x,pipY:y,pipOpacity:op}),120);}"
                + "async function loadApps(){try{const r=await api('/api/apps');if(!r.ok)return;const sel=document.getElementById('appSel');"
                + "sel.innerHTML='<option value=\"\">当前车机屏幕（不自动跳转）</option>';"
                + "r.apps.forEach(a=>{const o=document.createElement('option');o.value=a.pkg;o.textContent=a.label+' ('+a.pkg+')';sel.appendChild(o);});"
                + "sel.value=ST.targetPkg||'';}catch(e){}}"
                + "function pickApp(){const sel=document.getElementById('appSel');const opt=sel.options[sel.selectedIndex];"
                + "const lbl=sel.value?opt.textContent.replace(/ \\([^)]*\\)$/,'') : '当前车机屏幕';cfg({targetPkg:sel.value,targetLabel:lbl});}"
                + "async function scanOta(incOta){toast(incOta?'正在扫描车机 OTA 目录，请稍候…':'正在采集车型指纹…');"
                + "const redact=!!document.getElementById('cbRedact').checked;"
                + "const r=await api('/api/ota/scan',{includeOta:incOta,redact:redact});"
                + "if(r.ok){ST=r.state;renderState();document.getElementById('otaHint').textContent=r.msg;toast(r.msg);}else toast(r.error||'扫描失败');}"
                // ---- Wallpaper Canvas Cropper ----
                + "function setWpSlot(s){if(wpSlot===s)return;wpSlot=s;wpFileObj=null;document.getElementById('wpFile').value='';setPri('slotDay',s==='day');setPri('slotNight',s==='night');loadExistingWp();}"
                + "function loadExistingWp(){const img=new Image();img.onload=()=>{wpImg=img;cCx=0.5;cCy=0.5;cZoom=1;document.getElementById('cropZoom').value=100;document.getElementById('vZoom').textContent='1.00×';drawCrop();};"
                + "img.onerror=()=>{wpImg=null;drawCrop();};img.src='/api/asset?name='+wpSlot+'&t='+TOK+'&_='+Date.now();}"
                + "function onWpFile(inp){const f=inp.files&&inp.files[0];if(!f)return;wpFileObj=f;const img=new Image();img.onload=()=>{wpImg=img;cCx=0.5;cCy=0.5;cZoom=1;document.getElementById('cropZoom').value=100;document.getElementById('vZoom').textContent='1.00×';drawCrop();};img.onerror=()=>{wpFileObj=null;toast('图片无法解码（若为 iPhone HEIC 请截图或转成 JPG/PNG）');};img.src=URL.createObjectURL(f);}"
                + "function setCropZoom(z){cZoom=Math.max(1,Math.min(4,z));document.getElementById('vZoom').textContent=cZoom.toFixed(2)+'×';clampCrop();drawCrop();}"
                + "function resetCrop(){cCx=0.5;cCy=0.5;setCropZoom(1);document.getElementById('cropZoom').value=100;}"
                + "function clampCrop(){if(!wpImg)return;const cw=640,ch=240,sw=wpImg.width,sh=wpImg.height,sc=Math.max(cw/sw,ch/sh)*cZoom;"
                + "const hw=cw/(2*sc*sw),hh=ch/(2*sc*sh);cCx=hw>=0.5?0.5:Math.max(hw,Math.min(1-hw,cCx));cCy=hh>=0.5?0.5:Math.max(hh,Math.min(1-hh,cCy));}"
                + "function drawCrop(){const cv=document.getElementById('cropCv'),ctx=cv.getContext('2d');ctx.fillStyle='#050a12';ctx.fillRect(0,0,640,240);"
                + "if(!wpImg){ctx.fillStyle='#6c88ab';ctx.font='16px sans-serif';ctx.textAlign='center';ctx.fillText('点击上方「从手机相册选图」开始 1280×480 裁切',320,124);return;}"
                + "clampCrop();const sw=wpImg.width,sh=wpImg.height,sc=Math.max(640/sw,240/sh)*cZoom,iw=sw*sc,ih=sh*sc;"
                + "ctx.drawImage(wpImg,320-cCx*iw,120-cCy*ih,iw,ih);"
                + "ctx.strokeStyle='rgba(255,255,255,0.28)';ctx.lineWidth=1;for(let i=1;i<=2;i++){ctx.beginPath();ctx.moveTo(640*i/3,0);ctx.lineTo(640*i/3,240);ctx.moveTo(0,240*i/3);ctx.lineTo(640,240*i/3);ctx.stroke();}}"
                + "const cvEl=document.getElementById('cropCv');"
                + "function pt(e){const t=e.touches?e.touches[0]:e;return [t.clientX,t.clientY];}"
                + "cvEl.addEventListener('pointerdown',e=>{if(!wpImg)return;dragging=true;[lx,ly]=pt(e);cvEl.setPointerCapture(e.pointerId);});"
                + "cvEl.addEventListener('pointermove',e=>{if(!dragging||!wpImg)return;const [x,y]=pt(e);const dx=(x-lx)*(640/cvEl.clientWidth),dy=(y-ly)*(240/cvEl.clientHeight);lx=x;ly=y;"
                + "const sc=Math.max(640/wpImg.width,240/wpImg.height)*cZoom;cCx-=dx/(wpImg.width*sc);cCy-=dy/(wpImg.height*sc);clampCrop();drawCrop();});"
                + "cvEl.addEventListener('pointerup',()=>dragging=false);cvEl.addEventListener('pointercancel',()=>dragging=false);"
                + "async function uploadWp(){if(!wpFileObj){toast('请先从手机相册选择一张图片');return;}toast('正在上传并生成 1280×480 RGBA PNG…');"
                + "const r=await fetch('/api/upload/wallpaper?slot='+wpSlot+'&cx='+cCx.toFixed(4)+'&cy='+cCy.toFixed(4)+'&zoom='+cZoom.toFixed(3)+'&t='+TOK,{method:'POST',body:wpFileObj});"
                + "const j=await r.json();if(j.ok){ST=j.state;wpFileObj=null;document.getElementById('wpFile').value='';renderState();loadExistingWp();toast(j.msg);}else toast(j.error||'上传失败');}"
                + "async function uploadIcon(slot,inp){const f=inp.files&&inp.files[0];if(!f)return;toast('正在规范化图标…');"
                + "const r=await fetch('/api/upload/icon?slot='+slot+'&t='+TOK,{method:'POST',body:f});const j=await r.json();"
                + "if(j.ok){ST=j.state;renderState();refreshAssets();toast(j.msg);}else toast(j.error||'失败');inp.value='';}"
                + "async function uploadNomCar(inp){const f=inp.files&&inp.files[0];if(!f)return;toast('正在校验 30 层车模…');"
                + "const r=await fetch('/api/upload/nomcar?t='+TOK,{method:'POST',body:f});const j=await r.json();"
                + "if(j.ok){ST=j.state;renderState();toast(j.msg);}else toast(j.error||'车模校验失败');inp.value='';}"
                + "async function importPack(inp){const f=inp.files&&inp.files[0];if(!f)return;toast('正在校验并导入主题套装…');"
                + "const r=await fetch('/api/pack/import?t='+TOK,{method:'POST',body:f});const j=await r.json();"
                + "if(j.ok){ST=j.state;renderState();refreshAssets();toast(j.msg);}else toast(j.error||'导入失败');inp.value='';}"
                + "function refreshAssets(){const q='&t='+TOK+'&_='+Date.now();['eco','std','spt'].forEach(s=>{document.getElementById('img_'+s).src='/api/asset?name='+s+q;});if(!wpFileObj)loadExistingWp();}"
                // ---- Logs ----
                + "function setTag(el,tag){curTag=tag;document.querySelectorAll('.chip').forEach(b=>b.classList.remove('act'));el.classList.add('act');loadLogs();}"
                + "async function loadLogs(){try{const r=await fetch('/api/bundle?t='+TOK+(curTag?'&tag='+curTag:''));lastText=await r.text();const pre=document.getElementById('log');pre.textContent=lastText;pre.scrollTop=pre.scrollHeight;}catch(e){toast('连接失败: '+e);}}"
                + "async function copyAll(){if(!lastText)await loadLogs();try{if(navigator.clipboard&&window.isSecureContext){await navigator.clipboard.writeText(lastText);toast('已复制全部诊断日志！');return;}}catch(e){}"
                + "const ta=document.createElement('textarea');ta.value=lastText;ta.style.position='fixed';ta.style.opacity='0';document.body.appendChild(ta);ta.focus();ta.select();try{document.execCommand('copy');toast('已复制全部诊断日志！');}catch(e){toast('请点击下载 .txt');}document.body.removeChild(ta);}"
                + "function toggleAuto(){const b=document.getElementById('btnAuto');if(autoTimer){clearInterval(autoTimer);autoTimer=null;b.classList.remove('on');b.textContent='⚡ 自动刷新: 关';}"
                + "else{autoTimer=setInterval(loadLogs,3000);b.classList.add('on');b.textContent='⚡ 自动刷新: 开(3s)';loadLogs();}}"
                + "async function clearLogs(){if(!confirm('确定清空历史日志？'))return;await fetch('/api/clear?t='+TOK,{method:'POST'});toast('已清空');loadLogs();}"
                + "refreshState().then(loadApps);setInterval(refreshState,4000);"
                + "</script></body></html>";
    }
}
