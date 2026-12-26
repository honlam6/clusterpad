package com.clusterpad;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 1280x480 wallpaper crop dialog with automatic center-cover and manual pan/zoom.
 * Default state is a perfect auto center crop (just press 确认裁剪); drag or pinch/slider
 * to adjust. Returns normalized CropSpec so the actual render is 100% reproducible.
 */
public final class WallpaperCropDialog {
    private WallpaperCropDialog() {}

    public interface OnCrop { void onConfirm(ImagePipeline.CropSpec spec); }

    private static final class CropView extends View implements ScaleGestureDetector.OnScaleGestureListener {
        interface ZoomChanged { void onZoom(float zoom); }
        private final Bitmap src;
        private final ImagePipeline.CropSpec spec;
        private final int targetW, targetH;
        private final RectF frame = new RectF();
        private final Rect srcRect = new Rect();
        private final Rect dstRect = new Rect();
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint maskPaint = new Paint();
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ScaleGestureDetector scaleDetector;
        private final float density;
        private float baseScale = 1f;
        private float lastX, lastY;
        private ZoomChanged zoomChanged;

        CropView(Context ctx, Bitmap src, int targetW, int targetH, ImagePipeline.CropSpec spec) {
            super(ctx);
            this.src = src;
            this.targetW = targetW;
            this.targetH = targetH;
            this.spec = spec;
            this.density = ctx.getResources().getDisplayMetrics().density;
            maskPaint.setColor(0xA8000000);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(Math.max(2f, 2f * density));
            borderPaint.setColor(0xFF4DA3FF);
            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(Math.max(1f, density));
            gridPaint.setColor(0x55FFFFFF);
            scaleDetector = new ScaleGestureDetector(ctx, this);
            setFocusable(true);
        }

        void setZoomChanged(ZoomChanged l) { zoomChanged = l; }

        void setZoom(float z) {
            spec.zoom = z;
            clampSpec();
            invalidate();
        }

        void resetAuto() {
            spec.cx = 0.5f;
            spec.cy = 0.5f;
            spec.zoom = 1f;
            clampSpec();
            invalidate();
        }

        ImagePipeline.CropSpec getSpec() {
            return new ImagePipeline.CropSpec(spec.cx, spec.cy, spec.zoom);
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            float margin = 10f * density;
            float availW = Math.max(1f, w - 2f * margin);
            float availH = Math.max(1f, h - 2f * margin);
            float fw = Math.min(availW, availH * targetW / (float) targetH);
            float fh = fw * targetH / (float) targetW;
            float left = (w - fw) / 2f, top = (h - fh) / 2f;
            frame.set(left, top, left + fw, top + fh);
            int sw = Math.max(1, src.getWidth()), sh = Math.max(1, src.getHeight());
            baseScale = Math.max(fw / sw, fh / sh);
            clampSpec();
        }

        private void clampSpec() {
            spec.clamp();
            if (frame.width() <= 0 || frame.height() <= 0) return;
            int sw = Math.max(1, src.getWidth()), sh = Math.max(1, src.getHeight());
            float drawScale = baseScale * spec.zoom;
            float halfW = frame.width() / (2f * drawScale * sw);
            float halfH = frame.height() / (2f * drawScale * sh);
            if (halfW >= 0.5f) spec.cx = 0.5f;
            else spec.cx = PixelOps.clampf(spec.cx, halfW, 1f - halfW);
            if (halfH >= 0.5f) spec.cy = 0.5f;
            else spec.cy = PixelOps.clampf(spec.cy, halfH, 1f - halfH);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (src == null || src.isRecycled() || frame.width() <= 0) return;
            int sw = src.getWidth(), sh = src.getHeight();
            float drawScale = baseScale * spec.zoom;
            float imgW = sw * drawScale, imgH = sh * drawScale;
            float left = frame.centerX() - spec.cx * imgW;
            float top = frame.centerY() - spec.cy * imgH;
            dstRect.set(Math.round(left), Math.round(top), Math.round(left + imgW), Math.round(top + imgH));
            srcRect.set(0, 0, sw, sh);
            canvas.drawBitmap(src, srcRect, dstRect, bmpPaint);

            int w = getWidth(), h = getHeight();
            canvas.drawRect(0, 0, w, frame.top, maskPaint);
            canvas.drawRect(0, frame.bottom, w, h, maskPaint);
            canvas.drawRect(0, frame.top, frame.left, frame.bottom, maskPaint);
            canvas.drawRect(frame.right, frame.top, w, frame.bottom, maskPaint);
            canvas.drawRect(frame, borderPaint);
            for (int i = 1; i <= 2; i++) {
                float x = frame.left + frame.width() * i / 3f;
                float y = frame.top + frame.height() * i / 3f;
                canvas.drawLine(x, frame.top, x, frame.bottom, gridPaint);
                canvas.drawLine(frame.left, y, frame.right, y, gridPaint);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            scaleDetector.onTouchEvent(ev);
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                lastX = ev.getX(); lastY = ev.getY();
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_UP) {
                int remaining = (ev.getActionIndex() == 0) ? 1 : 0;
                if (ev.getPointerCount() > remaining) {
                    lastX = ev.getX(remaining); lastY = ev.getY(remaining);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE && ev.getPointerCount() == 1 && !scaleDetector.isInProgress()) {
                float x = ev.getX(), y = ev.getY();
                float dx = x - lastX, dy = y - lastY;
                lastX = x; lastY = y;
                float drawScale = baseScale * spec.zoom;
                spec.cx -= dx / (Math.max(1, src.getWidth()) * drawScale);
                spec.cy -= dy / (Math.max(1, src.getHeight()) * drawScale);
                clampSpec();
                invalidate();
                return true;
            }
            return true;
        }

        @Override public boolean onScale(ScaleGestureDetector detector) {
            spec.zoom *= detector.getScaleFactor();
            clampSpec();
            invalidate();
            if (zoomChanged != null) zoomChanged.onZoom(spec.zoom);
            return true;
        }

        @Override public boolean onScaleBegin(ScaleGestureDetector detector) { return true; }

        @Override public void onScaleEnd(ScaleGestureDetector detector) {}
    }

    public static void show(Context ctx, Bitmap src, ImagePipeline.CropSpec initial,
                            String title, OnCrop cb) throws Exception {
        show(ctx, src, ImagePipeline.WALLPAPER_W, ImagePipeline.WALLPAPER_H, initial, title,
                "默认自动居中铺满 1280×480；拖动图片移动，双指或滑块缩放（1.0×–4.0×），确认后生成 8-bit RGBA PNG。", cb);
    }

    public static void show(Context ctx, Bitmap src, int targetW, int targetH,
                            ImagePipeline.CropSpec initial, String title, String hintText,
                            OnCrop cb) throws Exception {
        if (ctx == null || src == null || src.isRecycled()) throw new Exception("裁剪源图无效");
        if (ctx instanceof android.app.Activity) {
            android.app.Activity a = (android.app.Activity) ctx;
            if (a.isFinishing() || a.isDestroyed()) {
                if (!src.isRecycled()) src.recycle();
                return;
            }
        }
        final int tw = Math.max(16, targetW);
        final int th = Math.max(16, targetH);
        final ImagePipeline.CropSpec spec = initial == null ? new ImagePipeline.CropSpec() : initial;
        spec.clamp();
        final DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        final float density = dm.density;

        final CropView view = new CropView(ctx, src, tw, th, spec);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(12 * density);
        box.setPadding(pad, pad / 2, pad, pad / 2);
        int cropH = Math.max(140,
                Math.min(Math.round(dm.heightPixels * 0.48f), Math.round(320 * density)));
        box.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cropH));

        final TextView tvZoom = new TextView(ctx);
        tvZoom.setTextColor(0xFFB9C7DA);
        tvZoom.setTextSize(12);
        box.addView(tvZoom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        final SeekBar bar = new SeekBar(ctx);
        bar.setMax(300); // 100%..400%
        bar.setProgress(Math.round((spec.zoom - 1f) * 100f));
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView hint = new TextView(ctx);
        hint.setTextColor(0xFF8FA6C0);
        hint.setTextSize(12);
        hint.setText(hintText == null ? "拖动画面移动，双指或滑块缩放（1.0×–4.0×）。" : hintText);
        box.addView(hint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        final boolean[] syncing = {false};
        final Runnable syncLabel = () -> tvZoom.setText(String.format(java.util.Locale.US, "缩放 %.2f×", spec.zoom));
        syncLabel.run();
        view.setZoomChanged(z -> {
            if (syncing[0]) return;
            syncing[0] = true;
            bar.setProgress(Math.round((PixelOps.clampf(z, 1f, 4f) - 1f) * 100f));
            syncLabel.run();
            syncing[0] = false;
        });
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || syncing[0]) return;
                syncing[0] = true;
                view.setZoom(1f + progress / 100f);
                syncLabel.run();
                syncing[0] = false;
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        final AlertDialog dlg = new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("确认裁剪", (d, w) -> {
                    ImagePipeline.CropSpec out = view.getSpec();
                    if (cb != null) cb.onConfirm(out);
                })
                .setNegativeButton("取消", null)
                .setNeutralButton("自动居中", null)
                .create();
        dlg.setCanceledOnTouchOutside(false);
        dlg.setOnShowListener(d -> {
            try {
                if (dlg.getWindow() != null) {
                    dlg.getWindow().setLayout(Math.round(dm.widthPixels * 0.72f), ViewGroup.LayoutParams.WRAP_CONTENT);
                }
                android.widget.Button neutral = dlg.getButton(AlertDialog.BUTTON_NEUTRAL);
                if (neutral != null) {
                    neutral.setOnClickListener(v -> {
                        view.resetAuto();
                        syncing[0] = true;
                        bar.setProgress(0);
                        syncLabel.run();
                        syncing[0] = false;
                    });
                }
            } catch (Throwable ignored) {}
        });
        dlg.setOnDismissListener(d -> {
            if (!src.isRecycled()) src.recycle();
        });
        try {
            dlg.show();
        } catch (Throwable t) {
            if (!src.isRecycled()) src.recycle();
            throw new Exception("无法打开裁剪窗口: " + t.getMessage());
        }
    }
}
