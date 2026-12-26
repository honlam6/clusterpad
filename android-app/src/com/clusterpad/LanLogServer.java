package com.clusterpad;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight on-demand LAN Web Log & Diagnostic Server for phone QR scanning.
 * User taps "📱 导日志" on the head unit -> scans QR code from their phone (same Wi-Fi / hotspot) ->
 * one-tap copy full diagnostic report, filter logs by module, or download .txt file!
 */
public final class LanLogServer {
    public static final int DEFAULT_PORT = 18080;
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
        Thread t = new Thread(this::acceptLoop, "clusterpad-lan-log");
        t.setDaemon(true);
        t.start();
        String url = primaryUrl();
        AppLog.log(appCtx, "LAN", "手机扫码日志服务已启动: " + url);
        return url;
    }

    public synchronized void stop() {
        running = false;
        ServerSocket ss = server;
        server = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        if (appCtx != null) AppLog.log(appCtx, "LAN", "手机扫码日志服务已停止");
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

    /** Returns non-loopback IPv4 addresses sorted with Wi-Fi / hotspot interfaces first. */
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

    /** Render a sharp high-contrast QR Bitmap with 4-module quiet zone for easy phone scanning. */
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

    private void handleClient(Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String reqLine = br.readLine();
            if (reqLine == null || reqLine.isEmpty()) return;
            // Drain headers
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {}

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
            OutputStream out = s.getOutputStream();
            if (!token.equals(reqToken)) {
                sendResponse(out, "403 Forbidden", "text/plain; charset=utf-8",
                        "403: 请在车机 ClusterPad 上扫描最新二维码打开。\n", null);
                return;
            }

            if ("/api/clear".equals(path) && "POST".equalsIgnoreCase(method)) {
                AppLog.clear(appCtx);
                AppLog.log(appCtx, "LAN", "用户已通过手机网页清空日志");
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", "OK", null);
                return;
            }
            if ("/api/bundle".equals(path)) {
                String tag = queryParam(query, "tag");
                String body = buildDiagnosticBundle(appCtx, tag);
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", body, null);
                return;
            }
            if ("/download".equals(path)) {
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                String body = buildDiagnosticBundle(appCtx, "");
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", body,
                        "attachment; filename=\"clusterpad_diag_" + ts + ".txt\"");
                return;
            }
            // Main mobile web UI
            sendResponse(out, "200 OK", "text/html; charset=utf-8", buildMobileHtml(token), null);
        } catch (Throwable ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && kv.substring(0, eq).equals(key)) {
                return kv.substring(eq + 1);
            }
        }
        return "";
    }

    private static void sendResponse(OutputStream out, String status, String contentType,
                                     String body, String disposition) throws IOException {
        byte[] payload = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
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

    public static String buildDiagnosticBundle(Context ctx, String filterTag) {
        StringBuilder sb = new StringBuilder();
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        ReverseChannel rev = ReverseChannel.get();
        Protocol.Sender sender = Protocol.fromPrefs(ctx);
        sb.append("========================================\n");
        sb.append("ClusterPad v3.5 诊断报告  ").append(now).append("\n");
        sb.append("========================================\n");
        sb.append("仪表通道: ").append(rev.isActive() ? "在线 (" + rev.endpoint() + ")" : "离线")
                .append(" | 固件: ").append(rev.firmwareVersionLabel())
                .append(" | 心跳: ").append(rev.getConnBeats())
                .append(" | 丢帧: ").append(rev.getFramesDropped())
                .append(" | 拒连: ").append(rev.getRejectedPeers()).append("\n");
        sb.append("发送统计: sent=").append(sender.getFramesSent())
                .append(" dedup=").append(sender.getFramesDeduped())
                .append(" drop=").append(sender.getFramesDropped())
                .append(" err=").append(sender.getWriteErrors()).append("\n");
        sb.append("地图推流: ").append(StreamingController.modeLabel())
                .append(" | 主题: ").append(ThemeState.effectiveTheme(ctx)).append("\n");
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

    private static String buildMobileHtml(String tok) {
        return "<!DOCTYPE html><html lang='zh-CN'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'>"
                + "<title>ClusterPad 手机排查台</title>"
                + "<style>"
                + "body{margin:0;background:#08101c;color:#e6f0ff;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:14px;}"
                + "h1{font-size:18px;margin:0 0 6px;color:#fff;} .sub{font-size:12px;color:#8aa4c4;margin-bottom:12px;}"
                + ".bar{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:10px;}"
                + "button,a.btn{background:#182a42;color:#e6f0ff;border:1px solid #2e4b70;border-radius:10px;padding:10px 14px;"
                + "font-size:14px;font-weight:600;text-decoration:none;cursor:pointer;}"
                + "button.pri{background:#2575fc;border-color:#63a8ff;color:#fff;}"
                + "button.on{background:#1c4d3a;border-color:#44c78e;color:#9ff7cf;}"
                + "button.dan{background:#3a1b20;border-color:#8a3b44;color:#ffb4ae;}"
                + ".chips{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:10px;}"
                + ".chip{padding:6px 10px;font-size:12px;border-radius:8px;}"
                + ".chip.act{background:#2575fc;border-color:#63a8ff;}"
                + "pre{background:#040911;border:1px solid #1d314a;border-radius:12px;padding:12px;font-size:11px;line-height:1.45;"
                + "overflow:auto;max-height:70vh;white-space:pre-wrap;word-break:break-all;color:#cfe2fa;}"
                + "#toast{position:fixed;bottom:18px;left:50%;transform:translateX(-50%);background:#2575fc;color:#fff;"
                + "padding:9px 18px;border-radius:20px;font-size:13px;display:none;box-shadow:0 4px 16px rgba(0,0,0,.5);}"
                + "</style></head><body>"
                + "<h1>ClusterPad v3.5 局域网排查台</h1>"
                + "<div class='sub'>手机与车机同 Wi-Fi / 热点即可实时查看、一键复制或导出日志发给开发者排查。</div>"
                + "<div class='bar'>"
                + "<button class='pri' onclick='copyAll()'>📋 一键复制完整排查包</button>"
                + "<a class='btn' href='/download?t=" + tok + "'>⬇️ 下载日志 (.txt)</a>"
                + "<button onclick='loadLogs()'>🔄 刷新</button>"
                + "<button id='btnAuto' onclick='toggleAuto()'>⚡ 自动刷新: 关</button>"
                + "<button class='dan' onclick='clearLogs()'>🗑 清空</button>"
                + "</div>"
                + "<div class='chips' id='chips'>"
                + "<button class='chip act' onclick=\"setTag(this,'')\">全部</button>"
                + "<button class='chip' onclick=\"setTag(this,'REV')\">仪表通道</button>"
                + "<button class='chip' onclick=\"setTag(this,'NAV')\">导航</button>"
                + "<button class='chip' onclick=\"setTag(this,'MEDIA')\">歌词封面</button>"
                + "<button class='chip' onclick=\"setTag(this,'MIRROR')\">地图投屏</button>"
                + "<button class='chip' onclick=\"setTag(this,'UPGRADE')\">刷写</button>"
                + "<button class='chip' onclick=\"setTag(this,'SAFETY')\">安全门禁</button>"
                + "<button class='chip' onclick=\"setTag(this,'PERM')\">权限</button>"
                + "</div>"
                + "<pre id='log'>正在加载诊断日志…</pre>"
                + "<div id='toast'></div>"
                + "<script>"
                + "const TOK='" + tok + "'; let curTag=''; let autoTimer=null; let lastText='';"
                + "function toast(m){const t=document.getElementById('toast');t.textContent=m;t.style.display='block';setTimeout(()=>t.style.display='none',2200);}"
                + "function setTag(el,tag){curTag=tag;document.querySelectorAll('.chip').forEach(b=>b.classList.remove('act'));el.classList.add('act');loadLogs();}"
                + "async function loadLogs(){try{const r=await fetch('/api/bundle?t='+TOK+(curTag?'&tag='+curTag:''));"
                + "lastText=await r.text();const pre=document.getElementById('log');pre.textContent=lastText;pre.scrollTop=pre.scrollHeight;}catch(e){toast('连接失败: '+e);}}"
                + "async function copyAll(){if(!lastText) await loadLogs();"
                + "try{if(navigator.clipboard && window.isSecureContext){await navigator.clipboard.writeText(lastText);toast('已复制全部诊断日志！');return;}}catch(e){}"
                + "const ta=document.createElement('textarea');ta.value=lastText;ta.style.position='fixed';ta.style.opacity='0';document.body.appendChild(ta);"
                + "ta.focus();ta.select();try{document.execCommand('copy');toast('已复制全部诊断日志！');}catch(e){toast('复制失败，请点下载 .txt');}"
                + "document.body.removeChild(ta);}"
                + "function toggleAuto(){const b=document.getElementById('btnAuto');if(autoTimer){clearInterval(autoTimer);autoTimer=null;b.classList.remove('on');b.textContent='⚡ 自动刷新: 关';}"
                + "else{autoTimer=setInterval(loadLogs,3000);b.classList.add('on');b.textContent='⚡ 自动刷新: 开(3s)';loadLogs();}}"
                + "async function clearLogs(){if(!confirm('确定清空车机上的历史日志？'))return;await fetch('/api/clear?t='+TOK,{method:'POST'});toast('已清空');loadLogs();}"
                + "loadLogs();"
                + "</script></body></html>";
    }
}
