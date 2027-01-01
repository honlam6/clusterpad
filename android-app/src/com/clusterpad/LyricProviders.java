package com.clusterpad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Multi-source synced lyric lookup with strict title/artist/duration verification. */
public class LyricProviders {
    public static class Candidate {
        public final String source, title, artist, lyric;
        public final long durationMs;
        public final int lines;
        Candidate(String source, String title, String artist, long durationMs, String lyric) {
            this.source = source; this.title = title; this.artist = artist;
            this.durationMs = durationMs; this.lyric = lyric;
            this.lines = countLines(lyric);
        }
    }

    private static final Pattern TIME_LINE = Pattern.compile("\\[\\d+:\\d+(?:[.:]\\d+)?\\]");

    public static int countLines(String raw) {
        if (raw == null) return 0;
        int n = 0;
        for (String line : raw.split("\\r?\\n")) {
            if (TIME_LINE.matcher(line.trim()).find()) n++;
        }
        return n;
    }

    public static boolean hasTimedLyric(String raw) {
        return raw != null && countLines(raw) > 0;
    }

    public static String prefKey(String songKey) {
        return "chosen_lrc_" + sha1(songKey == null ? "" : songKey).substring(0, 20);
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    public static String cleanSongTitle(String s) {
        if (s == null) return "";
        String t = s.replace("\uD83C\uDD74", "").trim();
        t = t.replaceFirst("^\\s*\\d{1,3}\\s*[.、\\-_)]\\s*", "");
        t = t.replaceFirst("(?i)\\.(mp3|flac|m4a|aac|ogg|wav|ape|wma|opus|mp4)$", "");
        return t.trim();
    }

    public static String stripParen(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s*[(（\\[【].*?[)）\\]】]", "").trim();
    }

    private static final String[] VARIANT_MARKERS = {
            "live", "dj", "remix", "cover", "inst", "karaoke",
            "伴奏", "翻唱", "现场", "片段", "铃声", "纯音乐", "加速", "降速", "变调",
            "串烧", "混音", "舞曲", "电音", "改编", "女声版", "男声版", "钢琴版", "吉他版", "架子鼓"
    };

    private static final String T2S_TRAD = "張學愛聽說這個們來時間會對過還開關實現電聲樂詞為與從無風雲夢淚遠記憶選擇讓請謝誰麼樣點線頭長門馬鳥魚車東見覺視親戀願陽陰氣體麗華國語讀書畫寫詩戲劇場館園島嶼峽嶺橋鐵銀錢賣買費貴價輛輪轉運達進邊裡裏後內舊壞變換給帶幫應該夠沒嗎妳雖卻總經將著處蓋吳宮衛計賁黃譚鍾溫榮薊莊呼習諸項荊蒼喬閻蔣養況單強歸孫鄧欒闕蘆稅顧閔韓鬱蕭滿酈簡羅鄭貝紅帥於龍豐傑龔湯賴連顏鄔鬥竇鄒蘭烏厙緱壽許鞏嚴晉別區祿談葉魯暢聶婁勞終廣鈄鈕紀寧龐繆蘇叢陸齊懷萬駱雙藺闞倫農盧歐郟鮑聞楊藍權黨須劉師畢儲馮趙貢遲賈賀陳韋饒厲";
    private static final String T2S_SIMP = "张学爱听说这个们来时间会对过还开关实现电声乐词为与从无风云梦泪远记忆选择让请谢谁么样点线头长门马鸟鱼车东见觉视亲恋愿阳阴气体丽华国语读书画写诗戏剧场馆园岛屿峡岭桥铁银钱卖买费贵价辆轮转运达进边里里后内旧坏变换给带帮应该够没吗你虽却总经将着处盖吴宫卫计贲黄谭钟温荣蓟庄延习诸项荆苍乔阎蒋养况单强归孙邓栾阙芦税顾闵韩郁萧满郦简罗郑贝红帅于龙丰杰龚汤赖连颜邬斗窦邹兰乌厍缑寿许巩严晋别区禄谈叶鲁畅聂娄劳终广钭钮纪宁庞缪苏丛陆齐怀万骆双蔺阚伦农卢欧郏鲍闻杨蓝权党须刘师毕储冯赵贡迟贾贺陈韦饶厉";

    private static String toSimplified(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int idx = T2S_TRAD.indexOf(c);
            char mapped = idx >= 0 ? T2S_SIMP.charAt(idx) : c;
            if (out == null) {
                if (mapped != c) {
                    out = new StringBuilder(s.length());
                    out.append(s, 0, i);
                    out.append(mapped);
                }
            } else {
                out.append(mapped);
            }
        }
        return out == null ? s : out.toString();
    }

    public static String norm(String s) {
        if (s == null) return "";
        String folded = java.text.Normalizer.normalize(toSimplified(s), java.text.Normalizer.Form.NFKC)
                .toLowerCase(java.util.Locale.ROOT);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(c);
            else if (c > 0x2E7F) b.append(c);
        }
        return b.toString();
    }

    private static final Pattern[] VARIANT_PATTERNS = buildVariantPatterns();

    private static Pattern[] buildVariantPatterns() {
        java.util.List<Pattern> out = new java.util.ArrayList<>();
        for (String marker : VARIANT_MARKERS) {
            if (marker.codePoints().allMatch(cp -> cp < 128)) {
                out.add(Pattern.compile("(?<![a-z0-9])" + Pattern.quote(marker) + "(?![a-z0-9])"));
            }
        }
        return out.toArray(new Pattern[0]);
    }

    private static boolean hasVariantMarker(String s) {
        if (s == null) return false;
        String low = s.toLowerCase(java.util.Locale.ROOT);
        for (Pattern p : VARIANT_PATTERNS) if (p.matcher(low).find()) return true;
        for (String marker : VARIANT_MARKERS) {
            if (!marker.codePoints().allMatch(cp -> cp < 128) && low.contains(marker)) return true;
        }
        return false;
    }

    /** Conservative recording matcher: rejects wrong-duration / variant / wrong-artist lyrics. */
    public static int score(String wantTitle, String wantArtist, long wantDurMs,
                            String candTitle, String candArtist, long candDurMs) {
        String wt = norm(stripParen(wantTitle));
        String ct = norm(stripParen(candTitle));
        if (wt.isEmpty() || ct.isEmpty()) return 0;
        // A live/DJ/remix/cover version has different line timings; never let it win unless
        // the observed title explicitly carries the same kind of marker.
        boolean wantVariant = hasVariantMarker(wantTitle);
        boolean candVariant = hasVariantMarker(candTitle);
        if (wantVariant != candVariant) return 0;
        int score = 0;
        if (ct.equals(wt)) score += 100;
        else if (ct.contains(wt) || wt.contains(ct)) {
            int minL = Math.min(ct.length(), wt.length());
            int maxL = Math.max(ct.length(), wt.length());
            if (minL * 2 >= maxL) score += 60;
        }
        if (score == 0) return 0;
        if (wantArtist != null && !wantArtist.isEmpty()) {
            String wa = norm(wantArtist), ca = norm(candArtist == null ? "" : candArtist);
            if (!ca.isEmpty()) {
                if (!(wa.contains(ca) || ca.contains(wa))) return 0;
                score += 40;
            }
        }
        if (wantDurMs > 2000 && candDurMs > 2000) {
            long diff = Math.abs(wantDurMs - candDurMs);
            if (diff > 6000) return 0; // different recording/edit -> timing would drift
            if (diff <= 2200) score += 25;
            else score += 8;
        }
        return score;
    }

    /** Best verified synced lyric for the song; tries NetEase, QQ Music and LRCLIB. */
    public static String fetchBest(String title, String artist, long durationMs) {
        String clean = cleanSongTitle(title);
        String bare = stripParen(clean);
        String[] titles = bare.equals(clean) ? new String[]{clean} : new String[]{clean, bare};
        for (String t : titles) {
            String raw = netEaseBest(t, artist, durationMs);
            if (hasTimedLyric(raw)) return raw;
            raw = qqBest(t, artist, durationMs);
            if (hasTimedLyric(raw)) return raw;
            if (!artist.isEmpty()) {
                raw = qqBest(t, "", durationMs);
                if (hasTimedLyric(raw)) return raw;
            }
            raw = lrclibBest(t, artist, durationMs);
            if (hasTimedLyric(raw)) return raw;
        }
        return null;
    }

    /** Candidate list for manual selection in the app; sorted by confidence. */
    public static List<Candidate> searchAll(String title, String artist, long durationMs) throws Exception {
        String clean = cleanSongTitle(title);
        String bare = stripParen(clean);
        String wt = norm(stripParen(clean));
        String wa = norm(artist);
        List<Candidate> out = new ArrayList<>();
        // NetEase
        try {
            String q = URLEncoder.encode((clean + " " + artist).trim(), "UTF-8");
            JSONObject sr = new JSONObject(httpGet("https://music.163.com/api/search/get/web?s=" + q + "&type=1&limit=8", "https://music.163.com/"));
            JSONObject res = sr.optJSONObject("result");
            JSONArray songs = res != null ? res.optJSONArray("songs") : null;
            if (songs != null) {
                for (int i = 0; i < songs.length(); i++) {
                    JSONObject so = songs.getJSONObject(i);
                    String n = so.optString("name", "");
                    StringBuilder arts = new StringBuilder();
                    JSONArray arr = so.optJSONArray("artists");
                    if (arr != null) for (int j = 0; j < arr.length(); j++) {
                        if (arts.length() > 0) arts.append("/");
                        arts.append(arr.getJSONObject(j).optString("name", ""));
                    }
                    int sc = score(wt, wa, durationMs, n, arts.toString(), so.optLong("duration", 0));
                    if (sc > 0) {
                        long id = so.optLong("id", -1);
                        if (id > 0) {
                            try {
                                JSONObject lr = new JSONObject(httpGet("https://music.163.com/api/song/lyric?id=" + id + "&lv=1&kv=1&tv=-1", "https://music.163.com/"));
                                JSONObject lrcObj = lr.optJSONObject("lrc");
                                String raw = lrcObj == null ? "" : lrcObj.optString("lyric", "");
                                if (hasTimedLyric(raw)) out.add(new Candidate("网易云", n, arts.toString(), so.optLong("duration", 0), raw));
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        // QQ Music
        try {
            String q = URLEncoder.encode((clean + " " + artist).trim(), "UTF-8");
            String resp = httpGet("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=15&w=" + q + "&cr=1&g_tk=5381", "https://y.qq.com/");
            JSONObject root = new JSONObject(jsonBody(resp));
            JSONObject data = root.optJSONObject("data");
            JSONObject songObj = data != null ? data.optJSONObject("song") : null;
            JSONArray list = songObj != null ? songObj.optJSONArray("list") : null;
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject so = list.optJSONObject(i);
                    if (so == null) continue;
                    String n = so.optString("songname", so.optString("name", ""));
                    StringBuilder arts = new StringBuilder();
                    JSONArray singers = so.optJSONArray("singer");
                    if (singers != null) for (int j = 0; j < singers.length(); j++) {
                        JSONObject sg = singers.optJSONObject(j);
                        if (sg == null) continue;
                        if (arts.length() > 0) arts.append("/");
                        arts.append(sg.optString("name", ""));
                    }
                    long dur = so.optLong("interval", 0) * 1000L;
                    int sc = score(wt, wa, durationMs, n, arts.toString(), dur);
                    if (sc > 0) {
                        String mid = so.optString("songmid", so.optString("mid", ""));
                        String raw = qqLyricByMid(mid);
                        if (hasTimedLyric(raw)) out.add(new Candidate("QQ音乐", n, arts.toString(), dur, raw));
                    }
                }
            }
        } catch (Throwable ignored) {}
        // LRCLIB
        try {
            String url = "https://lrclib.net/api/search?track_name=" + URLEncoder.encode(clean, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(artist == null ? "" : artist, "UTF-8");
            JSONArray arr = new JSONArray(jsonBody(httpGet(url, "https://lrclib.net/")));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String raw = o.optString("syncedLyrics", "");
                if (!hasTimedLyric(raw)) continue;
                String n = o.optString("trackName", "");
                String a = o.optString("artistName", "");
                long dur = (long) (o.optDouble("duration", 0) * 1000);
                if (score(wt, wa, durationMs, n, a, dur) > 0) out.add(new Candidate("LRCLIB", n, a, dur, raw));
            }
        } catch (Throwable ignored) {}
        // Sort: exact title/artist first, then more lyric lines; cap at 12
        out.sort((x, y) -> {
            int sx = score(wt, wa, durationMs, x.title, x.artist, x.durationMs);
            int sy = score(wt, wa, durationMs, y.title, y.artist, y.durationMs);
            if (sx != sy) return sy - sx;
            return y.lines - x.lines;
        });
        if (out.size() > 12) return new ArrayList<>(out.subList(0, 12));
        return out;
    }

    private static String netEaseBest(String title, String artist, long durationMs) {
        try {
            String wt = norm(stripParen(title));
            if (wt.isEmpty()) return null;
            String q = URLEncoder.encode((title + " " + artist).trim(), "UTF-8");
            JSONObject sr = new JSONObject(httpGet("https://music.163.com/api/search/get/web?s=" + q + "&type=1&limit=5", "https://music.163.com/"));
            JSONObject res = sr.optJSONObject("result");
            JSONArray songs = res != null ? res.optJSONArray("songs") : null;
            if (songs == null) return null;
            long bestId = -1; int best = 0;
            for (int i = 0; i < songs.length(); i++) {
                JSONObject so = songs.getJSONObject(i);
                StringBuilder arts = new StringBuilder();
                JSONArray arr = so.optJSONArray("artists");
                if (arr != null) for (int j = 0; j < arr.length(); j++) {
                    if (arts.length() > 0) arts.append("/");
                    arts.append(arr.getJSONObject(j).optString("name", ""));
                }
                int sc = score(wt, artist, durationMs, so.optString("name", ""), arts.toString(), so.optLong("duration", 0));
                if (sc > best) { best = sc; bestId = so.optLong("id", -1); }
            }
            if (bestId <= 0) return null;
            JSONObject lr = new JSONObject(httpGet("https://music.163.com/api/song/lyric?id=" + bestId + "&lv=1&kv=1&tv=-1", "https://music.163.com/"));
            JSONObject lrcObj = lr.optJSONObject("lrc");
            return lrcObj == null ? null : lrcObj.optString("lyric", null);
        } catch (Throwable e) { return null; }
    }

    private static String qqBest(String title, String artist, long durationMs) {
        try {
            String wt = norm(stripParen(title));
            if (wt.isEmpty()) return null;
            String q = URLEncoder.encode((title + " " + artist).trim(), "UTF-8");
            String resp = httpGet("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=15&w=" + q + "&cr=1&g_tk=5381", "https://y.qq.com/");
            JSONObject root = new JSONObject(jsonBody(resp));
            JSONObject data = root.optJSONObject("data");
            JSONObject songObj = data != null ? data.optJSONObject("song") : null;
            JSONArray list = songObj != null ? songObj.optJSONArray("list") : null;
            if (list == null) return null;
            String bestMid = null; int best = 0;
            for (int i = 0; i < list.length(); i++) {
                JSONObject so = list.optJSONObject(i);
                if (so == null) continue;
                String name = so.optString("songname", so.optString("name", ""));
                StringBuilder arts = new StringBuilder();
                JSONArray singers = so.optJSONArray("singer");
                if (singers != null) for (int j = 0; j < singers.length(); j++) {
                    JSONObject sg = singers.optJSONObject(j);
                    if (sg == null) continue;
                    if (arts.length() > 0) arts.append("/");
                    arts.append(sg.optString("name", ""));
                }
                int sc = score(wt, artist, durationMs, name, arts.toString(), so.optLong("interval", 0) * 1000L);
                if (sc > best) {
                    String mid = so.optString("songmid", so.optString("mid", ""));
                    if (!mid.isEmpty()) { best = sc; bestMid = mid; }
                }
            }
            return bestMid == null ? null : qqLyricByMid(bestMid);
        } catch (Throwable e) { return null; }
    }

    private static String qqLyricByMid(String mid) {
        try {
            if (mid == null || mid.isEmpty()) return null;
            String lr = httpGet("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
                    + URLEncoder.encode(mid, "UTF-8") + "&format=json&nobase64=1&g_tk=5381",
                    "https://y.qq.com/portal/player.html");
            String body = jsonBody(lr);
            if (!body.startsWith("{")) return null;
            String lyric = new JSONObject(body).optString("lyric", "");
            if (lyric == null || lyric.trim().isEmpty()) return null;
            lyric = decodeEntities(lyric);
            if (!lyric.contains("[")) {
                try {
                    byte[] dec = android.util.Base64.decode(lyric, android.util.Base64.DEFAULT);
                    lyric = new String(dec, StandardCharsets.UTF_8);
                } catch (Throwable ignored) {}
            }
            return lyric;
        } catch (Throwable e) { return null; }
    }

    private static String lrclibBest(String title, String artist, long durationMs) {
        try {
            String url = "https://lrclib.net/api/search?track_name=" + URLEncoder.encode(title, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(artist == null ? "" : artist, "UTF-8");
            JSONArray arr = new JSONArray(jsonBody(httpGet(url, "https://lrclib.net/")));
            String best = null; int bestScore = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String synced = o.optString("syncedLyrics", "");
                if (!hasTimedLyric(synced)) continue;
                int sc = score(title, artist, durationMs, o.optString("trackName", ""),
                        o.optString("artistName", ""), (long) (o.optDouble("duration", 0) * 1000));
                if (sc > bestScore) { bestScore = sc; best = synced; }
            }
            return best;
        } catch (Throwable e) { return null; }
    }

    private static String jsonBody(String resp) {
        if (resp == null) return "";
        String t = resp.trim();
        if (t.startsWith("{") || t.startsWith("[")) return t;
        int a = t.indexOf('{'), b = t.lastIndexOf('}');
        if (a >= 0 && b > a) return t.substring(a, b + 1);
        int a2 = t.indexOf('['), b2 = t.lastIndexOf(']');
        if (a2 >= 0 && b2 > a2) return t.substring(a2, b2 + 1);
        return t;
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        String r = s.replace("&apos;", "'").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
                .replace("&#39;", "'").replace("&#58;", ":").replace("&#10;", "\n");
        try {
            Matcher m = Pattern.compile("&#(\\d+);").matcher(r);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                int cp = Integer.parseInt(m.group(1));
                if (cp > 0 && cp <= 0x10FFFF)
                    m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
                else m.appendReplacement(sb, "");
            }
            m.appendTail(sb);
            r = sb.toString();
        } catch (Throwable ignored) {}
        return r;
    }

    private static String joinArtists(JSONArray arr) {
        if (arr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject a = arr.optJSONObject(i);
            String n = a != null ? a.optString("name", "") : arr.optString(i, "");
            if (!n.isEmpty()) {
                if (sb.length() > 0) sb.append("/");
                sb.append(n);
            }
        }
        return sb.toString();
    }

    /** Reject private/loopback SSRF targets for untrusted MediaMetadata cover URIs. */
    public static boolean isAllowedCoverUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        try {
            String host = new URL(url).getHost();
            if (host == null || host.isEmpty()) return false;
            String low = host.toLowerCase(java.util.Locale.ROOT);
            if ("localhost".equals(low) || low.endsWith(".local") || low.startsWith("127.")
                    || low.startsWith("10.") || low.startsWith("192.168.") || low.startsWith("169.254.")
                    || low.startsWith("172.16.") || low.startsWith("172.17.") || low.startsWith("172.18.")
                    || low.startsWith("172.19.") || low.startsWith("172.2") || low.startsWith("172.30.")
                    || low.startsWith("172.31.") || low.contains(":")) {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Fetch official square album cover URL (NetEase -> QQ Music -> iTunes) scored by title/artist match. */
    public static String fetchAlbumCoverUrl(String title, String artist) {
        String clean = cleanSongTitle(title);
        if (clean.isEmpty()) return null;
        String bare = stripParen(clean);
        String wantArt = artist == null ? "" : artist;
        // 1. NetEase Cloud Music (pick highest title+artist similarity score)
        try {
            String q = URLEncoder.encode((bare + " " + wantArt).trim(), "UTF-8");
            JSONObject sr = new JSONObject(httpGet("https://music.163.com/api/search/get/web?s=" + q + "&type=1&limit=5", "https://music.163.com/"));
            JSONObject res = sr.optJSONObject("result");
            JSONArray songs = res != null ? res.optJSONArray("songs") : null;
            if (songs != null) {
                String bestUrl = null;
                int bestScore = -1;
                for (int i = 0; i < songs.length(); i++) {
                    JSONObject so = songs.optJSONObject(i);
                    if (so == null) continue;
                    JSONObject alb = so.optJSONObject("album");
                    if (alb == null) alb = so.optJSONObject("al");
                    String pic = alb == null ? "" : alb.optString("picUrl", "");
                    if (pic.isEmpty() || !pic.startsWith("http")) continue;
                    String candTitle = so.optString("name", "");
                    String candArt = joinArtists(so.optJSONArray("artists"));
                    int sc = score(bare, wantArt, 0L, candTitle, candArt, 0L);
                    if (sc > bestScore) {
                        bestScore = sc;
                        bestUrl = pic.replace("http://", "https://") + "?param=160y160";
                    }
                }
                if (bestUrl != null) return bestUrl;
            }
        } catch (Throwable ignored) {}
        // 2. QQ Music album mid -> gtimg 150x150 jpg
        try {
            String q = URLEncoder.encode((bare + " " + wantArt).trim(), "UTF-8");
            String resp = httpGet("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=5&w=" + q + "&cr=1&g_tk=5381", "https://y.qq.com/");
            JSONObject root = new JSONObject(jsonBody(resp));
            JSONObject data = root.optJSONObject("data");
            JSONObject songObj = data != null ? data.optJSONObject("song") : null;
            JSONArray list = songObj != null ? songObj.optJSONArray("list") : null;
            if (list != null) {
                String bestUrl = null;
                int bestScore = -1;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject so = list.optJSONObject(i);
                    if (so == null) continue;
                    String amid = so.optString("albummid", "");
                    if (amid.isEmpty()) {
                        JSONObject alb = so.optJSONObject("album");
                        if (alb != null) amid = alb.optString("mid", "");
                    }
                    if (amid.isEmpty()) continue;
                    String candTitle = so.optString("songname", "");
                    String candArt = joinArtists(so.optJSONArray("singer"));
                    int sc = score(bare, wantArt, 0L, candTitle, candArt, 0L);
                    if (sc > bestScore) {
                        bestScore = sc;
                        bestUrl = "https://y.gtimg.cn/music/photo_new/T002R150x150M000" + amid + ".jpg";
                    }
                }
                if (bestUrl != null) return bestUrl;
            }
        } catch (Throwable ignored) {}
        // 3. iTunes Search API fallback
        try {
            String q = URLEncoder.encode((bare + " " + wantArt).trim(), "UTF-8");
            JSONObject root = new JSONObject(httpGet("https://itunes.apple.com/search?term=" + q + "&media=music&limit=3", null));
            JSONArray results = root.optJSONArray("results");
            if (results != null && results.length() > 0) {
                String art = results.getJSONObject(0).optString("artworkUrl100", "");
                if (!art.isEmpty()) return art;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static byte[] httpGetBytes(String url, String referer, int maxBytes) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(2500);
        c.setReadTimeout(3500);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9) ClusterPad");
        if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new java.io.IOException("HTTP " + code);
            long contentLen = c.getContentLengthLong();
            if (contentLen > maxBytes) throw new java.io.IOException("响应超过大小上限: " + contentLen);
            try (InputStream is = c.getInputStream()) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) {
                    if (bos.size() + n > maxBytes) {
                        throw new java.io.IOException("响应流超过大小上限: " + maxBytes);
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    public static String httpGet(String url, String referer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(2500);
        c.setReadTimeout(3000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9) ClusterPad");
        if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code);
            }
            try (InputStream is = c.getInputStream();
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 512 * 1024) break;
                }
                return sb.toString();
            }
        } finally {
            c.disconnect();
        }
    }
}
