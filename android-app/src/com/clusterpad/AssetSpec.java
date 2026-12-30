package com.clusterpad;

/**
 * Single source of truth inside Android app for exact E260S asset dimensions,
 * OEM widget coordinates, and v3.9 car-light alignment shifts.
 * Matches ASSETS_SPEC.md, firmware/build_dynamic.py and the bundled nomcar_default assets.
 */
public final class AssetSpec {
    private AssetSpec() {}

    public static final String[][] GENERAL_ASSETS = {
            {"Bg_1.png / Bg_2.png", "1280×480", "(0,0) 1280×480", "夜/白全屏壁纸（v3.9 支持 sub26 热推）"},
            {"BgDrivingAdorn_L1/L2", "388×454", "(56,26) 388×454", "左侧翼装饰"},
            {"BgDrivingAdorn_R1/R2", "388×454", "(836,26) 388×454", "右侧翼装饰"},
            {"BgDrivingAdorn_B1/B2", "1280×76", "(0,400) 1280×76", "底部装饰"},
            {"DrivingBg_Lane1/2", "360×277", "(24,86) 360×277", "左侧车道背景"},
            {"DriveModeBg_*_EV1/2", "158×39", "EV容器内 (196,3)", "App收256×256图标自动合成"},
            {"DriveModeBg_*_HPEV1/2", "67×25", "PHEV容器内 (354,14)", "App收256×256图标自动合成"},
            {"NavTurn_*.png (v3)", "64×64", "导航卡内 (20,13) 48×48", "7个转向箭头"},
            {"AlbumDefault/Frame_*", "96×96", "歌词框内 (138,2) 54×54", "专辑封面与框"},
            {"custom_stream (RAM)", "640×352", "默认 (368,108) 544×300", "投屏画中画（可拖改）"},
            {"custom_date", "文字 28px", "(480,440) 320×34", "底部居中日期"},
    };

    public static final String[][] NOMCAR_LAYERS = {
            {"NomCar.png", "109×108", "(150,216)", "(150,216)", "(0,0)"},
            {"NomCarDoorLeftFC/FO", "33×37", "(146,218)", "(146,218)", "(0,0)"},
            {"NomCarDoorRightFC/FO", "33×37", "(231,218)", "(231,218)", "(0,0)"},
            {"NomCarDoorLeftRC/RO", "37×43", "(140,227)", "(140,227)", "(0,0)"},
            {"NomCarDoorRightRC/RO", "37×43", "(233,227)", "(233,227)", "(0,0)"},
            {"NomCarDoorTailC/O", "59×77", "(176,244)", "(176,244)", "(0,0)"},
            {"NomCarRearFog", "26×20", "(191,290)", "(191,290)", "(0,0)"},
            {"NomCarReversingLight", "26×12", "(191,294)", "(191,294)", "(0,0)"},
            {"NomCarBrakeH", "29×9", "(190,252)", "(190,252)", "(0,0)"},
            {"NomCarBrakeL", "18×20", "(166,268)", "(166,278)", "(0,+10)"},
            {"NomCarBrakeR", "16×20", "(225,268)", "(227,278)", "(+2,+10)"},
            {"NomCarBrakeR_RO", "16×20", "(225,268)", "(227,278)", "(+2,+10)"},
            {"NomCarPosition_DoorClose", "68×16", "(171,270)", "(171,284)", "(0,+14)"},
            {"NomCarPositionL_DoorOpen", "12×16", "(171,270)", "(168,284)", "(-3,+14)"},
            {"NomCarPositionR_DoorOpen", "8×16", "(231,270)", "(231,284)", "(0,+14)"},
            {"NomCarPositionM_DoorOpen", "68×16", "(171,270)", "(171,284)", "(0,+14)"},
            {"NomCarTurnLeft", "19×67", "(166,222)", "(162,233)", "(-4,+11)"},
            {"NomCarTurnLeft_DoorOpen", "24×72", "(161,217)", "(159,228)", "(-2,+11)"},
            {"NomCarTurnRight_FCRC", "20×67", "(224,222)", "(228,233)", "(+4,+11)"},
            {"NomCarTurnRight_FCRO", "18×67", "(226,222)", "(228,233)", "(+2,+11)"},
            {"NomCarTurnRight_FORC", "27×72", "(224,217)", "(226,228)", "(+2,+11)"},
            {"NomCarTurnRight_FORO", "25×72", "(226,217)", "(228,228)", "(+2,+11)"},
            {"NomCarHighBeam", "110×67", "(151,155)", "(151,149)", "(0,-6)"},
            {"NomCarLowBeam", "106×75", "(151,155)", "(151,155)", "(0,0)"},
            {"NomCarAmbient", "78×20", "(165,265)", "(165,265)", "(0,0)"},
    };

    private static final java.util.LinkedHashMap<String, int[]> NOMCAR_DIMS = new java.util.LinkedHashMap<>();

    static {
        for (String[] r : NOMCAR_LAYERS) {
            int[] wh = parseWxH(r[1]);
            if (wh == null) continue;
            String name = r[0];
            int slash = name.indexOf('/');
            if (slash > 0) {
                String first = name.substring(0, slash);
                String second = name.substring(slash + 1);
                NOMCAR_DIMS.put(first + ".png", wh);
                String base = first.length() >= second.length()
                        ? first.substring(0, first.length() - second.length()) : first;
                NOMCAR_DIMS.put(base + second + ".png", wh);
            } else {
                NOMCAR_DIMS.put(name.endsWith(".png") ? name : name + ".png", wh);
            }
        }
    }

    private static int[] parseWxH(String s) {
        try {
            String[] p = s.split("[×x]");
            return new int[]{ Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()) };
        } catch (Exception e) {
            return null;
        }
    }

    /** Exact 30-layer NomCar canvas dimensions keyed by PNG file name (single source of truth). */
    public static java.util.Map<String, int[]> nomcarDimensions() {
        return java.util.Collections.unmodifiableMap(NOMCAR_DIMS);
    }

    public static String readableReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("【1】壁纸 / 装饰 / 图标（8-bit RGBA PNG）\n");
        for (String[] r : GENERAL_ASSETS) {
            sb.append("• ").append(r[0]).append("  ").append(r[1])
                    .append("  @ ").append(r[2]).append(" — ").append(r[3]).append("\n");
        }
        sb.append("\n【2】30 层车模与车灯（格式：名 | 尺寸 | 原厂 | 定制 | 偏移Δ）\n");
        for (String[] r : NOMCAR_LAYERS) {
            sb.append("• ").append(r[0]).append(" | ").append(r[1])
                    .append(" | 原").append(r[2]).append(" | 定").append(r[3])
                    .append(" | Δ").append(r[4]).append("\n");
        }
        sb.append("\n注：C=关门, O=开门; FCRC=前关后关, FCRO=前关后开, FORC=前开后关, FORO=前开后开。");
        return sb.toString();
    }

    public static String toJsonString() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"general\":[");
        for (int i = 0; i < GENERAL_ASSETS.length; i++) {
            String[] r = GENERAL_ASSETS[i];
            if (i > 0) sb.append(',');
            sb.append("{\"name\":").append(q(r[0]))
                    .append(",\"size\":").append(q(r[1]))
                    .append(",\"pos\":").append(q(r[2]))
                    .append(",\"note\":").append(q(r[3])).append('}');
        }
        sb.append("],\"nomcar\":[");
        for (int i = 0; i < NOMCAR_LAYERS.length; i++) {
            String[] r = NOMCAR_LAYERS[i];
            if (i > 0) sb.append(',');
            sb.append("{\"name\":").append(q(r[0]))
                    .append(",\"size\":").append(q(r[1]))
                    .append(",\"stock\":").append(q(r[2]))
                    .append(",\"custom\":").append(q(r[3]))
                    .append(",\"shift\":").append(q(r[4])).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String q(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
