package com.clusterpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Centralized version metadata, update repository configuration (easy to rename / switch public),
 * legal disclaimer copy, and FAT32 USB official rollback guide.
 */
public final class AppConfig {
    public static final String APP_VERSION = "6.8";
    public static final int APP_VERSION_CODE = 68;
    public static final String BUNDLED_FW_VERSION = "5.0";

    // Single source of truth: change here (or in Advanced Settings) when renaming repo / turning public.
    public static final String DEFAULT_GITHUB_REPO = "honlam6/clusterpad";
    // Domestic Gitee mirror of the same repo (preferred update channel inside China).
    public static final String DEFAULT_GITEE_REPO = "honlam6/clusterpad";
    public static final String DEFAULT_MIRRORS = "https://ghfast.top/,https://gh-proxy.com/";
    // Optional anonymous usage counter endpoints (GET ?id=<uuid>&v=<ver>&c=<code>&s=<style>&fw=<fw>&cast=<0|1>).
    // Tried in order; put a custom domain first when available (workers.dev is unreliable in CN networks).
    // Empty array = disabled (nothing is sent).
    public static final String[] USAGE_STATS_URLS = {
            "https://cluster.honlam.top/ping",
            "https://clusterpad-stats.honlam627.workers.dev/ping"
    };
    /** Backward-compatible alias for the primary endpoint. */
    public static final String USAGE_STATS_URL = USAGE_STATS_URLS[0];
    // Cloudflare Worker update proxy (GET <base>/update/latest, assets via <base>/update/download/<name>).
    public static final String UPDATE_WORKER_URL = "https://cluster.honlam.top";

    public static final String KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted_v1";
    public static final String KEY_UPDATE_REPO = "update_github_repo";
    public static final String KEY_UPDATE_MIRRORS = "update_mirrors";
    public static final String KEY_AUTO_CHECK_UPDATE = "update_auto_check";

    public static final String DISCLAIMER_TITLE = "免责声明与安全须知（必读）";
    public static final String DISCLAIMER_TEXT =
            "1. 本软件与仓库仅限个人学习、技术研究与非商业交流使用，与上汽通用五菱（SGMW）或任何车企厂商无任何官方关联，也不构成任何官方升级指导或承诺。\n\n"
            + "2. 目前仅在【2024 款宝骏悦也 Plus 旗舰版 (E260S / HV10260P)】实车完成验证。其他年份、配置或同平台车型硬件/软件偏移可能存在差异，强行刷入存在黑屏、死机、功能异常、影响原厂质保或需 U 盘救砖的风险。\n\n"
            + "3. 任何下载、安装、修改资源、提取固件或刷写操作，均视为用户已充分了解潜在风险并自愿承担全部技术、法律及财产后果；作者与贡献者不对任何直接或间接损失（包括但不限于设备损坏、黑屏变砖、数据丢失、质保失效或交通事故）承担责任。\n\n"
            + "4. 行车安全红线：刷写或回滚前务必将车辆停稳、挂入 P 档、拉紧手刹并保持供电稳定；严禁在车辆行驶途中操作本软件、调整布局、观看投屏或刷写固件。请务必随车常备 FAT32 格式 U 盘原厂回滚救砖包。\n\n"
            + "5. 本项目采用 PolyForm Noncommercial License 1.0.0（非商业许可），仅限个人学习、研究与非商业使用，严禁用于任何商业盈利、收费刷机或违反当地法律法规的用途。";

    public static final String FLASH_DISCLAIMER_TEXT =
            "即将向组合仪表写入固件，请再次确认：\n\n"
            + "• 本工具仅限个人学习研究，与车企厂商无官方关联，刷写导致的黑屏、死机、功能异常或失保风险由操作者本人承担。\n"
            + "• 车辆已安全停稳、挂入 P 档、拉紧手刹且供电稳定，刷写期间请勿熄火、断电或拔出数据线。\n"
            + "• 如刷写异常或黑屏，请使用 FAT32 格式 U 盘 + 官方原厂回滚包（update/instrument.zip）走官方升级流程恢复。";

    public static final String USB_ROLLBACK_TITLE = "FAT32 U 盘官方回滚救砖教程";
    public static final String USB_ROLLBACK_GUIDE =
            "如果仪表黑屏、卡死、刷写失败或想恢复纯原厂固件，可通过车机 USB 走官方升级流程回滚：\n\n"
            + "① 准备一个容量 ≤ 32GB 的空 U 盘，在电脑上格式化为【FAT32】文件系统（不要用 NTFS / exFAT）。\n"
            + "② 下载项目发布页的【udisk_rollback_V1.13.zip】（原厂回滚救砖包）并解压。\n"
            + "③ 确保 U 盘根目录直接看到【update】文件夹（不要多套一层 udisk_rollback_V1.13/update/，也不要直接放 .zip），里面包含这 5 个文件：\n"
            + "   • update/instrument.zip\n"
            + "   • update/instrument.zip.md5\n"
            + "   • update/instrument_versions.txt\n"
            + "   • update/md5.txt\n"
            + "   • update/update_config.txt\n"
            + "④ 车辆驻车挂 P 档、保持供电稳定，将 U 盘插入车机 USB 数据口。\n"
            + "⑤ 进入车机工程模式 / 离线升级界面触发仪表升级，等待进度完成并自动重启即可恢复原厂。\n\n"
            + "⚠ 识别不到 U 盘回滚包常见原因：\n"
            + "   • 未解压或解压多套了一层目录（必须是 U盘根目录/update/，且 U 盘为单分区 MBR + FAT32）。\n"
            + "   • 当前仪表软件版本已显示 V1.13（v5.0 不改原厂版本号），普通离线升级可能跳过同版本号；可优先在本 App 点「恢复原厂」或「手动选择本地升级包」（已支持直接选 udisk_rollback_V1.13.zip 自动解压校验）。\n\n"
            + "💡 提示：v5.0 起壁纸、车模与风格均由车机端实时渲染，修改后毫秒级生效、无需再刷写仪表；仅首次使用需刷入一次 v5.0 硬解显示引擎固件。";

    private AppConfig() {}

    public static boolean isDisclaimerAccepted(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_DISCLAIMER_ACCEPTED, false);
    }

    public static void setDisclaimerAccepted(Context ctx, boolean accepted) {
        ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_DISCLAIMER_ACCEPTED, accepted).apply();
    }

    public static String githubRepo(Context ctx) {
        return DEFAULT_GITHUB_REPO;
    }

    public static String giteeRepo(Context ctx) {
        if (ctx == null) return DEFAULT_GITEE_REPO;
        String raw = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString("update_gitee_repo", DEFAULT_GITEE_REPO);
        if (raw == null) return DEFAULT_GITEE_REPO;
        String s = raw.trim();
        if (s.startsWith("https://gitee.com/")) s = s.substring("https://gitee.com/".length());
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        while (s.startsWith("/")) s = s.substring(1);
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        return s.contains("/") ? s : DEFAULT_GITEE_REPO;
    }

    public static String normalizeRepo(String raw) {
        if (raw == null) return DEFAULT_GITHUB_REPO;
        String s = raw.trim();
        if (s.startsWith("https://github.com/")) s = s.substring("https://github.com/".length());
        if (s.startsWith("http://github.com/")) s = s.substring("http://github.com/".length());
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        while (s.startsWith("/")) s = s.substring(1);
        return s.contains("/") ? s : DEFAULT_GITHUB_REPO;
    }

    public static String mirrorsRaw(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString(KEY_UPDATE_MIRRORS, DEFAULT_MIRRORS);
    }

    public static String updateWorkerUrl(Context ctx) {
        String raw = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getString("update_worker_url", UPDATE_WORKER_URL);
        if (raw == null) return UPDATE_WORKER_URL;
        raw = raw.trim();
        while (raw.endsWith("/")) raw = raw.substring(0, raw.length() - 1);
        return raw;
    }

    public static List<String> mirrorList(Context ctx) {
        return parseMirrors(mirrorsRaw(ctx));
    }

    public static List<String> parseMirrors(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String part : raw.split("[,;\\s]+")) {
            String m = part.trim();
            if (m.isEmpty()) continue;
            if (!m.startsWith("http://") && !m.startsWith("https://")) continue;
            if (!m.endsWith("/")) m = m + "/";
            if (!out.contains(m)) out.add(m);
        }
        return out;
    }

    public static void saveUpdateConfig(Context ctx, String repo, String mirrors, boolean autoCheck) {
        SharedPreferences sp = ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_UPDATE_REPO, normalizeRepo(repo))
                .putString(KEY_UPDATE_MIRRORS, mirrors == null ? "" : mirrors.trim())
                .putBoolean(KEY_AUTO_CHECK_UPDATE, autoCheck)
                .apply();
    }

    public static boolean isAutoCheckEnabled(Context ctx) {
        return ctx.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CHECK_UPDATE, true);
    }
}
