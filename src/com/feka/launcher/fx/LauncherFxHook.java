package com.feka.launcher.fx;

import android.animation.ObjectAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

import java.lang.reflect.Field;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v1.5.2:
 *  - Folder Liquid Glass rendered directly in Folder.dispatchDraw() (bypasses Trebuchet's opaque
 *    mBackground GradientDrawable & mBgColorAnimator grey override!)
 *  - True optical frosted blur ONLY clipped inside the opened Folder (1/8-res snapshot of
 *    workspace+hotseat with fast 2-pass stack blur; ZERO blur on Workspace/Hotseat/Wallpaper!)
 *  - Single unified 120Hz Folder open & close morph (centers via centerAboutIcon LayoutParams so
 *    FolderAnimationManager morphs cleanly back into the exact FolderIcon bubble with zero snap!)
 *  - Kills App Drawer all_apps_blur glow bleed completely via ActivityAllAppsContainerView,
 *    BaseDepthController, and ScrimView hooks using clean Rustify deep-teal backdrop (#05161F)
 */
public class LauncherFxHook implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.android.launcher3";
    private static final int DRAWER_BG_COLOR = 0xFC05161F; // opaque-ish Rustify deep ocean teal
    private static final int DRAWER_BG_RGB = 0x05161F;

    private static final DecelerateInterpolator PRESS_INTERP = new DecelerateInterpolator(1.6f);
    private static final OvershootInterpolator SPRING_INTERP = new OvershootInterpolator(2.3f);
    private static final OvershootInterpolator ITEM_INTERP = new OvershootInterpolator(1.6f);
    private static final Interpolator FOLDER_OPEN_INTERP = new PathInterpolator(0.16f, 1.0f, 0.28f, 1.0f);
    private static final Interpolator FOLDER_CLOSE_INTERP = new PathInterpolator(0.32f, 0.0f, 0.16f, 1.0f);
    private static final float HOTSEAT_LIFT_DP = 22f; // applied ON TOP of native 26dp bottom inset => ~48dp clear!

    private static final Paint PREVIEW_BASE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint PREVIEW_GLOW = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint PREVIEW_RIM = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static final Paint GLASS_IMG = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final Paint GLASS_FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint GLASS_FROST = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint GLASS_RIM = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF GLASS_RECT = new RectF();
    private static final Path GLASS_PATH = new Path();
    private static final Rect SRC_RECT = new Rect();
    private static final RectF DST_RECT = new RectF();

    private static Bitmap sBlurredBackdrop = null;
    private static int sBackdropW = 0;
    private static int sBackdropH = 0;
    private static final float BACKDROP_SCALE = 0.25f; // 1/4 scale => ~270x600 px (crisp frosted bokeh!)

    private static long lastScrollMs = 0L;
    private static int lastScrollX = 0;

    static {
        PREVIEW_BASE.setStyle(Paint.Style.FILL);
        PREVIEW_GLOW.setStyle(Paint.Style.FILL);
        PREVIEW_RIM.setStyle(Paint.Style.STROKE);
        GLASS_RIM.setStyle(Paint.Style.STROKE);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        hookTouchJiggle("com.android.launcher3.BubbleTextView", lpparam.classLoader);
        hookTouchJiggle("com.android.launcher3.folder.FolderIcon", lpparam.classLoader);
        hookGrid4x6Hotseat5(lpparam.classLoader);
        hookSquareWorkspaceCells(lpparam.classLoader);
        hookPreviewBackgroundGlass(lpparam.classLoader);
        hookFolderGlassAndMorph(lpparam.classLoader);
        hookFolderAnimationManager(lpparam.classLoader);
        hookHotseatLiquidGlass(lpparam.classLoader);
        hookWorkspaceScroll(lpparam.classLoader);
        hookAllAppsNoBlurGlow(lpparam.classLoader);
        hookDepthNoGlobalBlur(lpparam.classLoader);

        XposedBridge.log("feka-launcher-fx v1.7.0: True 1:1 Square 4x6 Grid + Raised 5-Dock + GPU Frost Glass active");
    }

    /**
     * Enforce TRUE 1:1 HyperOS-style square cells (cellWidth == cellHeight) on Workspace pages
     * so horizontal & vertical icon gaps match pixel-for-pixel and 2x2/4x1 card widgets sit
     * symmetrically without stretched vertical spacing!
     */
    private void hookSquareWorkspaceCells(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.CellLayout", cl, "onMeasure",
                    int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View clView = (View) param.thisObject;
                                if (clView == null) return;
                                Object parent = clView.getParent();
                                if (parent == null || !"Workspace".equals(parent.getClass().getSimpleName())) {
                                    return;
                                }
                                int countX = getIntFieldSafe(clView, "mCountX", -1);
                                int countY = getIntFieldSafe(clView, "mCountY", -1);
                                if (countX != 4 || countY != 6) return;

                                int measW = View.MeasureSpec.getSize((Integer) param.args[0]);
                                int measH = View.MeasureSpec.getSize((Integer) param.args[1]);
                                if (measW <= 0 || measH <= 0) return;

                                int padL = clView.getPaddingLeft();
                                int padR = clView.getPaddingRight();
                                int availW = measW - padL - padR;
                                if (availW <= 0) return;

                                int cellSize = availW / countX;
                                int wantGridH = cellSize * countY;
                                int excess = measH - wantGridH;
                                if (excess > 40) {
                                    // Balanced top breathing room below status bar, rest above lifted dock
                                    int wantTop = Math.max((int) dp(clView, 16f), Math.round(excess * 0.24f));
                                    int wantBot = excess - wantTop;
                                    if (clView.getPaddingTop() != wantTop || clView.getPaddingBottom() != wantBot) {
                                        clView.setPadding(padL, wantTop, padR, wantBot);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip hookSquareWorkspaceCells (" + t.getMessage() + ")");
        }
    }

    /** Override Trebuchet's 4_by_5 GridOption into a genuine 4x6 grid with 5 hotseat dock icons */
    private void hookGrid4x6Hotseat5(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.InvariantDeviceProfile", cl,
                    "initGridForDisplayOption",
                    "com.android.launcher3.util.DisplayController$Info",
                    "com.android.launcher3.InvariantDeviceProfile$DisplayOption",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object displayOpt = param.args[1];
                                if (displayOpt == null) return;
                                Object grid = XposedHelpers.getObjectField(displayOpt, "grid");
                                if (grid == null) return;
                                int cols = getIntFieldSafe(grid, "numColumns", -1);
                                int rows = getIntFieldSafe(grid, "numRows", -1);
                                if (cols == 4 && (rows == 5 || rows == 6)) {
                                    setIntFieldSafe(grid, "numRows", 6);
                                    setIntFieldSafe(grid, "numHotseatIcons", 5);
                                    setIntFieldSafe(grid, "numDatabaseHotseatIcons", 5);
                                    XposedBridge.log("feka-launcher-fx v1.6.0: patched GridOption 4x5 -> 4x6, hotseat=5");
                                }
                            } catch (Throwable t) {
                                XposedBridge.log("feka-launcher-fx: GridOption patch err: " + t.getMessage());
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object idp = param.thisObject;
                                if (idp == null) return;
                                if (getIntFieldSafe(idp, "numColumns", -1) == 4) {
                                    setIntFieldSafe(idp, "numRows", 6);
                                    setIntFieldSafe(idp, "numShownHotseatIcons", 5);
                                    setIntFieldSafe(idp, "numDatabaseHotseatIcons", 5);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip initGridForDisplayOption (" + t.getMessage() + ")");
        }
    }

    private static View getDragLayerSafe(View ref) {
        try {
            Object ctx = XposedHelpers.getObjectField(ref, "mActivityContext");
            if (ctx != null) {
                java.lang.reflect.Method m = ctx.getClass().getMethod("getDragLayer");
                Object dl = m.invoke(ctx);
                if (dl instanceof View) return (View) dl;
            }
        } catch (Throwable ignored) {}
        return (ref.getParent() instanceof View) ? (View) ref.getParent() : findByIdName(ref, "drag_layer");
    }

    private static View findInDragLayer(View ref, String idName) {
        try {
            View dl = getDragLayerSafe(ref);
            if (dl != null) {
                int id = ref.getResources().getIdentifier(idName, "id", TARGET_PKG);
                if (id != 0) {
                    View v = dl.findViewById(id);
                    if (v != null) return v;
                }
            }
        } catch (Throwable ignored) {}
        return findByIdName(ref, idName);
    }

    private static float dp(View v, float value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    private static boolean setIntFieldSafe(Object target, String name, int val) {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.setInt(target, val);
                return true;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private static int getIntFieldSafe(Object target, String name, int fallback) {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.getInt(target);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static void setObjFieldSafe(Object target, String name, Object val) {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, val);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return;
            }
        }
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

    /** Only clear stray RenderEffect blur — never force hotseat alpha=1 when AllApps is open! */
    private static void clearRenderEffects(View ref) {
        try {
            if (Build.VERSION.SDK_INT < 31) return;
            for (String id : new String[]{"workspace", "hotseat"}) {
                View v = findInDragLayer(ref, id);
                if (v != null) v.setRenderEffect(null);
            }
        } catch (Throwable ignored) {}
    }

    /** Clean reset — guarantees NO stray blur or alpha leak when returning to Home */
    private static void resetBackgroundViews(View ref) {
        try {
            for (String id : new String[]{"workspace", "hotseat"}) {
                View v = findInDragLayer(ref, id);
                if (v == null) continue;
                v.animate().cancel();
                if (Build.VERSION.SDK_INT >= 31) v.setRenderEffect(null);
                v.setAlpha(1.0f);
                v.setScaleX(1.0f);
                v.setScaleY(1.0f);
                v.setTranslationY(id.equals("hotseat") ? -dp(ref, HOTSEAT_LIFT_DP) : 0f);
            }
        } catch (Throwable ignored) {}
    }

    /** Helper to pull Window from Launcher Activity / Context for PixelCopy GPU capture */
    private static Window getWindowSafe(View ref) {
        try {
            Object ctx = XposedHelpers.getObjectField(ref, "mActivityContext");
            if (ctx instanceof android.app.Activity) {
                return ((android.app.Activity) ctx).getWindow();
            }
        } catch (Throwable ignored) {}
        try {
            android.content.Context c = ref.getContext();
            while (c instanceof android.content.ContextWrapper) {
                if (c instanceof android.app.Activity) return ((android.app.Activity) c).getWindow();
                c = ((android.content.ContextWrapper) c).getBaseContext();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Bitmap compositeAndBlur(Bitmap raw, int dw, int dh) {
        int bw = raw.getWidth();
        int bh = raw.getHeight();
        // Composite onto rich deep ocean teal base so transparent wallpaper areas stay lush
        Bitmap comp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(comp);
        cc.drawColor(0xFF061B26);
        cc.drawBitmap(raw, 0f, 0f, null);

        // Count real captured non-base pixels for diagnostic certainty
        int nonBase = 0;
        int[] probe = new int[bw * bh];
        comp.getPixels(probe, 0, bw, 0, 0, bw, bh);
        for (int i = 0; i < probe.length; i += 7) {
            int p = probe[i];
            int dr = Math.abs(((p >> 16) & 0xFF) - 0x06);
            int dg = Math.abs(((p >> 8) & 0xFF) - 0x1B);
            int db = Math.abs((p & 0xFF) - 0x26);
            if (dr + dg + db > 18) nonBase++;
        }

        // Sweet-spot optical frosted acrylic blur (radius 6, 2 passes at 1/4 res => ~24px bokeh!)
        fastBoxBlur(comp, 6, 2);

        XposedBridge.log("feka-fx blur: " + bw + "x" + bh + " from " + dw + "x" + dh + " nonBase=" + nonBase);
        return comp;
    }

    /** Capture 1/4-scale workspace+hotseat snapshot and blur ONLY for inside the opened Folder */
    private static void captureBlurredBackdrop(final View ref) {
        try {
            final View dragLayer = getDragLayerSafe(ref);
            if (dragLayer == null || dragLayer.getWidth() <= 0 || dragLayer.getHeight() <= 0) {
                XposedBridge.log("feka-fx blur: dragLayer null or empty");
                return;
            }

            final int dw = dragLayer.getWidth();
            final int dh = dragLayer.getHeight();
            final int bw = Math.max(32, Math.round(dw * BACKDROP_SCALE));
            final int bh = Math.max(32, Math.round(dh * BACKDROP_SCALE));

            // 1. Instant synchronous software draw (properly accounting for scrollX/scrollY!)
            //    Draws current Workspace icons + Hotseat icons directly into 1/4-res bitmap.
            try {
                Bitmap sw = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(sw);
                c.scale(BACKDROP_SCALE, BACKDROP_SCALE);

                View ws = findInDragLayer(ref, "workspace");
                if (ws != null && ws.getVisibility() == View.VISIBLE) {
                    int save = c.save();
                    c.translate(ws.getLeft() + ws.getTranslationX() - ws.getScrollX(),
                            ws.getTop() + ws.getTranslationY() - ws.getScrollY());
                    ws.draw(c);
                    c.restoreToCount(save);
                }
                View hs = findInDragLayer(ref, "hotseat");
                if (hs != null && hs.getVisibility() == View.VISIBLE) {
                    int save = c.save();
                    c.translate(hs.getLeft() + hs.getTranslationX() - hs.getScrollX(),
                            hs.getTop() + hs.getTranslationY() - hs.getScrollY());
                    hs.draw(c);
                    c.restoreToCount(save);
                }
                sBlurredBackdrop = compositeAndBlur(sw, dw, dh);
                sBackdropW = dw;
                sBackdropH = dh;
            } catch (Throwable t) {
                XposedBridge.log("feka-fx blur sw err: " + t.getMessage());
            }

            // 2. GPU PixelCopy upgrade (captures hardware-accelerated icons, widgets, shadows,
            //    AND live/system wallpaper pixels directly from the Surface!)
            if (Build.VERSION.SDK_INT >= 26) {
                Window win = getWindowSafe(ref);
                if (win != null) {
                    final Bitmap gpu = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                    PixelCopy.request(win, new Rect(0, 0, dw, dh), gpu,
                            new PixelCopy.OnPixelCopyFinishedListener() {
                                @Override
                                public void onPixelCopyFinished(int copyResult) {
                                    if (copyResult == PixelCopy.SUCCESS) {
                                        try {
                                            sBlurredBackdrop = compositeAndBlur(gpu, dw, dh);
                                            sBackdropW = dw;
                                            sBackdropH = dh;
                                            ref.invalidate();
                                        } catch (Throwable ignored) {}
                                    } else {
                                        XposedBridge.log("feka-fx blur pixelcopy code=" + copyResult);
                                    }
                                }
                            }, new Handler(Looper.getMainLooper()));
                }
            }
        } catch (Throwable t) {
            XposedBridge.log("feka-fx blur err: " + t.getMessage());
        }
    }

    private static void fastBoxBlur(Bitmap bmp, int radius, int passes) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 2 || h <= 2 || radius < 1) return;
        int[] src = new int[w * h];
        int[] tmp = new int[w * h];
        bmp.getPixels(src, 0, w, 0, 0, w, h);

        int div = radius * 2 + 1;
        for (int p = 0; p < passes; p++) {
            // Horizontal pass
            for (int y = 0; y < h; y++) {
                int rowOff = y * w;
                int rSum = 0, gSum = 0, bSum = 0;
                for (int i = -radius; i <= radius; i++) {
                    int px = src[rowOff + clamp(i, 0, w - 1)];
                    rSum += (px >> 16) & 0xFF;
                    gSum += (px >> 8) & 0xFF;
                    bSum += px & 0xFF;
                }
                for (int x = 0; x < w; x++) {
                    tmp[rowOff + x] = 0xFF000000
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                    int pOut = src[rowOff + clamp(x - radius, 0, w - 1)];
                    int pIn = src[rowOff + clamp(x + radius + 1, 0, w - 1)];
                    rSum += ((pIn >> 16) & 0xFF) - ((pOut >> 16) & 0xFF);
                    gSum += ((pIn >> 8) & 0xFF) - ((pOut >> 8) & 0xFF);
                    bSum += (pIn & 0xFF) - (pOut & 0xFF);
                }
            }
            // Vertical pass
            for (int x = 0; x < w; x++) {
                int rSum = 0, gSum = 0, bSum = 0;
                for (int i = -radius; i <= radius; i++) {
                    int px = tmp[clamp(i, 0, h - 1) * w + x];
                    rSum += (px >> 16) & 0xFF;
                    gSum += (px >> 8) & 0xFF;
                    bSum += px & 0xFF;
                }
                for (int y = 0; y < h; y++) {
                    src[y * w + x] = 0xFF000000
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                    int pOut = tmp[clamp(y - radius, 0, h - 1) * w + x];
                    int pIn = tmp[clamp(y + radius + 1, 0, h - 1) * w + x];
                    rSum += ((pIn >> 16) & 0xFF) - ((pOut >> 16) & 0xFF);
                    gSum += ((pIn >> 8) & 0xFF) - ((pOut >> 8) & 0xFF);
                    bSum += (pIn & 0xFF) - (pOut & 0xFF);
                }
            }
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h);
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    /**
     * Draw Rustify + frosted Liquid Glass pill surface strictly inside the Folder panel,
     * with real blurred desktop/icons visible ONLY through the glass!
     */
    private static void drawFolderLiquidGlass(View folder, Canvas canvas, Path clipPath) {
        int w = folder.getWidth();
        int h = folder.getHeight();
        if (w <= 0 || h <= 0) return;

        float rimPx = dp(folder, 1.3f);
        float inset = rimPx * 0.5f;
        float radius = Math.min(dp(folder, 30f), Math.min(w, h) * 0.45f);
        boolean hasClip = (clipPath != null && !clipPath.isEmpty());

        GLASS_RECT.set(inset, inset, w - inset, h - inset);

        int save = canvas.save();
        if (hasClip) {
            canvas.clipPath(clipPath);
        } else {
            GLASS_PATH.reset();
            GLASS_PATH.addRoundRect(GLASS_RECT, radius, radius, Path.Direction.CW);
            canvas.clipPath(GLASS_PATH);
        }

        // 1. Opaque-backed optical frosted blur strictly inside this folder panel
        //    (blocks sharp unblurred icons from bleeding through the glass!)
        Bitmap bd = sBlurredBackdrop;
        if (bd != null && !bd.isRecycled() && sBackdropW > 0 && sBackdropH > 0) {
            int fl = folder.getLeft();
            int ft = folder.getTop();
            int sx0 = clamp(Math.round(fl * BACKDROP_SCALE), 0, bd.getWidth() - 1);
            int sy0 = clamp(Math.round(ft * BACKDROP_SCALE), 0, bd.getHeight() - 1);
            int sx1 = clamp(Math.round((fl + w) * BACKDROP_SCALE), sx0 + 1, bd.getWidth());
            int sy1 = clamp(Math.round((ft + h) * BACKDROP_SCALE), sy0 + 1, bd.getHeight());
            SRC_RECT.set(sx0, sy0, sx1, sy1);
            DST_RECT.set(0f, 0f, w, h);
            GLASS_IMG.setAlpha(255);
            canvas.drawBitmap(bd, SRC_RECT, DST_RECT, GLASS_IMG);
        } else {
            canvas.drawColor(0xFF061A24);
        }

        // 2. Light translucent Rustify deep-teal frost tint (~27-35% opacity so blurred
        //    icons & colorful bokeh shine clearly and unmistakably through the glass!)
        GLASS_FILL.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                0x461E3E4E, 0x5A061A24, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, GLASS_FILL);

        // 3. Cloudy inner white frost glow along top & bottom edges (matches < | > pill ref!)
        GLASS_FROST.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                new int[]{0x30FFFFFF, 0x05FFFFFF, 0x04FFFFFF, 0x26E2F1F5},
                new float[]{0f, 0.24f, 0.74f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, GLASS_FROST);

        // 4. Soft radial specular frost blooms (top-left + bottom-center)
        float rad = Math.max(w, h) * 0.62f;
        GLASS_FROST.setShader(new RadialGradient(
                w * 0.5f, h * 0.98f, rad,
                new int[]{0x28DCECF2, 0x00DCECF2},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, GLASS_FROST);

        GLASS_FROST.setShader(new RadialGradient(
                w * 0.14f, h * 0.08f, rad * 0.72f,
                new int[]{0x20FFFFFF, 0x00FFFFFF},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, GLASS_FROST);

        canvas.restoreToCount(save);

        // 5. Delicate translucent white specular rim hugging the glass edge (morphs cleanly!)
        GLASS_RIM.setStrokeWidth(hasClip ? rimPx * 1.4f : rimPx);
        GLASS_RIM.setShader(new LinearGradient(
                GLASS_RECT.left, GLASS_RECT.top, GLASS_RECT.right, GLASS_RECT.bottom,
                new int[]{0x7AFFFFFF, 0x24FFFFFF, 0x1CFFFFFF, 0x62E2F1F5},
                new float[]{0f, 0.34f, 0.68f, 1f},
                Shader.TileMode.CLAMP));
        if (hasClip) {
            canvas.drawPath(clipPath, GLASS_RIM);
        } else {
            canvas.drawRoundRect(GLASS_RECT, radius, radius, GLASS_RIM);
        }
    }

    /**
     * Custom frosted Liquid Glass drawable for Hotseat dock pill (already verified 10/10!).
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

            fillPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.left, rect.bottom,
                    topColor, botColor, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, fillPaint);

            frostPaint.setShader(new LinearGradient(
                    rect.left, rect.top, rect.left, rect.bottom,
                    new int[]{0x2EFFFFFF, 0x06FFFFFF, 0x04FFFFFF, 0x26E2F1F5},
                    new float[]{0f, 0.28f, 0.72f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, frostPaint);

            float cx = rect.centerX();
            float rad = Math.max(rect.width(), rect.height()) * 0.62f;
            frostPaint.setShader(new RadialGradient(
                    cx, rect.bottom, rad,
                    new int[]{0x24DCECF2, 0x00DCECF2},
                    new float[]{0f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, frostPaint);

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

                                PREVIEW_BASE.setShader(new LinearGradient(
                                        cx, cy - r, cx, cy + r,
                                        0x99263946, 0xAA0C1E28, Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r, PREVIEW_BASE);

                                PREVIEW_GLOW.setShader(new RadialGradient(
                                        cx, cy + r * 0.62f, r * 0.95f,
                                        new int[]{0x38E6F2F6, 0x00E6F2F6},
                                        new float[]{0f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawCircle(cx, cy, r, PREVIEW_GLOW);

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

    private void hookFolderGlassAndMorph(ClassLoader cl) {
        // 1. Draw real frosted glass + folder-only blur directly inside Folder.dispatchDraw()
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl,
                    "dispatchDraw", Canvas.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View folder = (View) param.thisObject;
                                Canvas canvas = (Canvas) param.args[0];
                                if (folder == null || canvas == null) return;

                                // Always keep Trebuchet's opaque mBackground completely invisible!
                                Object bgObj = XposedHelpers.getObjectField(folder, "mBackground");
                                if (bgObj instanceof GradientDrawable) {
                                    GradientDrawable gd = (GradientDrawable) bgObj;
                                    gd.setColor(0x00000000);
                                    gd.setStroke(0, 0x00000000);
                                }

                                Path clipPath = null;
                                Object cpObj = XposedHelpers.getObjectField(folder, "mClipPath");
                                if (cpObj instanceof Path) {
                                    clipPath = (Path) cpObj;
                                }

                                drawFolderLiquidGlass(folder, canvas, clipPath);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.dispatchDraw (" + t.getMessage() + ")");
        }

        // 2. Center Folder cleanly in centerAboutIcon() BEFORE FolderAnimationManager builds
        //    its open/close AnimatorSet — so BOTH open & close morph smoothly to/from the exact
        //    FolderIcon bubble with ZERO fighting animations and ZERO jump/snap!
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "centerAboutIcon",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                View folder = (View) param.thisObject;
                                if (folder == null) return;
                                ViewGroup.LayoutParams lp = folder.getLayoutParams();
                                if (lp == null) return;

                                int fw = lp.width;
                                int fh = lp.height;
                                View dl = getDragLayerSafe(folder);
                                int pw = (dl != null && dl.getWidth() > 0)
                                        ? dl.getWidth()
                                        : folder.getResources().getDisplayMetrics().widthPixels;
                                int ph = (dl != null && dl.getHeight() > 0)
                                        ? dl.getHeight()
                                        : folder.getResources().getDisplayMetrics().heightPixels;

                                if (fw > 0 && fh > 0 && pw > 0 && ph > 0) {
                                    int wantX = Math.max(0, (pw - fw) / 2);
                                    int minTop = (int) dp(folder, 64f);
                                    int maxTop = Math.max(minTop, ph - fh - (int) dp(folder, 132f));
                                    int wantY = clamp(Math.round((ph - fh) * 0.45f), minTop, maxTop);
                                    setIntFieldSafe(lp, "x", wantX);
                                    setIntFieldSafe(lp, "y", wantY);
                                    folder.setLayoutParams(lp);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.centerAboutIcon (" + t.getMessage() + ")");
        }

        // 3. Capture folder-only blurred backdrop BEFORE Folder is added to DragLayer
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "animateOpen",
                    java.util.List.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View folder = (View) param.thisObject;
                                if (folder == null) return;
                                resetBackgroundViews(folder);
                                captureBlurredBackdrop(folder);
                            } catch (Throwable ignored) {}
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                final View folder = (View) param.thisObject;
                                if (folder == null) return;
                                folder.setRotation(0f);
                                folder.invalidate();
                                if (folder instanceof ViewGroup) {
                                    // Gentle staggered icon arrival inside the frosted glass card
                                    cascadeChildren((ViewGroup) folder, 0, 0, folder);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.animateOpen(List,int) (" + t.getMessage() + ")");
        }

        // 4. Clean teardown on closeComplete (keep close morph 100% pure & snap-free!)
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
                                if (folder instanceof ViewGroup) {
                                    resetChildren((ViewGroup) folder, 0);
                                }
                                resetBackgroundViews(folder);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}
    }

    /** Neutralize mBgColorAnimator grey fill & tune silky 120Hz open/close curves */
    private void hookFolderAnimationManager(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.FolderAnimationManager", cl,
                    "getAnimator", GradientDrawable.class, String.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                GradientDrawable bg = (GradientDrawable) param.args[0];
                                String prop = (String) param.args[1];
                                if (bg != null) {
                                    bg.setColor(0x00000000);
                                    bg.setStroke(0, 0x00000000);
                                    param.setResult(ObjectAnimator.ofInt(bg, prop != null ? prop : "alpha", 0, 0));
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip FolderAnimationManager.getAnimator (" + t.getMessage() + ")");
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.FolderAnimationManager", cl,
                    "createAnimatorSet", boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object fam = param.thisObject;
                                if (fam == null) return;
                                setObjFieldSafe(fam, "mFolderOpenInterpolator", FOLDER_OPEN_INTERP);
                                setObjFieldSafe(fam, "mFolderCloseInterpolator", FOLDER_CLOSE_INTERP);
                            } catch (Throwable ignored) {}
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                boolean isOpening = (Boolean) param.args[0];
                                Object res = param.getResult();
                                if (res instanceof android.animation.AnimatorSet) {
                                    android.animation.AnimatorSet set = (android.animation.AnimatorSet) res;
                                    for (android.animation.Animator child : set.getChildAnimations()) {
                                        if (child == null || child.getDuration() <= 0) continue;
                                        if (isOpening) {
                                            // Luxurious silky 120Hz open (no rushed snap!)
                                            long scaled = Math.max(360L, Math.min(440L, Math.round(child.getDuration() * 2.3f)));
                                            child.setDuration(scaled);
                                        } else {
                                            // Smooth buttery glide back into the exact bubble
                                            long scaled = Math.max(280L, Math.min(400L, Math.round(child.getDuration() * 1.8f)));
                                            child.setDuration(scaled);
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip FolderAnimationManager.createAnimatorSet (" + t.getMessage() + ")");
        }
    }

    private static int cascadeChildren(ViewGroup vg, int depth, int idx, View ref) {
        if (depth > 4) return idx;
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = vg.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child.getClass().getSimpleName().contains("BubbleTextView")) {
                float offsetY = dp(ref, 10f);
                child.animate().cancel();
                child.setAlpha(0.15f);
                child.setTranslationY(offsetY);
                child.setScaleX(0.88f);
                child.setScaleY(0.88f);
                child.setRotation(0f);
                child.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setStartDelay(Math.min(200, idx * 24L))
                        .setDuration(340)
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

    private static void resetChildren(ViewGroup vg, int depth) {
        if (depth > 4) return;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child == null) continue;
            if (child.getClass().getSimpleName().contains("BubbleTextView")) {
                child.animate().cancel();
                child.setAlpha(1f);
                child.setTranslationY(0f);
                child.setScaleX(1f);
                child.setScaleY(1f);
                child.setRotation(0f);
            } else if (child instanceof ViewGroup) {
                resetChildren((ViewGroup) child, depth + 1);
            }
        }
    }

    /** Completely eliminate App Drawer all_apps_blur & misplaced dock-icon glow halos */
    private void hookAllAppsNoBlurGlow(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "isBackgroundBlurEnabled",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "getBottomSheetBackgroundColor",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(DRAWER_BG_COLOR);
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "getBackgroundColor",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(DRAWER_BG_COLOR);
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "getHeaderColor", float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object res = param.getResult();
                                if (res instanceof Integer) {
                                    int a = Color.alpha((Integer) res);
                                    if (a > 0) {
                                        param.setResult((a << 24) | DRAWER_BG_RGB);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "onFinishInflate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object v = param.thisObject;
                                if (v == null) return;
                                setIntFieldSafe(v, "mBottomSheetBackgroundColorBlurFallback", DRAWER_BG_COLOR);
                                setIntFieldSafe(v, "mBottomSheetBackgroundColorOverBlur", DRAWER_BG_COLOR);
                                setIntFieldSafe(v, "mBottomSheetBackgroundColorLegacy", DRAWER_BG_COLOR);
                                setIntFieldSafe(v, "mScrimColor", DRAWER_BG_COLOR);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "onVisibilityChanged", View.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                View v = (View) param.thisObject;
                                if (v != null) clearRenderEffects(v);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

        // Tint non-transparent ScrimView states to clean Rustify ocean teal so zero bright icons bleed
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.views.ScrimView", cl,
                    "setBackgroundColor", int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int col = (Integer) param.args[0];
                                int a = Color.alpha(col);
                                if (a >= 12) {
                                    // Smoothly reach near-opaque ocean teal as drawer pulls up
                                    int newA = a > 120 ? Math.min(255, Math.max(a, 248)) : Math.min(255, Math.round(a * 1.15f));
                                    param.args[0] = (newA << 24) | DRAWER_BG_RGB;
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}
    }

    /** Ensure ZERO global window/workspace blur outside the opened Folder glass */
    private void hookDepthNoGlobalBlur(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.quickstep.util.BaseDepthController", cl,
                    "blurWorkspaceDepthTargets",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.quickstep.util.BaseDepthController", cl,
                    "isCrossWindowBlursEnabled",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });
        } catch (Throwable ignored) {}
    }

    /** Clean transparent floating dock (no glass box), lifted comfortably above the gesture bar */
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
                                if (hotseat.getBackground() != null) {
                                    hotseat.setBackground(null);
                                }
                                // IMPORTANT: preserve native bottom inset padding (71px / 26dp) so icons
                                // don't drop down toward the gesture bar, then lift cleanly by HOTSEAT_LIFT_DP!
                                hotseat.setElevation(0f);
                                if (Build.VERSION.SDK_INT >= 31) {
                                    hotseat.setRenderEffect(null);
                                }
                                hotseat.setTranslationY(-dp(hotseat, HOTSEAT_LIFT_DP));
                                ViewGroup.LayoutParams lp = hotseat.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                                    int wantH = (int) dp(hotseat, 10f);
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
