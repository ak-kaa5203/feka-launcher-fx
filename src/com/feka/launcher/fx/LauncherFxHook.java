package com.feka.launcher.fx;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v1.5: Matches user's exact Rustify + frosted Liquid Glass pill references:
 *   - Soft frosted deep-teal glass fill + cloudy inner frost glow + delicate white specular rim
 *   - ZERO blur on Workspace/Hotseat/Wallpaper (fixes App Drawer glow leak bug!)
 *   - Silky 120Hz folder open & close animation (zero translation jump/snap!)
 *   - Bouncy Fluid icon/folder touch jiggle & subtle scroll tilt
 */
public class LauncherFxHook implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.android.launcher3";
    private static final DecelerateInterpolator PRESS_INTERP = new DecelerateInterpolator(1.6f);
    private static final OvershootInterpolator SPRING_INTERP = new OvershootInterpolator(2.3f);
    private static final OvershootInterpolator FOLDER_OPEN_INTERP = new OvershootInterpolator(1.45f);
    private static final DecelerateInterpolator FOLDER_CLOSE_INTERP = new DecelerateInterpolator(2.0f);
    private static final OvershootInterpolator ITEM_INTERP = new OvershootInterpolator(1.9f);

    private static final Paint PREVIEW_BASE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint PREVIEW_GLOW = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint PREVIEW_RIM = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static long lastScrollMs = 0L;
    private static int lastScrollX = 0;

    static {
        PREVIEW_BASE.setStyle(Paint.Style.FILL);
        PREVIEW_GLOW.setStyle(Paint.Style.FILL);
        PREVIEW_RIM.setStyle(Paint.Style.STROKE);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        hookTouchJiggle("com.android.launcher3.BubbleTextView", lpparam.classLoader);
        hookTouchJiggle("com.android.launcher3.folder.FolderIcon", lpparam.classLoader);
        hookPreviewBackgroundGlass(lpparam.classLoader);
        hookFolderOpen(lpparam.classLoader);
        hookFolderClose(lpparam.classLoader);
        hookHotseatLiquidGlass(lpparam.classLoader);
        hookWorkspaceScroll(lpparam.classLoader);
        hookAllAppsReset(lpparam.classLoader);

        XposedBridge.log("feka-launcher-fx v1.5: Rustify Liquid Glass + Smooth Close active");
    }

    private static float dp(View v, float value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    private static View findByIdName(View from, String idName) {
        try {
            View root = from.getRootView();
            if (root == null) return null;
            int id = from.getResources().getIdentifier(idName, "id", TARGET_PKG);
            if (id != 0) return root.findViewById(id);
        } catch (Throwable ignored) {}
        return null;
    }

    /** Clean reset — guarantees NO stray blur or alpha leak into Home or App Drawer */
    private static void resetBackgroundViews(View ref) {
        try {
            for (String id : new String[]{"workspace", "hotseat"}) {
                View v = findByIdName(ref, id);
                if (v == null) continue;
                v.animate().cancel();
                if (Build.VERSION.SDK_INT >= 31) v.setRenderEffect(null);
                v.setAlpha(1.0f);
                v.setScaleX(1.0f);
                v.setScaleY(1.0f);
                v.setTranslationY(id.equals("hotseat") ? -dp(ref, 14f) : 0f);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Custom frosted Liquid Glass drawable matching user's reference pill:
     * muted deep-teal translucent body + cloudy inner white frost sheen + delicate specular edge rim.
     */
    private static final class LiquidGlassDrawable extends Drawable {
        private final float radiusPx;
        private final float rimPx;
        private final int topColor;
        private final int botColor;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint frostPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        LiquidGlassDrawable(float radiusPx, float rimPx, int topColor, int botColor) {
            this.radiusPx = radiusPx;
            this.rimPx = rimPx;
            this.topColor = topColor;
            this.botColor = botColor;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(rimPx);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float inset = rimPx * 0.5f;
            rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);

            // 1. Muted deep-teal translucent glass base
            fillPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.left, rect.bottom,
                    topColor, botColor, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, fillPaint);

            // 2. Cloudy inner frosted white sheen at top-left & bottom-right (matches pill ref!)
            frostPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.left, rect.bottom,
                    new int[]{0x2EFFFFFF, 0x06FFFFFF, 0x04FFFFFF, 0x26E2F1F5},
                    new float[]{0f, 0.28f, 0.72f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, frostPaint);

            // 3. Soft radial specular bloom at bottom-center / top-center edge
            float cx = rect.centerX();
            float rad = Math.max(rect.width(), rect.height()) * 0.62f;
            frostPaint.setShader(new RadialGradient(
                    cx, rect.bottom, rad,
                    new int[]{0x24DCECF2, 0x00DCECF2},
                    new float[]{0f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, frostPaint);

            // 4. Delicate white specular rim (stronger top-left & bottom, gentle sides)
            rimPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{0x66FFFFFF, 0x1EFFFFFF, 0x18FFFFFF, 0x55DCECF2},
                    new float[]{0f, 0.35f, 0.68f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, rimPaint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Closed folder bubbles matching the circular frosted glass home button reference */
    private void hookPreviewBackgroundGlass(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.PreviewBackground", cl,
                    "drawBackground", Canvas.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object pb = param.thisObject;
                                Canvas canvas = (Canvas) param.args[0];
                                if (pb == null || canvas == null) return;

                                int previewSize = (Integer) XposedHelpers.getObjectField(pb, "previewSize");
                                int baseX = (Integer) XposedHelpers.getObjectField(pb, "basePreviewOffsetX");
                                int baseY = (Integer) XposedHelpers.getObjectField(pb, "basePreviewOffsetY");
                                float mScale = (Float) XposedHelpers.getObjectField(pb, "mScale");

                                float r = (previewSize * 0.5f) * mScale;
                                float cx = baseX + previewSize * 0.5f;
                                float cy = baseY + previewSize * 0.5f;

                                // Soft frosted slate-teal translucent base
                                PREVIEW_BASE.setShader(new LinearGradient(
                                        cx, cy - r, cx, cy + r,
                                        0x99263946, 0xAA0C1E28, Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r, PREVIEW_BASE);

                                // Inner cloudy white frost sheen near bottom & top (like home pill ref!)
                                PREVIEW_GLOW.setShader(new RadialGradient(
                                        cx, cy + r * 0.62f, r * 0.95f,
                                        new int[]{0x38E6F2F6, 0x00E6F2F6},
                                        new float[]{0f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r, PREVIEW_GLOW);

                                // Delicate white specular rim
                                PREVIEW_RIM.setStrokeWidth(Math.max(2.2f, r * 0.036f));
                                PREVIEW_RIM.setShader(new LinearGradient(
                                        cx - r, cy - r, cx + r, cy + r,
                                        new int[]{0x66FFFFFF, 0x1EFFFFFF, 0x1AFFFFFF, 0x52E2F1F5},
                                        new float[]{0f, 0.36f, 0.68f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r - PREVIEW_RIM.getStrokeWidth() * 0.5f, PREVIEW_RIM);

                                param.setResult(null);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip PreviewBackground (" + t.getMessage() + ")");
        }
    }

    private void hookTouchJiggle(final String className, ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    className, cl, "onTouchEvent", MotionEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                View v = (View) param.thisObject;
                                MotionEvent ev = (MotionEvent) param.args[0];
                                if (v == null || ev == null) return;

                                int action = ev.getActionMasked();
                                if (action == MotionEvent.ACTION_DOWN) {
                                    float half = Math.max(1f, v.getWidth() * 0.5f);
                                    float norm = Math.max(-1f, Math.min(1f, (ev.getX() - half) / half));
                                    v.animate().cancel();
                                    v.animate()
                                            .scaleX(0.89f)
                                            .scaleY(0.89f)
                                            .rotation(norm * 2.5f)
                                            .setDuration(70)
                                            .setInterpolator(PRESS_INTERP)
                                            .withLayer()
                                            .start();
                                } else if (action == MotionEvent.ACTION_UP
                                        || action == MotionEvent.ACTION_CANCEL) {
                                    v.animate().cancel();
                                    v.animate()
                                            .scaleX(1.0f)
                                            .scaleY(1.0f)
                                            .rotation(0f)
                                            .setDuration(320)
                                            .setInterpolator(SPRING_INTERP)
                                            .withLayer()
                                            .start();
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip " + className + " (" + t.getMessage() + ")");
        }
    }

    private void hookFolderOpen(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "animateOpen",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                final View folder = (View) param.thisObject;
                                if (folder == null) return;

                                // Always ensure NO stray blur on Workspace or Hotseat!
                                resetBackgroundViews(folder);

                                // Make native GradientDrawable mBackground transparent so ONLY our
                                // Rustify frosted LiquidGlassDrawable renders on Folder!
                                try {
                                    Object bgObj = XposedHelpers.getObjectField(folder, "mBackground");
                                    if (bgObj instanceof android.graphics.drawable.GradientDrawable) {
                                        android.graphics.drawable.GradientDrawable nativeBg =
                                                (android.graphics.drawable.GradientDrawable) bgObj;
                                        nativeBg.setColor(0x00000000);
                                        nativeBg.setStroke(0, 0x00000000);
                                    }
                                } catch (Throwable ignored) {}

                                final Drawable glass = new LiquidGlassDrawable(
                                        dp(folder, 28f),
                                        dp(folder, 1.3f),
                                        0xC8243E4E, // frosted deep slate-teal top (matches dock pill!)
                                        0xD4071A24  // abyssal deep sea bottom
                                );
                                folder.setBackground(glass);
                                folder.setElevation(dp(folder, 14f));
                                folder.setClipToOutline(false);

                                // Subtle clean fluid pop centered on screen
                                folder.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            // Re-apply after layout so Launcher3 never overwrites our glass
                                            folder.setBackground(glass);
                                            folder.invalidate();
                                            View parent = (View) folder.getParent();
                                            float targetTx = 0f;
                                            float targetTy = 0f;
                                            if (parent != null && folder.getWidth() > 0 && folder.getHeight() > 0) {
                                                float wantLeft = (parent.getWidth() - folder.getWidth()) * 0.5f;
                                                float wantTop = (parent.getHeight() - folder.getHeight()) * 0.44f;
                                                targetTx = wantLeft - folder.getLeft();
                                                targetTy = wantTop - folder.getTop();
                                            }
                                            folder.animate().cancel();
                                            folder.setRotation(0f);
                                            folder.setAlpha(0.82f);
                                            folder.setScaleX(0.89f);
                                            folder.setScaleY(0.89f);
                                            folder.animate()
                                                    .translationX(targetTx)
                                                    .translationY(targetTy)
                                                    .alpha(1.0f)
                                                    .scaleX(1.0f)
                                                    .scaleY(1.0f)
                                                    .setDuration(260)
                                                    .setInterpolator(FOLDER_OPEN_INTERP)
                                                    .start();
                                        } catch (Throwable ignored) {}
                                        if (folder instanceof ViewGroup) {
                                            cascadeChildren((ViewGroup) folder, 0, 0, folder);
                                        }
                                    }
                                });
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.animateOpen (" + t.getMessage() + ")");
        }
    }

    private static int cascadeChildren(ViewGroup vg, int depth, int idx, View ref) {
        if (depth > 4) return idx;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child.getClass().getSimpleName().contains("BubbleTextView")) {
                float offsetY = dp(ref, 14f);
                child.animate().cancel();
                child.setAlpha(0f);
                child.setTranslationY(offsetY);
                child.setScaleX(0.84f);
                child.setScaleY(0.84f);
                child.setRotation(0f);
                child.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setStartDelay(Math.min(160, idx * 16L))
                        .setDuration(250)
                        .setInterpolator(ITEM_INTERP)
                        .withLayer()
                        .start();
                idx++;
            } else if (child instanceof ViewGroup) {
                idx = cascadeChildren((ViewGroup) child, depth + 1, idx, ref);
            }
        }
        return idx;
    }

    private void hookFolderClose(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "animateClosed",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View folder = (View) param.thisObject;
                                if (folder == null) return;
                                // Smoothly scale & fade out from its CURRENT centered position (no jump!)
                                folder.animate().cancel();
                                folder.setRotation(0f);
                                folder.animate()
                                        .scaleX(0.86f)
                                        .scaleY(0.86f)
                                        .alpha(0f)
                                        .setDuration(190)
                                        .setInterpolator(FOLDER_CLOSE_INTERP)
                                        .start();
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "closeComplete",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                View folder = (View) param.thisObject;
                                if (folder == null) return;
                                folder.animate().cancel();
                                folder.setScaleX(1.0f);
                                folder.setScaleY(1.0f);
                                folder.setAlpha(1.0f);
                                folder.setTranslationX(0f);
                                folder.setTranslationY(0f);
                                folder.setRotation(0f);
                                resetBackgroundViews(folder);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}
    }

    private void hookAllAppsReset(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "onVisibilityChanged", View.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                View v = (View) param.thisObject;
                                if (v == null) return;
                                resetBackgroundViews(v);
                                // Clean deep-teal Rustify backdrop directly on App Drawer container
                                // (never touches home screen; stops dock icon glow bleeding through!)
                                if (v.getVisibility() == View.VISIBLE) {
                                    v.setBackground(new LiquidGlassDrawable(
                                            dp(v, 0f), 0f, 0xF2061A24, 0xF5030E14));
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}
    }

    private void hookHotseatLiquidGlass(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.Hotseat", cl, "onLayout",
                    boolean.class, int.class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                View hotseat = (View) param.thisObject;
                                if (hotseat == null) return;
                                if (!(hotseat.getBackground() instanceof LiquidGlassDrawable)) {
                                    int padH = (int) dp(hotseat, 10f);
                                    int padV = (int) dp(hotseat, 6f);
                                    hotseat.setBackground(new LiquidGlassDrawable(
                                            dp(hotseat, 34f),
                                            dp(hotseat, 1.15f),
                                            0x99243A47, // muted frosted slate-teal pill
                                            0xA6091B24
                                    ));
                                    hotseat.setPadding(padH, padV, padH, padV);
                                    hotseat.setElevation(dp(hotseat, 4f));
                                }
                                if (Build.VERSION.SDK_INT >= 31) {
                                    hotseat.setRenderEffect(null);
                                }
                                hotseat.setTranslationY(-dp(hotseat, 14f));
                                ViewGroup.LayoutParams lp = hotseat.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                                    int wantH = (int) dp(hotseat, 14f);
                                    if (mlp.leftMargin != wantH || mlp.rightMargin != wantH) {
                                        mlp.leftMargin = wantH;
                                        mlp.rightMargin = wantH;
                                        hotseat.setLayoutParams(mlp);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Hotseat.onLayout (" + t.getMessage() + ")");
        }
    }

    private void hookWorkspaceScroll(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.Workspace", cl, "onScrollChanged",
                    int.class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                long now = System.currentTimeMillis();
                                if (now - lastScrollMs < 16L) return;
                                int l = (Integer) param.args[0];
                                int dx = l - lastScrollX;
                                lastScrollX = l;
                                lastScrollMs = now;
                                if (Math.abs(dx) < 2) return;

                                float tilt = Math.max(-1.4f, Math.min(1.4f, -dx * 0.04f));
                                ViewGroup ws = (ViewGroup) param.thisObject;
                                for (int i = 0; i < ws.getChildCount(); i++) {
                                    View page = ws.getChildAt(i);
                                    if (page != null && page.getVisibility() == View.VISIBLE) {
                                        page.animate().cancel();
                                        page.setRotation(tilt);
                                        page.animate()
                                                .rotation(0f)
                                                .setDuration(240)
                                                .setInterpolator(FOLDER_OPEN_INTERP)
                                                .start();
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Workspace.onScrollChanged (" + t.getMessage() + ")");
        }
    }
}
