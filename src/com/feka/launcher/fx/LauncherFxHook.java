package com.feka.launcher.fx;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v1.4: Real compositor wallpaper blur behind Liquid Glass + centered opened Folder
 *       + blurred Workspace & Hotseat depth parallax + lifted floating dock pill
 *       + brighter Deep Sea Liquid Glass folder bubbles + 120Hz jiggle physics.
 */
public class LauncherFxHook implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.android.launcher3";
    private static final DecelerateInterpolator PRESS_INTERP = new DecelerateInterpolator(1.6f);
    private static final OvershootInterpolator SPRING_INTERP = new OvershootInterpolator(2.5f);
    private static final OvershootInterpolator FOLDER_INTERP = new OvershootInterpolator(1.7f);
    private static final OvershootInterpolator ITEM_INTERP = new OvershootInterpolator(2.1f);
    private static final DecelerateInterpolator DEPTH_INTERP = new DecelerateInterpolator(2.0f);

    private static final Paint PREVIEW_FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint PREVIEW_RIM = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static long lastScrollMs = 0L;
    private static int lastScrollX = 0;

    static {
        PREVIEW_FILL.setStyle(Paint.Style.FILL);
        PREVIEW_RIM.setStyle(Paint.Style.STROKE);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        hookTouchJiggle("com.android.launcher3.BubbleTextView", lpparam.classLoader);
        hookTouchJiggle("com.android.launcher3.folder.FolderIcon", lpparam.classLoader);
        hookPreviewBackgroundGlass(lpparam.classLoader);
        hookFolderOpenParallax(lpparam.classLoader);
        hookFolderCloseParallax(lpparam.classLoader);
        hookHotseatLiquidGlass(lpparam.classLoader);
        hookWorkspaceScroll(lpparam.classLoader);

        XposedBridge.log("feka-launcher-fx v1.4: Real Blur + Centered Liquid Glass active");
    }

    private static float dp(View v, float value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    private static GradientDrawable makeLiquidGlass(View v, float radiusDp, boolean isDock) {
        // Slightly more translucent so the blurred Deep Sea wallpaper glows right through!
        int[] colors = isDock
                ? new int[]{0x9E0B3054, 0x8A04182D, 0x9E072440}
                : new int[]{0xB00C3459, 0x9C05182E, 0xB0082542};
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        gd.setCornerRadius(dp(v, radiusDp));
        gd.setStroke(Math.max(2, (int) dp(v, isDock ? 1.4f : 1.6f)), isDock ? 0x8090E0EF : 0x99BAE6FD);
        return gd;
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

    private static Window findWindow(View v) {
        try {
            Context ctx = v.getContext();
            while (ctx instanceof ContextWrapper) {
                if (ctx instanceof Activity) return ((Activity) ctx).getWindow();
                ctx = ((ContextWrapper) ctx).getBaseContext();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void setWallpaperBlur(View ref, int radiusPx) {
        try {
            if (Build.VERSION.SDK_INT < 31) return;
            Window w = findWindow(ref);
            if (w == null) return;
            if (radiusPx > 0) {
                w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                WindowManager.LayoutParams attrs = w.getAttributes();
                attrs.setBlurBehindRadius(radiusPx);
                w.setAttributes(attrs);
            } else {
                w.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                WindowManager.LayoutParams attrs = w.getAttributes();
                attrs.setBlurBehindRadius(0);
                w.setAttributes(attrs);
            }
        } catch (Throwable ignored) {}
    }

    private static void restoreBehindFolder(View ref) {
        try {
            setWallpaperBlur(ref, 0);

            View ws = findByIdName(ref, "workspace");
            if (ws != null) {
                ws.animate().cancel();
                if (Build.VERSION.SDK_INT >= 31) ws.setRenderEffect(null);
                ws.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .alpha(1.0f)
                        .translationY(0f)
                        .setDuration(260)
                        .setInterpolator(FOLDER_INTERP)
                        .withLayer()
                        .start();
            }

            View hs = findByIdName(ref, "hotseat");
            if (hs != null) {
                hs.animate().cancel();
                if (Build.VERSION.SDK_INT >= 31) hs.setRenderEffect(null);
                hs.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .alpha(1.0f)
                        .setDuration(260)
                        .setInterpolator(FOLDER_INTERP)
                        .withLayer()
                        .start();
            }
        } catch (Throwable ignored) {}
    }

    /** Crisp Deep Sea Liquid Glass bubble + Fresnel cyan rim on closed folders */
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

                                // Luminous Deep Sea Liquid Glass sphere fill
                                PREVIEW_FILL.setShader(new RadialGradient(
                                        cx - r * 0.28f, cy - r * 0.30f, r * 1.3f,
                                        new int[]{0xB8185B8E, 0xCC072440, 0xDC041426},
                                        new float[]{0f, 0.55f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r, PREVIEW_FILL);

                                // Bright Fresnel cyan/ice rim
                                PREVIEW_RIM.setStrokeWidth(Math.max(3.0f, r * 0.048f));
                                PREVIEW_RIM.setShader(new LinearGradient(
                                        cx - r, cy - r, cx + r, cy + r,
                                        new int[]{0xCCBAE6FD, 0x5538BDF8, 0x9990E0EF},
                                        new float[]{0f, 0.5f, 1f},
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
                                            .scaleX(0.88f)
                                            .scaleY(0.88f)
                                            .rotation(norm * 2.8f)
                                            .setDuration(75)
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
                                            .setDuration(340)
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

    private void hookFolderOpenParallax(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "animateOpen",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                final View folder = (View) param.thisObject;
                                if (folder == null) return;

                                GradientDrawable glass = makeLiquidGlass(folder, 30f, false);
                                try {
                                    XposedHelpers.setObjectField(folder, "mBackground", glass);
                                } catch (Throwable ignored) {}
                                folder.setBackground(glass);
                                folder.setElevation(dp(folder, 20f));
                                folder.setClipToOutline(true);
                                folder.invalidate();

                                // Real compositor wallpaper blur behind the Liquid Glass folder!
                                setWallpaperBlur(folder, 64);

                                // Blur + depth push-back on Workspace behind folder
                                View ws = findByIdName(folder, "workspace");
                                if (ws != null) {
                                    ws.animate().cancel();
                                    if (Build.VERSION.SDK_INT >= 31) {
                                        ws.setRenderEffect(RenderEffect.createBlurEffect(
                                                28f, 28f, Shader.TileMode.CLAMP));
                                    }
                                    ws.animate()
                                            .scaleX(0.90f)
                                            .scaleY(0.90f)
                                            .alpha(0.32f)
                                            .translationY(0f)
                                            .setDuration(240)
                                            .setInterpolator(DEPTH_INTERP)
                                            .withLayer()
                                            .start();
                                }

                                // Also blur + dim Hotseat dock behind open folder so whole scene feels cohesive
                                View hs = findByIdName(folder, "hotseat");
                                if (hs != null) {
                                    hs.animate().cancel();
                                    if (Build.VERSION.SDK_INT >= 31) {
                                        hs.setRenderEffect(RenderEffect.createBlurEffect(
                                                18f, 18f, Shader.TileMode.CLAMP));
                                    }
                                    hs.animate()
                                            .scaleX(0.94f)
                                            .scaleY(0.94f)
                                            .alpha(0.45f)
                                            .setDuration(240)
                                            .setInterpolator(DEPTH_INTERP)
                                            .withLayer()
                                            .start();
                                }

                                // Smoothly center Folder horizontally & vertically + cascade items!
                                folder.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            View parent = (View) folder.getParent();
                                            float targetTx = 0f;
                                            float targetTy = 0f;
                                            if (parent != null && folder.getWidth() > 0 && folder.getHeight() > 0) {
                                                float wantLeft = (parent.getWidth() - folder.getWidth()) * 0.5f;
                                                float wantTop = (parent.getHeight() - folder.getHeight()) * 0.44f;
                                                targetTx = wantLeft - folder.getLeft();
                                                targetTy = wantTop - folder.getTop();
                                            }
                                            folder.setRotation(0f);
                                            folder.setScaleX(0.90f);
                                            folder.setScaleY(0.90f);
                                            folder.animate()
                                                    .translationX(targetTx)
                                                    .translationY(targetTy)
                                                    .scaleX(1.0f)
                                                    .scaleY(1.0f)
                                                    .setDuration(300)
                                                    .setInterpolator(FOLDER_INTERP)
                                                    .start();
                                        } catch (Throwable ignored) {}
                                        animateFolderItems(folder);
                                    }
                                });
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.animateOpen (" + t.getMessage() + ")");
        }
    }

    private static void animateFolderItems(View folder) {
        try {
            if (!(folder instanceof ViewGroup)) return;
            cascadeChildren((ViewGroup) folder, 0, 0, folder);
        } catch (Throwable ignored) {}
    }

    private static int cascadeChildren(ViewGroup vg, int depth, int idx, View ref) {
        if (depth > 4) return idx;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child.getClass().getSimpleName().contains("BubbleTextView")) {
                float offsetY = dp(ref, 18f);
                float tilt = (idx % 2 == 0) ? -3.2f : 3.2f;
                child.animate().cancel();
                child.setAlpha(0f);
                child.setTranslationY(offsetY);
                child.setScaleX(0.80f);
                child.setScaleY(0.80f);
                child.setRotation(tilt);
                child.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotation(0f)
                        .setStartDelay(Math.min(180, idx * 18L))
                        .setDuration(280)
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

    private void hookFolderCloseParallax(ClassLoader cl) {
        XC_MethodHook restoreHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                View folder = (View) param.thisObject;
                if (folder != null) restoreBehindFolder(folder);
            }
        };
        try {
            XposedHelpers.findAndHookMethod("com.android.launcher3.folder.Folder", cl, "animateClosed", restoreHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod("com.android.launcher3.folder.Folder", cl, "closeComplete", boolean.class, restoreHook);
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
                                if (!(hotseat.getBackground() instanceof GradientDrawable)) {
                                    int padH = (int) dp(hotseat, 10f);
                                    int padV = (int) dp(hotseat, 6f);
                                    hotseat.setBackground(makeLiquidGlass(hotseat, 34f, true));
                                    hotseat.setPadding(padH, padV, padH, padV);
                                    hotseat.setElevation(dp(hotseat, 8f));
                                }
                                // Guarantee clean lift above gesture bar even if DeviceProfile overwrites margins
                                hotseat.setTranslationY(-dp(hotseat, 16f));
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

                                float tilt = Math.max(-1.6f, Math.min(1.6f, -dx * 0.045f));
                                ViewGroup ws = (ViewGroup) param.thisObject;
                                for (int i = 0; i < ws.getChildCount(); i++) {
                                    View page = ws.getChildAt(i);
                                    if (page != null && page.getVisibility() == View.VISIBLE) {
                                        page.animate().cancel();
                                        page.setRotation(tilt);
                                        page.animate()
                                                .rotation(0f)
                                                .setDuration(260)
                                                .setInterpolator(FOLDER_INTERP)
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
