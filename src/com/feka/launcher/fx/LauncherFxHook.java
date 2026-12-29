package com.feka.launcher.fx;

import android.graphics.drawable.GradientDrawable;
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
 * v1.2: Deep Sea Liquid Glass + 120Hz Bouncy Fluid & Parallax Folder Transitions for Trebuchet.
 */
public class LauncherFxHook implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.android.launcher3";
    private static final DecelerateInterpolator PRESS_INTERP = new DecelerateInterpolator(1.6f);
    private static final OvershootInterpolator SPRING_INTERP = new OvershootInterpolator(2.6f);
    private static final OvershootInterpolator FOLDER_INTERP = new OvershootInterpolator(2.0f);
    private static final OvershootInterpolator ITEM_INTERP = new OvershootInterpolator(2.2f);
    private static final DecelerateInterpolator DEPTH_INTERP = new DecelerateInterpolator(1.8f);

    private static long lastScrollMs = 0L;
    private static int lastScrollX = 0;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        hookTouchJiggle("com.android.launcher3.BubbleTextView", lpparam.classLoader);
        hookTouchJiggle("com.android.launcher3.folder.FolderIcon", lpparam.classLoader);
        hookFolderOpenParallax(lpparam.classLoader);
        hookFolderCloseParallax(lpparam.classLoader);
        hookHotseatLiquidGlass(lpparam.classLoader);
        hookWorkspaceScroll(lpparam.classLoader);

        XposedBridge.log("feka-launcher-fx v1.2: Deep Sea Liquid Glass + Parallax active in " + TARGET_PKG);
    }

    private static float dp(View v, float value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    private static GradientDrawable makeLiquidGlass(View v, float radiusDp, boolean isDock) {
        int[] colors = isDock
                ? new int[]{0xAA0A2A48, 0x9905172B, 0xAA08223C}
                : new int[]{0xCC0A2844, 0xBE041426, 0xCC071E36};
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        gd.setCornerRadius(dp(v, radiusDp));
        gd.setStroke(Math.max(2, (int) dp(v, 1.3f)), isDock ? 0x6690E0EF : 0x73BAE6FD);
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

                                // Apply Deep Sea Liquid Glass backdrop with Fresnel rim
                                folder.setBackground(makeLiquidGlass(folder, 28f, false));

                                // Fluid pop entrance on folder panel
                                folder.setRotation(-1.8f);
                                folder.setScaleX(0.91f);
                                folder.setScaleY(0.91f);
                                folder.animate()
                                        .rotation(0f)
                                        .scaleX(1.0f)
                                        .scaleY(1.0f)
                                        .setDuration(320)
                                        .setInterpolator(FOLDER_INTERP)
                                        .start();

                                // Depth parallax push-back on Workspace behind folder
                                View ws = findWorkspace(folder);
                                if (ws != null) {
                                    ws.animate().cancel();
                                    ws.animate()
                                            .scaleX(0.93f)
                                            .scaleY(0.93f)
                                            .alpha(0.70f)
                                            .translationY(-dp(folder, 8f))
                                            .setDuration(260)
                                            .setInterpolator(DEPTH_INTERP)
                                            .withLayer()
                                            .start();
                                }

                                // Fluid staggered cascade wave on folder items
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
            int idx = 0;
            // Walk up to 4 levels deep to reach ShortcutAndWidgetContainer items
            idx = cascadeChildren((ViewGroup) folder, 0, idx, folder);
        } catch (Throwable ignored) {}
    }

    private static int cascadeChildren(ViewGroup vg, int depth, int idx, View ref) {
        if (depth > 4) return idx;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            String cn = child.getClass().getSimpleName();
            if (cn.contains("BubbleTextView")) {
                float offsetY = dp(ref, 18f);
                float tilt = (idx % 2 == 0) ? -4.2f : 4.2f;
                child.animate().cancel();
                child.setAlpha(0f);
                child.setTranslationY(offsetY);
                child.setScaleX(0.78f);
                child.setScaleY(0.78f);
                child.setRotation(tilt);
                child.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotation(0f)
                        .setStartDelay(Math.min(220, idx * 22L))
                        .setDuration(300)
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
                                View ws = findWorkspace(folder);
                                if (ws != null) {
                                    ws.animate().cancel();
                                    ws.animate()
                                            .scaleX(1.0f)
                                            .scaleY(1.0f)
                                            .alpha(1.0f)
                                            .translationY(0f)
                                            .setDuration(280)
                                            .setInterpolator(FOLDER_INTERP)
                                            .withLayer()
                                            .start();
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.closeComplete (" + t.getMessage() + ")");
        }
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
                                    int padV = (int) dp(hotseat, 4f);
                                    hotseat.setBackground(makeLiquidGlass(hotseat, 34f, true));
                                    hotseat.setPadding(padH, padV, padH, padV);
                                    hotseat.setElevation(dp(hotseat, 4f));
                                }
                                // Floating inset margin so the dock reads like a glass pill
                                ViewGroup.LayoutParams lp = hotseat.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                                    int wantH = (int) dp(hotseat, 16f);
                                    int wantB = (int) dp(hotseat, 12f);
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
