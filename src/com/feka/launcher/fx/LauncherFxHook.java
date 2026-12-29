package com.feka.launcher.fx;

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
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v1.3: Deep Sea Liquid Glass (closed bubbles, open folder panel, floating dock pill)
 *       + Frosted GPU blur depth parallax + zero-overlap fluid folder cascade + 120Hz jiggle.
 */
public class LauncherFxHook implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.android.launcher3";
    private static final DecelerateInterpolator PRESS_INTERP = new DecelerateInterpolator(1.6f);
    private static final OvershootInterpolator SPRING_INTERP = new OvershootInterpolator(2.5f);
    private static final OvershootInterpolator FOLDER_INTERP = new OvershootInterpolator(1.75f);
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

        XposedBridge.log("feka-launcher-fx v1.3: Deep Sea Liquid Glass + Blur Parallax active");
    }

    private static float dp(View v, float value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    private static GradientDrawable makeLiquidGlass(View v, float radiusDp, boolean isDock) {
        int[] colors = isDock
                ? new int[]{0xB8092947, 0xA6041528, 0xB808233E}
                : new int[]{0xD80A2D4F, 0xCC041428, 0xD807213B};
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        gd.setCornerRadius(dp(v, radiusDp));
        gd.setStroke(Math.max(2, (int) dp(v, isDock ? 1.3f : 1.5f)), isDock ? 0x7090E0EF : 0x80BAE6FD);
        return gd;
    }

    private static View findWorkspace(View from) {
        try {
            View root = from.getRootView();
            if (root == null) return null;
            int id = from.getResources().getIdentifier("workspace", "id", TARGET_PKG);
            if (id != 0) {
                View ws = root.findViewById(id);
                if (ws != null) return ws;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void restoreWorkspace(View ref) {
        try {
            View ws = findWorkspace(ref);
            if (ws == null) return;
            ws.animate().cancel();
            if (Build.VERSION.SDK_INT >= 31) {
                ws.setRenderEffect(null);
            }
            ws.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .alpha(1.0f)
                    .translationY(0f)
                    .setDuration(260)
                    .setInterpolator(FOLDER_INTERP)
                    .withLayer()
                    .start();
        } catch (Throwable ignored) {}
    }

    /** Paints translucent Deep Sea Liquid Glass bubble + Fresnel cyan rim behind closed folder icons */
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

                                // Deep Sea liquid glass fill
                                PREVIEW_FILL.setShader(new RadialGradient(
                                        cx - r * 0.28f, cy - r * 0.30f, r * 1.3f,
                                        new int[]{0x99124872, 0xB8061B32, 0xCC030F1F},
                                        new float[]{0f, 0.55f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r, PREVIEW_FILL);

                                // Fresnel cyan rim
                                PREVIEW_RIM.setStrokeWidth(Math.max(2.5f, r * 0.042f));
                                PREVIEW_RIM.setShader(new LinearGradient(
                                        cx - r, cy - r, cx + r, cy + r,
                                        new int[]{0x99BAE6FD, 0x3338BDF8, 0x7090E0EF},
                                        new float[]{0f, 0.5f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r - PREVIEW_RIM.getStrokeWidth() * 0.5f, PREVIEW_RIM);

                                // Skip default flat grey circle
                                param.setResult(null);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip PreviewBackground.drawBackground (" + t.getMessage() + ")");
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

                                // Force real Deep Sea Liquid Glass on BOTH Folder view & mBackground field
                                GradientDrawable glass = makeLiquidGlass(folder, 28f, false);
                                try {
                                    XposedHelpers.setObjectField(folder, "mBackground", glass);
                                } catch (Throwable ignored) {}
                                folder.setBackground(glass);
                                folder.setElevation(dp(folder, 18f));
                                folder.setClipToOutline(true);
                                folder.invalidate();

                                // Clean centered pop (zero crooked overlap rotation!)
                                folder.setRotation(0f);
                                folder.setScaleX(0.92f);
                                folder.setScaleY(0.92f);
                                folder.animate()
                                        .scaleX(1.0f)
                                        .scaleY(1.0f)
                                        .setDuration(300)
                                        .setInterpolator(FOLDER_INTERP)
                                        .start();

                                // Frosted GPU blur + depth push-back on Workspace (eliminates harsh overlap!)
                                View ws = findWorkspace(folder);
                                if (ws != null) {
                                    ws.animate().cancel();
                                    if (Build.VERSION.SDK_INT >= 31) {
                                        ws.setRenderEffect(RenderEffect.createBlurEffect(
                                                22f, 22f, Shader.TileMode.CLAMP));
                                    }
                                    ws.animate()
                                            .scaleX(0.90f)
                                            .scaleY(0.90f)
                                            .alpha(0.28f)
                                            .translationY(0f)
                                            .setDuration(240)
                                            .setInterpolator(DEPTH_INTERP)
                                            .withLayer()
                                            .start();
                                }

                                // Fluid staggered liquid cascade on inner folder items
                                folder.post(new Runnable() {
                                    @Override
                                    public void run() {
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
                if (folder != null) restoreWorkspace(folder);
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
                                    hotseat.setElevation(dp(hotseat, 6f));
                                }
                                // Balanced floating margin above gesture pill bar (fixes cramped bottom!)
                                ViewGroup.LayoutParams lp = hotseat.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                                    int wantH = (int) dp(hotseat, 14f);
                                    int wantB = (int) dp(hotseat, 22f);
                                    if (mlp.leftMargin != wantH || mlp.bottomMargin != wantB) {
                                        mlp.leftMargin = wantH;
                                        mlp.rightMargin = wantH;
                                        mlp.bottomMargin = wantB;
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
