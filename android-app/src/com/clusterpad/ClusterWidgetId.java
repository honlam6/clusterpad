package com.clusterpad;

/**
 * The 12 independent adjustable widget modules of the ClusterPad v5.0 modern cockpit.
 */
public enum ClusterWidgetId {
    BG_PIP_LAYER("bg_pip_layer", "壁纸 / 画中画背景", 320, 120),
    TELLTALE_BAR("telltale_bar", "全警示灯与转向灯带", 300, 32),
    STATUS_BAR("status_bar", "时间 / 状态栏", 140, 30),
    SPEED_CLUSTER("speed_cluster", "主车速表", 180, 110),
    GEAR_STRIP("gear_strip", "挡位与驾驶模式", 180, 34),
    POWER_GAUGE("power_gauge", "实时功率 / 动能回收", 180, 72),
    BATTERY_RANGE("battery_range", "电量 / 续航 / 充电", 180, 84),
    CAR_STAGE("car_stage", "车模舞台 (门灯联动)", 220, 110),
    NAV_CARD("nav_card", "导航引导卡片", 280, 84),
    TRAFFIC_LIMIT("traffic_limit", "红绿灯与限速牌", 160, 34),
    MEDIA_LYRIC("media_lyric", "歌词与专辑封面", 220, 72),
    TRIP_TPMS_CARD("trip_tpms_card", "行程电耗 / 胎压卡", 220, 96);

    public final String key;
    public final String label;
    public final int minW;
    public final int minH;

    ClusterWidgetId(String key, String label, int minW, int minH) {
        this.key = key;
        this.label = label;
        this.minW = minW;
        this.minH = minH;
    }

    public static ClusterWidgetId fromKey(String key) {
        if (key == null) return null;
        for (ClusterWidgetId id : values()) {
            if (id.key.equals(key)) return id;
        }
        return null;
    }
}
