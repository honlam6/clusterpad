package com.clusterpad;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;

/** Tab ② 壁纸与车模: thumbnails, optics sliders, sync day/night, one-tap reset, car model, layout. */
public final class TabVisualController {
    private final MainActivity host;
    private ImageView ivDay, ivNight, ivCar;
    private TextView tvDayName, tvNightName, tvCarStatus;
    private Button btnRecropDay, btnRecropNight;
    private CheckBox cbSync;
    private UiComponents.SliderTile slDimNight, slDimDay, slBlur, slCardOpacity;

    public TabVisualController(MainActivity host) {
        this.host = host;
    }

    public View build() {
        LinearLayout l = new LinearLayout(host);
        l.setOrientation(LinearLayout.VERTICAL);

        // 1. Wallpaper workshop
        LinearLayout cWp = UiComponents.card(host, "壁纸工坊", "实时所见即所得");
        LinearLayout thumbs = UiComponents.row(host);
        LinearLayout dayBox = thumbBox(true);
        LinearLayout nightBox = thumbBox(false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMargins(0, 0, UiComponents.dp(host, 6), UiComponents.dp(host, 8));
        thumbs.addView(dayBox, tlp);
        LinearLayout.LayoutParams tlp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp2.setMargins(0, 0, 0, UiComponents.dp(host, 8));
        thumbs.addView(nightBox, tlp2);
        cWp.addView(thumbs);

        cbSync = UiComponents.check(host, "日夜共用同一张壁纸（common.png）", WallpaperManager.syncDayNight(host), (v, checked) -> {
            if (host.loadingUi) return;
            WallpaperManager.setSyncDayNight(host, checked);
            refresh();
            host.setStatus(checked ? "已开启日夜共用壁纸" : "已关闭日夜共用壁纸");
        });
        cWp.addView(cbSync);

        slDimNight = UiComponents.sliderTile(host, "夜间压暗", 0, 80, WallpaperManager.dimNight(host), "%", v -> WallpaperManager.setDimNight(host, v));
        slDimDay = UiComponents.sliderTile(host, "日间压暗", 0, 80, WallpaperManager.dimDay(host), "%", v -> WallpaperManager.setDimDay(host, v));
        slBlur = UiComponents.sliderTile(host, "背景虚化", 0, 16, WallpaperManager.blurRadius(host), "px", v -> WallpaperManager.setBlurRadius(host, v));
        slCardOpacity = UiComponents.sliderTile(host, "卡片浓度", 40, 95, WallpaperManager.cardOpacity(host), "%", v -> WallpaperManager.setCardOpacity(host, v));
        cWp.addView(slDimNight.root);
        cWp.addView(slDimDay.root);
        cWp.addView(slBlur.root);
        cWp.addView(slCardOpacity.root);

        LinearLayout rReset = UiComponents.row(host);
        UiComponents.addRow(rReset, UiComponents.btn(host, "一键恢复默认无壁纸", false, true, () -> {
            WallpaperManager.resetAll(host);
            refresh();
            host.toast("已恢复风格原生暗幕（日/夜均不残留）");
            host.setStatus("已清除全部自定义壁纸并实时恢复默认");
        }), 0.62f);
        UiComponents.addRow(rReset, UiComponents.chip(host, "日/夜共用单图", () -> host.pickImage(MainActivity.REQ_SINGLE)), 0.38f);
        cWp.addView(rReset);
        UiComponents.addGap(l, cWp, 8);

        // 2. 30-layer car model
        LinearLayout cCar = UiComponents.card(host, "30 层车模", "秒生效");
        LinearLayout rCarTop = UiComponents.row(host);
        ivCar = new ImageView(host);
        ivCar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivCar.setBackground(UiTokens.rr(UiTokens.SURFACE_2, 12f, UiTokens.BORDER, 1f, host));
        ivCar.setPadding(UiComponents.dp(host, 6), UiComponents.dp(host, 6), UiComponents.dp(host, 6), UiComponents.dp(host, 6));
        LinearLayout.LayoutParams ivlp = new LinearLayout.LayoutParams(UiComponents.dp(host, 86), UiComponents.dp(host, 86));
        ivlp.setMargins(0, 0, UiComponents.dp(host, 10), 0);
        rCarTop.addView(ivCar, ivlp);
        tvCarStatus = UiComponents.tv(host, "车模：内置黄色悦也 Plus 30 层", 13f, UiTokens.TEXT_SECONDARY, false);
        rCarTop.addView(tvCarStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cCar.addView(rCarTop);
        LinearLayout rCarBtn = UiComponents.row(host);
        UiComponents.addRow(rCarBtn, UiComponents.chip(host, "选文件夹", host::pickNomCarFolder), 0.30f);
        UiComponents.addRow(rCarBtn, UiComponents.chip(host, "选 ZIP", host::pickNomCarZip), 0.28f);
        UiComponents.addRow(rCarBtn, UiComponents.chip(host, "恢复内置黄色悦也 Plus", () -> {
            WallpaperManager.resetCarModelDefault(host);
            refresh();
            host.toast("已恢复内置黄色悦也 Plus 30 层车模");
        }), 0.42f);
        cCar.addView(rCarBtn);
        UiComponents.addGap(l, cCar, 8);

        // 3. Layout management
        LinearLayout cLay = UiComponents.card(host, "布局管理", null);
        cLay.addView(UiComponents.hint(host,
                "点左侧预览下方「✏ 编辑布局」可拖拽 11 个控件位置与大小（右下橙点缩放，选中后可用下方浮条显隐/缩放/重置）。"));
        LinearLayout rLay = UiComponents.row(host);
        UiComponents.addRow(rLay, UiComponents.chip(host, "恢复当前风格默认布局", () -> {
            String cur = Cpv5Transport.get().getLayout().getPresetId();
            Cpv5Transport.get().setPreset(cur);
            if (host.preview != null) host.preview.invalidate();
            host.toast("已恢复当前风格默认布局");
        }), 0.44f);
        UiComponents.addRow(rLay, UiComponents.chip(host, "重置全部自定义布局", () -> {
            ClusterStateStore.get().setActiveStyle(host, ClusterStateStore.get().activeStyleId());
            if (host.preview != null) host.preview.invalidate();
            host.toast("已重置全部控件为当前风格默认布局");
        }), 0.34f);
        UiComponents.addRow(rLay, UiComponents.chip(host, "导出布局", () -> {
            host.copyText("clusterpad_layout", Cpv5Transport.get().getLayout().toJson());
            host.toast("布局 JSON 已复制到剪贴板");
        }), 0.22f);
        cLay.addView(rLay);
        UiComponents.addGap(l, cLay, 6);

        refresh();
        return l;
    }

    private LinearLayout thumbBox(boolean day) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        ImageView iv = new ImageView(host);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(UiTokens.rr(UiTokens.SURFACE_2, 12f, UiTokens.BORDER, 1f, host));
        box.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiComponents.dp(host, 64)));
        TextView name = UiComponents.tv(host, day ? "白天：风格原生暗幕" : "夜间：风格原生暗幕", 12f, UiTokens.TEXT_SECONDARY, true);
        name.setPadding(0, UiComponents.dp(host, 4), 0, UiComponents.dp(host, 4));
        box.addView(name);
        LinearLayout r = UiComponents.row(host);
        Button pick = UiComponents.chip(host, "选图", () -> host.pickImage(day ? MainActivity.REQ_DAY : MainActivity.REQ_NIGHT));
        Button recrop = UiComponents.chip(host, "重裁", () -> host.recropWallpaper(day ? "day" : "night"));
        UiComponents.addRow(r, pick, 1f);
        UiComponents.addRow(r, recrop, 1f);
        box.addView(r);
        if (day) { ivDay = iv; tvDayName = name; btnRecropDay = recrop; }
        else { ivNight = iv; tvNightName = name; btnRecropNight = recrop; }
        return box;
    }

    public void refresh() {
        if (tvDayName == null) return;
        boolean loading = host.loadingUi;
        host.loadingUi = true;
        File wd = WallpaperManager.wpDir(host);
        boolean day = new File(wd, "day.png").isFile();
        boolean night = new File(wd, "night.png").isFile();
        boolean common = new File(wd, "common.png").isFile();
        boolean sync = WallpaperManager.syncDayNight(host);
        tvDayName.setText(day ? "白天：已自定义 ✓" : "白天：风格原生暗幕");
        tvNightName.setText(night ? "夜间：已自定义 ✓" : "夜间：风格原生暗幕");
        btnRecropDay.setEnabled(new File(wd, "day_src").isFile() || new File(wd, "common_src").isFile());
        btnRecropNight.setEnabled(new File(wd, "night_src").isFile() || new File(wd, "common_src").isFile());
        cbSync.setChecked(sync);
        slDimNight.setValue(WallpaperManager.dimNight(host));
        slDimDay.setValue(WallpaperManager.dimDay(host));
        slBlur.setValue(WallpaperManager.blurRadius(host));
        slCardOpacity.setValue(WallpaperManager.cardOpacity(host));
        host.loadingUi = loading;

        // Thumbnails
        loadThumb(ivDay, sync && common ? new File(wd, "common.png") : new File(wd, "day.png"));
        loadThumb(ivNight, sync && common ? new File(wd, "common.png") : new File(wd, "night.png"));
        // Car model
        File nomCar = new File(new File(host.getFilesDir(), "nomcar"), "NomCar.png");
        if (nomCar.isFile()) {
            tvCarStatus.setText("车模：已自定义 30 层 ✓");
            loadThumb(ivCar, nomCar);
        } else {
            tvCarStatus.setText("车模：内置黄色悦也 Plus 30 层");
            host.io.execute(() -> {
                Bitmap bm = null;
                try (InputStream is = host.getAssets().open("nomcar_default/NomCar.png")) {
                    bm = BitmapFactory.decodeStream(is);
                } catch (Throwable ignored) {}
                final Bitmap fb = bm;
                host.ui.post(() -> { if (fb != null && ivCar != null) ivCar.setImageBitmap(fb); });
            });
        }
        if (host.preview != null) host.preview.invalidate();
    }

    private void loadThumb(final ImageView iv, final File f) {
        if (iv == null) return;
        if (f == null || !f.isFile()) {
            iv.setImageDrawable(null);
            return;
        }
        host.io.execute(() -> {
            Bitmap bm = ImagePipeline.decodeCanonical(f);
            if (bm != null) {
                final Bitmap fb = bm;
                host.ui.post(() -> { if (iv != null) iv.setImageBitmap(fb); });
            }
        });
    }
}
