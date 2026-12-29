package com.feka.launcher.fx;

import android.animation.ObjectAnimator;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    private static final int DRAWER_BG_COLOR = 0xFF05161F; // 100% opaque Rustify teal (zero GPU overdraw!)
    private static final int DRAWER_BG_RGB = 0x05161F;

    private static final DecelerateInterpolator PRESS_INTERP = new DecelerateInterpolator(1.6f);
    private static final OvershootInterpolator SPRING_INTERP = new OvershootInterpolator(2.3f);
    private static final OvershootInterpolator ITEM_INTERP = new OvershootInterpolator(1.6f);
    private static final Interpolator FOLDER_OPEN_INTERP = new PathInterpolator(0.16f, 1.0f, 0.28f, 1.0f);
    private static final Interpolator FOLDER_CLOSE_INTERP = new PathInterpolator(0.32f, 0.0f, 0.16f, 1.0f);
    private static final float HOTSEAT_LIFT_DP = 36f; // native bottomMargin => never squashes icons or gets reset!

    private static final ExecutorService BLUR_EXEC = Executors.newSingleThreadExecutor();
    private static int[] sBlurSrcBuf = null;
    private static int[] sBlurTmpBuf = null;

    // Cached Folder glass shaders (zero allocations per 120Hz frame!)
    private static int sCachedGlassW = -1;
    private static int sCachedGlassH = -1;
    private static Shader sGlassFillShader = null;
    private static Shader sGlassFrostLinShader = null;
    private static Shader sGlassFrostBotShader = null;
    private static Shader sGlassFrostTopShader = null;
    private static Shader sGlassRimShader = null;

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
    private static Bitmap sDrawerBackdrop = null;
    private static volatile boolean sDrawerCapturing = false;
    private static int sDrawerScrimAlpha = 0;
    private static final Paint DRAWER_IMG_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final Paint DRAWER_TINT_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint DRAWER_SHEEN_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint GLASS_INNER_RIM = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF GLASS_INNER_RECT = new RectF();
    private static final RectF SF_INNER_RECT = new RectF();
    private static Shader sDrawerTintShader = null;
    private static Shader sDrawerSheenShader = null;
    private static Shader sGlassInnerRimShader = null;
    private static int sCachedDrawerH = -1;
    private static int sCachedDrawerW = -1;
    private static final float BACKDROP_SCALE = 0.25f; // 1/4 scale => ~270x600 px (Balanced Crystal!)

    private static long lastScrollMs = 0L;
    private static int lastScrollX = 0;
    // Dynamic Soft Light Glass sheen shift driven solely by Workspace scroll (0% idle battery drain!)
    private static volatile float sScrollShift = 0f;

    // HyperOS 4 Super Folder (2x2) cached icon & drawing state
    private static final Map<String, Drawable> sSfIconCache = new HashMap<String, Drawable>();
    private static final Paint SF_FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SF_FROST = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SF_RIM = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SF_CLUSTER_BG = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF SF_RECT = new RectF();
    private static final Path SF_CLIP = new Path();
    private static float sSfDownX = 0f;
    private static float sSfDownY = 0f;
    private static long sSfDownMs = 0L;
    private static boolean sSfMoved = false;

    static {
        PREVIEW_BASE.setStyle(Paint.Style.FILL);
        PREVIEW_GLOW.setStyle(Paint.Style.FILL);
        PREVIEW_RIM.setStyle(Paint.Style.STROKE);
        GLASS_RIM.setStyle(Paint.Style.STROKE);
        GLASS_INNER_RIM.setStyle(Paint.Style.STROKE);
        SF_RIM.setStyle(Paint.Style.STROKE);
        SF_CLUSTER_BG.setStyle(Paint.Style.FILL);
        SF_CLUSTER_BG.setColor(0x2AE2F1F5);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        hookTouchJiggle("com.android.launcher3.BubbleTextView", lpparam.classLoader);
        hookTouchJiggle("com.android.launcher3.folder.FolderIcon", lpparam.classLoader);
        hookSuperFolders2x2(lpparam.classLoader);
        hookGrid4x6Hotseat5(lpparam.classLoader);
        hookSquareWorkspaceCells(lpparam.classLoader);
        hookPreviewBackgroundGlass(lpparam.classLoader);
        hookFolderGlassAndMorph(lpparam.classLoader);
        hookFolderAnimationManager(lpparam.classLoader);
        hookHotseatLiquidGlass(lpparam.classLoader);
        hookWorkspaceScroll(lpparam.classLoader);
        hookAllAppsNoBlurGlow(lpparam.classLoader);
        hookDepthNoGlobalBlur(lpparam.classLoader);

        XposedBridge.log("feka-launcher-fx v1.9.2: Unified Silky 120Hz Folder Close + Liquid Specular active");
    }

    private static boolean shouldBeSuperFolder(Object folderIcon) {
        try {
            Object info = XposedHelpers.getObjectField(folderIcon, "mInfo");
            if (info == null) return false;
            int id = getIntFieldSafe(info, "id", -1);
            if (id == 100 || id == 103) return true; // Social & Dev & Root hero Super Folders
            int sx = getIntFieldSafe(info, "spanX", 1);
            int sy = getIntFieldSafe(info, "spanY", 1);
            return sx >= 2 && sy >= 2;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSuperFolderIcon(Object folderIcon) {
        try {
            Object info = XposedHelpers.getObjectField(folderIcon, "mInfo");
            if (info == null) return false;
            int sx = getIntFieldSafe(info, "spanX", 1);
            int sy = getIntFieldSafe(info, "spanY", 1);
            return sx >= 2 && sy >= 2;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static List<?> getFolderItems(Object folderIcon) {
        try {
            Object info = XposedHelpers.getObjectField(folderIcon, "mInfo");
            if (info == null) return null;
            Object contents = XposedHelpers.getObjectField(info, "contents");
            if (contents instanceof List) return (List<?>) contents;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Intent getItemIntent(Object item) {
        if (item == null) return null;
        try {
            Method m = item.getClass().getMethod("getIntent");
            Object res = m.invoke(item);
            if (res instanceof Intent) return (Intent) res;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Drawable getCachedItemIcon(Context ctx, Object item) {
        if (ctx == null || item == null) return null;
        try {
            Intent intent = getItemIntent(item);
            ComponentName cn = intent != null ? intent.getComponent() : null;
            if (cn == null) {
                try {
                    Method m = item.getClass().getMethod("getTargetComponent");
                    Object r = m.invoke(item);
                    if (r instanceof ComponentName) cn = (ComponentName) r;
                } catch (Throwable ignored) {}
            }
            String key = cn != null ? cn.flattenToShortString() : null;
            if (key == null) return null;
            Drawable cached = sSfIconCache.get(key);
            if (cached != null) return cached;

            PackageManager pm = ctx.getPackageManager();
            Drawable d = pm.getActivityIcon(cn);
            if (d != null) {
                sSfIconCache.put(key, d);
                return d;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void drawCircularIcon(Canvas canvas, Drawable icon, float cx, float cy, float radius) {
        if (icon == null) return;
        int save = canvas.save();
        SF_CLIP.reset();
        SF_CLIP.addCircle(cx, cy, radius, Path.Direction.CW);
        canvas.clipPath(SF_CLIP);
        int l = Math.round(cx - radius);
        int t = Math.round(cy - radius);
        int r = Math.round(cx + radius);
        int b = Math.round(cy + radius);
        icon.setBounds(l, t, r, b);
        icon.draw(canvas);
        canvas.restoreToCount(save);
    }

    /**
     * HyperOS 4 Super Folder (2x2):
     *   - Rustify Deep Sea Soft Light Glass card matching widget padding (5dp)
     *   - Dynamic specular sheen subtly shifts with Workspace horizontal scroll (0% idle drain)
     *   - 3 BIG direct-launch circular icons (top-left, top-right, bottom-left)
     *   - 1 translucent mini-cluster pill (bottom-right) with up to 4 tiny previews (tap opens folder!)
     */
    private void hookSuperFolders2x2(ClassLoader cl) {
        // 0. Override Trebuchet's LoaderTask 1x1 clamp by promoting hero folders in CellLayout.addViewToCellLayout!
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.CellLayout", cl,
                    "addViewToCellLayout",
                    View.class, int.class, int.class,
                    "com.android.launcher3.celllayout.CellLayoutLayoutParams",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View child = (View) param.args[0];
                                Object lp = param.args[3];
                                if (child == null || lp == null) return;
                                if (!child.getClass().getSimpleName().equals("FolderIcon")) return;
                                if (!shouldBeSuperFolder(child)) return;

                                Object info = XposedHelpers.getObjectField(child, "mInfo");
                                if (info != null) {
                                    setIntFieldSafe(info, "spanX", 2);
                                    setIntFieldSafe(info, "spanY", 2);
                                }
                                setIntFieldSafe(lp, "cellHSpan", 2);
                                setIntFieldSafe(lp, "cellVSpan", 2);
                                XposedBridge.log("feka-fx superfolder: promoted FolderIcon to 2x2!");
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip addViewToCellLayout (" + t.getMessage() + ")");
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.FolderIcon", cl,
                    "dispatchDraw", Canvas.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View fi = (View) param.thisObject;
                                Canvas canvas = (Canvas) param.args[0];
                                if (fi == null || canvas == null) return;
                                if (!isSuperFolderIcon(fi)) return;

                                int w = fi.getWidth();
                                int h = fi.getHeight();
                                if (w <= 0 || h <= 0) return;

                                float pad = dp(fi, 5f); // exact match with widget_canvas.xml 5dp padding!
                                float rimPx = dp(fi, 1.3f);
                                float rad = Math.min(dp(fi, 30f), Math.min(w, h) * 0.22f);
                                SF_RECT.set(pad, pad, w - pad, h - pad);

                                // 1. Liquid Specular low-tint glass body (iOS 26 / HyperOS 4)
                                SF_RECT.set(pad, pad, w - pad, h - pad);
                                SF_FILL.setShader(new LinearGradient(
                                        SF_RECT.left, SF_RECT.top, SF_RECT.right, SF_RECT.bottom,
                                        new int[]{0x5C193342, 0x6E071822, 0x7A05121B},
                                        new float[]{0f, 0.52f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawRoundRect(SF_RECT, rad, rad, SF_FILL);

                                // 2. Diagonal top-left specular crescent (dynamic scroll sheen, 0% idle drain!)
                                float shiftX = SF_RECT.width() * (0.14f + 0.28f * sScrollShift);
                                float bloomR = Math.max(SF_RECT.width(), SF_RECT.height()) * 0.78f;
                                SF_FROST.setShader(new RadialGradient(
                                        SF_RECT.left + shiftX, SF_RECT.top + SF_RECT.height() * 0.06f,
                                        bloomR,
                                        new int[]{0x42FFFFFF, 0x0CFFFFFF, 0x00FFFFFF},
                                        new float[]{0f, 0.42f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawRoundRect(SF_RECT, rad, rad, SF_FROST);

                                // 3. Soft bottom-right bounce bloom
                                SF_FROST.setShader(new RadialGradient(
                                        SF_RECT.right - SF_RECT.width() * 0.14f,
                                        SF_RECT.bottom - SF_RECT.height() * 0.06f,
                                        bloomR * 0.72f,
                                        new int[]{0x32DCECF2, 0x00DCECF2},
                                        new float[]{0f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawRoundRect(SF_RECT, rad, rad, SF_FROST);

                                // 4. Double Fresnel specular rim (inner soft refraction bevel + crisp outer edge)
                                float rimShift = SF_RECT.width() * 0.20f * sScrollShift;
                                float innerIn = pad + dp(fi, 1.8f);
                                SF_INNER_RECT.set(innerIn, innerIn, w - innerIn, h - innerIn);
                                SF_RIM.setStrokeWidth(dp(fi, 0.9f));
                                SF_RIM.setShader(new LinearGradient(
                                        SF_INNER_RECT.left + rimShift, SF_INNER_RECT.top,
                                        SF_INNER_RECT.right + rimShift, SF_INNER_RECT.bottom,
                                        new int[]{0x42FFFFFF, 0x08FFFFFF, 0x06FFFFFF, 0x32DCF2FA},
                                        new float[]{0f, 0.36f, 0.68f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawRoundRect(SF_INNER_RECT, Math.max(4f, rad - dp(fi, 1.8f)), Math.max(4f, rad - dp(fi, 1.8f)), SF_RIM);

                                SF_RIM.setStrokeWidth(rimPx);
                                SF_RIM.setShader(new LinearGradient(
                                        SF_RECT.left + rimShift, SF_RECT.top,
                                        SF_RECT.right + rimShift, SF_RECT.bottom,
                                        new int[]{0xCEFFFFFF, 0x26FFFFFF, 0x1CFFFFFF, 0xA4EAF8FF},
                                        new float[]{0f, 0.32f, 0.68f, 1f},
                                        Shader.TileMode.CLAMP));
                                canvas.drawRoundRect(SF_RECT, rad, rad, SF_RIM);

                                // 5. HyperOS 4 inner 2x2 grid: 3 big direct-launch icons + smart-centered mini-cluster
                                List<?> items = getFolderItems(fi);
                                if (items != null && !items.isEmpty()) {
                                    float innerPad = dp(fi, 16f);
                                    float innerW = SF_RECT.width() - innerPad * 2f;
                                    float innerH = SF_RECT.height() - innerPad * 2f;
                                    float cellW = innerW * 0.5f;
                                    float cellH = innerH * 0.5f;
                                    float bigR = Math.min(cellW, cellH) * 0.40f;
                                    Context ctx = fi.getContext();

                                    for (int slot = 0; slot < 3 && slot < items.size(); slot++) {
                                        int col = slot % 2;
                                        int row = slot / 2;
                                        float cx = SF_RECT.left + innerPad + (col + 0.5f) * cellW;
                                        float cy = SF_RECT.top + innerPad + (row + 0.5f) * cellH;
                                        Drawable icon = getCachedItemIcon(ctx, items.get(slot));
                                        drawCircularIcon(canvas, icon, cx, cy, bigR);
                                    }

                                    // Slot 3 (bottom-right): frosted mini-cluster pill with smart vertical centering!
                                    float clCx = SF_RECT.left + innerPad + 1.5f * cellW;
                                    float clCy = SF_RECT.top + innerPad + 1.5f * cellH;
                                    canvas.drawCircle(clCx, clCy, bigR, SF_CLUSTER_BG);

                                    int miniCount = Math.min(4, Math.max(0, items.size() - 3));
                                    if (miniCount > 0) {
                                        float miniR = bigR * 0.34f;
                                        float off = bigR * 0.42f;
                                        if (miniCount == 1) {
                                            drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(3)), clCx, clCy, miniR * 1.15f);
                                        } else if (miniCount == 2) {
                                            // Centered side-by-side (fixes awkward top-pinned 2-icon bug!)
                                            drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(3)), clCx - off, clCy, miniR);
                                            drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(4)), clCx + off, clCy, miniR);
                                        } else if (miniCount == 3) {
                                            drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(3)), clCx - off, clCy - off * 0.85f, miniR);
                                            drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(4)), clCx + off, clCy - off * 0.85f, miniR);
                                            drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(5)), clCx, clCy + off * 0.85f, miniR);
                                        } else {
                                            for (int mi = 0; mi < 4; mi++) {
                                                float mx = clCx + ((mi % 2 == 0) ? -off : off);
                                                float my = clCy + ((mi < 2) ? -off : off);
                                                drawCircularIcon(canvas, getCachedItemIcon(ctx, items.get(3 + mi)), mx, my, miniR);
                                            }
                                        }
                                    }
                                }

                                // Skip Trebuchet's default tiny circle + overlapping title
                                param.setResult(null);
                            } catch (Throwable t) {
                                XposedBridge.log("feka-fx superfolder draw err: " + t.getMessage());
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip SuperFolder dispatchDraw (" + t.getMessage() + ")");
        }

        // Direct-launch tap on the 3 hero icons; mini-cluster (slot 3) opens full frosted folder!
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.FolderIcon", cl,
                    "onTouchEvent", MotionEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View fi = (View) param.thisObject;
                                MotionEvent ev = (MotionEvent) param.args[0];
                                if (fi == null || ev == null || !isSuperFolderIcon(fi)) return;

                                int act = ev.getActionMasked();
                                if (act == MotionEvent.ACTION_DOWN) {
                                    sSfDownX = ev.getX();
                                    sSfDownY = ev.getY();
                                    sSfDownMs = System.currentTimeMillis();
                                    sSfMoved = false;
                                } else if (act == MotionEvent.ACTION_MOVE) {
                                    float dist = Math.abs(ev.getX() - sSfDownX) + Math.abs(ev.getY() - sSfDownY);
                                    if (dist > dp(fi, 14f)) sSfMoved = true;
                                } else if (act == MotionEvent.ACTION_UP) {
                                    long held = System.currentTimeMillis() - sSfDownMs;
                                    if (!sSfMoved && held < 420L) {
                                        float midX = fi.getWidth() * 0.5f;
                                        float midY = fi.getHeight() * 0.5f;
                                        int col = ev.getX() >= midX ? 1 : 0;
                                        int row = ev.getY() >= midY ? 1 : 0;
                                        int slot = row * 2 + col;
                                        if (slot < 3) {
                                            List<?> items = getFolderItems(fi);
                                            if (items != null && slot < items.size()) {
                                                Intent launch = getItemIntent(items.get(slot));
                                                if (launch != null) {
                                                    Intent copy = new Intent(launch);
                                                    copy.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                                                    fi.getContext().startActivity(copy);
                                                    fi.animate().cancel();
                                                    fi.animate().scaleX(1f).scaleY(1f).rotation(0f)
                                                            .setDuration(260).setInterpolator(SPRING_INTERP).start();
                                                    param.setResult(Boolean.TRUE);
                                                }
                                            }
                                        }
                                        // slot == 3 falls through to normal FolderIcon click => opens frosted folder!
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip SuperFolder onTouch (" + t.getMessage() + ")");
        }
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
                v.setTranslationY(0f);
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

    private static Bitmap compositeAndBlur(Bitmap raw) {
        int bw = raw.getWidth();
        int bh = raw.getHeight();
        Bitmap comp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(comp);
        cc.drawColor(0xFF061B26);
        cc.drawBitmap(raw, 0f, 0f, null);
        // Balanced Crystal optical frosted acrylic blur (radius 5, 2 passes at 1/4 res)
        fastBoxBlur(comp, 5, 2);
        return comp;
    }

    /** One-shot off-thread GPU PixelCopy capture for App Drawer Dark Liquid Glass (120fps!) */
    private static void captureDrawerBackdrop(final View ref) {
        if (sDrawerCapturing) return;
        try {
            if (Build.VERSION.SDK_INT < 26) return;
            Window win = getWindowSafe(ref);
            if (win == null) return;
            View decor = win.getDecorView();
            final int dw = decor.getWidth() > 0 ? decor.getWidth() : ref.getResources().getDisplayMetrics().widthPixels;
            final int dh = decor.getHeight() > 0 ? decor.getHeight() : ref.getResources().getDisplayMetrics().heightPixels;
            if (dw <= 0 || dh <= 0) return;
            final int bw = Math.max(32, Math.round(dw * BACKDROP_SCALE));
            final int bh = Math.max(32, Math.round(dh * BACKDROP_SCALE));

            sDrawerCapturing = true;
            final Bitmap gpu = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            PixelCopy.request(win, new Rect(0, 0, dw, dh), gpu,
                    new PixelCopy.OnPixelCopyFinishedListener() {
                        @Override
                        public void onPixelCopyFinished(int copyResult) {
                            if (copyResult == PixelCopy.SUCCESS) {
                                BLUR_EXEC.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            sDrawerBackdrop = compositeAndBlur(gpu);
                                            ref.postInvalidate();
                                        } catch (Throwable ignored) {
                                        } finally {
                                            sDrawerCapturing = false;
                                        }
                                    }
                                });
                            } else {
                                sDrawerCapturing = false;
                            }
                        }
                    }, new Handler(Looper.getMainLooper()));
        } catch (Throwable ignored) {
            sDrawerCapturing = false;
        }
    }

    /** Capture 1/4-scale window snapshot via GPU PixelCopy & blur off the UI thread (zero scroll/tap jank!) */
    private static void captureBlurredBackdrop(final View ref) {
        try {
            final View dragLayer = getDragLayerSafe(ref);
            if (dragLayer == null || dragLayer.getWidth() <= 0 || dragLayer.getHeight() <= 0) return;

            final int dw = dragLayer.getWidth();
            final int dh = dragLayer.getHeight();
            final int bw = Math.max(32, Math.round(dw * BACKDROP_SCALE));
            final int bh = Math.max(32, Math.round(dh * BACKDROP_SCALE));

            if (Build.VERSION.SDK_INT >= 26) {
                Window win = getWindowSafe(ref);
                if (win != null) {
                    final Bitmap gpu = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                    PixelCopy.request(win, new Rect(0, 0, dw, dh), gpu,
                            new PixelCopy.OnPixelCopyFinishedListener() {
                                @Override
                                public void onPixelCopyFinished(int copyResult) {
                                    if (copyResult == PixelCopy.SUCCESS) {
                                        BLUR_EXEC.execute(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    Bitmap blurred = compositeAndBlur(gpu);
                                                    sBlurredBackdrop = blurred;
                                                    sBackdropW = dw;
                                                    sBackdropH = dh;
                                                    ref.postInvalidate();
                                                } catch (Throwable ignored) {}
                                            }
                                        });
                                    }
                                }
                            }, new Handler(Looper.getMainLooper()));
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void fastBoxBlur(Bitmap bmp, int radius, int passes) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 2 || h <= 2 || radius < 1) return;
        int n = w * h;
        if (sBlurSrcBuf == null || sBlurSrcBuf.length < n) sBlurSrcBuf = new int[n];
        if (sBlurTmpBuf == null || sBlurTmpBuf.length < n) sBlurTmpBuf = new int[n];
        int[] src = sBlurSrcBuf;
        int[] tmp = sBlurTmpBuf;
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

        // Rebuild cached Liquid Specular shaders ONLY when folder dimensions change (0 allocs per 120Hz frame!)
        if (sCachedGlassW != w || sCachedGlassH != h || sGlassFillShader == null) {
            sCachedGlassW = w;
            sCachedGlassH = h;
            float rad = Math.max(w, h) * 0.78f;
            // Low-tint Liquid Specular glass body (bokeh colors shine vividly behind!)
            sGlassFillShader = new LinearGradient(
                    0f, 0f, w * 0.3f, h,
                    new int[]{0x32193342, 0x3E071822, 0x4605121B},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP);
            sGlassFrostLinShader = new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0x28FFFFFF, 0x03FFFFFF, 0x02FFFFFF, 0x20E2F1F5},
                    new float[]{0f, 0.24f, 0.74f, 1f},
                    Shader.TileMode.CLAMP);
            sGlassFrostBotShader = new RadialGradient(
                    w * 0.86f, h * 0.94f, rad * 0.72f,
                    new int[]{0x34DCECF2, 0x00DCECF2},
                    new float[]{0f, 1f},
                    Shader.TileMode.CLAMP);
            sGlassFrostTopShader = new RadialGradient(
                    w * 0.14f, h * 0.06f, rad * 0.80f,
                    new int[]{0x42FFFFFF, 0x0CFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.42f, 1f},
                    Shader.TileMode.CLAMP);
            sGlassInnerRimShader = new LinearGradient(
                    inset, inset, w - inset, h - inset,
                    new int[]{0x42FFFFFF, 0x08FFFFFF, 0x06FFFFFF, 0x32DCF2FA},
                    new float[]{0f, 0.36f, 0.68f, 1f},
                    Shader.TileMode.CLAMP);
            sGlassRimShader = new LinearGradient(
                    GLASS_RECT.left, GLASS_RECT.top, GLASS_RECT.right, GLASS_RECT.bottom,
                    new int[]{0xCEFFFFFF, 0x26FFFFFF, 0x1CFFFFFF, 0xA4EAF8FF},
                    new float[]{0f, 0.32f, 0.68f, 1f},
                    Shader.TileMode.CLAMP);
        }

        // 2. Low-tint Liquid Specular body
        GLASS_FILL.setShader(sGlassFillShader);
        canvas.drawRect(0f, 0f, w, h, GLASS_FILL);

        // 3. Soft inner white frost sheen along top & bottom edges
        GLASS_FROST.setShader(sGlassFrostLinShader);
        canvas.drawRect(0f, 0f, w, h, GLASS_FROST);

        // 4. Diagonal top-left specular crescent + bottom-right bounce bloom
        GLASS_FROST.setShader(sGlassFrostBotShader);
        canvas.drawRect(0f, 0f, w, h, GLASS_FROST);

        GLASS_FROST.setShader(sGlassFrostTopShader);
        canvas.drawRect(0f, 0f, w, h, GLASS_FROST);

        canvas.restoreToCount(save);

        // 5. Double Fresnel specular rim (soft inner refraction bevel + sharp crisp outer edge)
        if (!hasClip) {
            float innerIn = inset + dp(folder, 1.8f);
            GLASS_INNER_RECT.set(innerIn, innerIn, w - innerIn, h - innerIn);
            GLASS_INNER_RIM.setStrokeWidth(dp(folder, 0.9f));
            GLASS_INNER_RIM.setShader(sGlassInnerRimShader);
            canvas.drawRoundRect(GLASS_INNER_RECT, Math.max(4f, radius - dp(folder, 1.8f)), Math.max(4f, radius - dp(folder, 1.8f)), GLASS_INNER_RIM);
        }

        GLASS_RIM.setStrokeWidth(hasClip ? rimPx * 1.4f : rimPx);
        GLASS_RIM.setShader(sGlassRimShader);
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
                                float rimShift = r * 0.35f * sScrollShift;
                                PREVIEW_RIM.setShader(new LinearGradient(
                                        cx - r + rimShift, cy - r, cx + r + rimShift, cy + r,
                                        new int[]{0x72FFFFFF, 0x1EFFFFFF, 0x1AFFFFFF, 0x58E2F1F5},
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
                                boolean isSf = className.endsWith("FolderIcon") && isSuperFolderIcon(v);
                                if (action == MotionEvent.ACTION_DOWN) {
                                    float half = Math.max(1f, v.getWidth() * 0.5f);
                                    float norm = Math.max(-1f, Math.min(1f, (ev.getX() - half) / half));
                                    v.animate().cancel();
                                    v.animate()
                                            .scaleX(isSf ? 0.96f : 0.89f)
                                            .scaleY(isSf ? 0.96f : 0.89f)
                                            .rotation(isSf ? 0f : norm * 2.5f)
                                            .setDuration(70)
                                            .setInterpolator(PRESS_INTERP)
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
                                    // Avoid mismatched tiny top-left corner clip when closing a 2x2 Super Folder!
                                    Object iconObj = XposedHelpers.getObjectField(folder, "mFolderIcon");
                                    boolean isClosing = false;
                                    try {
                                        isClosing = (Boolean) XposedHelpers.getObjectField(folder, "mIsAnimatingClosed");
                                    } catch (Throwable ignored) {}
                                    if (!(isClosing && iconObj != null && isSuperFolderIcon(iconObj))) {
                                        clipPath = (Path) cpObj;
                                    }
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

        // 4. UNIFIED silky 120Hz Folder.animateClosed() — replaces Trebuchet's mismatched mClipPath
        //    + broken 1x1 top-left corner pivot with ONE single GPU-matrix glide directly into
        //    the exact center of the 2x2 Super Folder card (or 1x1 bubble)!
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.folder.Folder", cl, "animateClosed",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                final View folder = (View) param.thisObject;
                                if (folder == null) return;
                                Object iconObj = XposedHelpers.getObjectField(folder, "mFolderIcon");
                                View dragLayer = getDragLayerSafe(folder);
                                if (!(iconObj instanceof View) || dragLayer == null) return;
                                final View iconView = (View) iconObj;

                                // Cancel any running Trebuchet AnimatorSet so zero animations fight
                                try {
                                    Method cancel = folder.getClass().getMethod("cancelRunningAnimations");
                                    cancel.invoke(folder);
                                } catch (Throwable ignored) {}
                                setObjFieldSafe(folder, "mIsAnimatingClosed", Boolean.TRUE);
                                setObjFieldSafe(folder, "mClipPath", null);

                                // Compute exact icon center vs folder center in DragLayer coordinates
                                int[] dlLoc = new int[2];
                                int[] icLoc = new int[2];
                                dragLayer.getLocationOnScreen(dlLoc);
                                iconView.getLocationOnScreen(icLoc);

                                float iconCx = (icLoc[0] - dlLoc[0]) + iconView.getWidth() * 0.5f;
                                float iconCy = (icLoc[1] - dlLoc[1]) + iconView.getHeight() * 0.5f;
                                float folderCx = folder.getLeft() + folder.getWidth() * 0.5f;
                                float folderCy = folder.getTop() + folder.getHeight() * 0.5f;

                                boolean isSf = isSuperFolderIcon(iconObj);
                                float targetScale = isSf ? 0.44f : 0.24f;
                                float targetTx = iconCx - folderCx;
                                float targetTy = iconCy - folderCy;

                                folder.setPivotX(folder.getWidth() * 0.5f);
                                folder.setPivotY(folder.getHeight() * 0.5f);
                                folder.animate().cancel();
                                folder.animate()
                                        .translationX(targetTx)
                                        .translationY(targetTy)
                                        .scaleX(targetScale)
                                        .scaleY(targetScale)
                                        .alpha(0f)
                                        .setDuration(260L)
                                        .setInterpolator(FOLDER_CLOSE_INTERP)
                                        .withEndAction(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    Method done = folder.getClass().getDeclaredMethod("closeComplete", boolean.class);
                                                    done.setAccessible(true);
                                                    done.invoke(folder, Boolean.TRUE);
                                                } catch (Throwable ignored) {}
                                            }
                                        })
                                        .start();

                                param.setResult(null);
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("feka-launcher-fx: skip Folder.animateClosed (" + t.getMessage() + ")");
        }

        // 5. Clean teardown on closeComplete (keep close morph 100% pure & snap-free!)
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
                                try {
                                    Object iconObj = XposedHelpers.getObjectField(folder, "mFolderIcon");
                                    if (iconObj instanceof View) ((View) iconObj).invalidate();
                                } catch (Throwable ignored) {}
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
                                if (isOpening && res instanceof android.animation.AnimatorSet) {
                                    // Keep startDelay & duration strictly in sync so open morph never desyncs!
                                    android.animation.AnimatorSet set = (android.animation.AnimatorSet) res;
                                    final float factor = 1.65f;
                                    for (android.animation.Animator child : set.getChildAnimations()) {
                                        if (child == null) continue;
                                        if (child.getDuration() > 0) {
                                            child.setDuration(Math.min(380L, Math.round(child.getDuration() * factor)));
                                        }
                                        if (child.getStartDelay() > 0) {
                                            child.setStartDelay(Math.round(child.getStartDelay() * factor));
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

    /** App Drawer Dark Liquid Glass (~62% tint) at locked 120fps via one-shot off-thread PixelCopy! */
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

        // Make bottom sheet / container transparent so our cached 120fps Liquid Glass ScrimView shines through!
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "getBottomSheetBackgroundColor",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(0x00000000);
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
                            param.setResult(0x00000000);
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
                                        param.setResult((Math.min(180, a) << 24) | 0x05141E);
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
                                setIntFieldSafe(v, "mBottomSheetBackgroundColorBlurFallback", 0x00000000);
                                setIntFieldSafe(v, "mBottomSheetBackgroundColorOverBlur", 0x00000000);
                                setIntFieldSafe(v, "mBottomSheetBackgroundColorLegacy", 0x00000000);
                                setIntFieldSafe(v, "mScrimColor", 0x00000000);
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
                                if (v == null) return;
                                clearRenderEffects(v);
                                if (v.getVisibility() == View.VISIBLE) {
                                    // Refresh cached blurred snapshot off-thread right as drawer opens
                                    captureDrawerBackdrop(v);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

        // Draw cached one-shot blurred Dark Liquid Glass directly behind AllApps icons in dispatchDraw!
        // Guarantees 0 sharp icon bleed-through AND stays locked 120fps (single GPU bitmap blit!).
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.allapps.ActivityAllAppsContainerView", cl,
                    "dispatchDraw", Canvas.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View v = (View) param.thisObject;
                                Canvas canvas = (Canvas) param.args[0];
                                if (v == null || canvas == null) return;
                                int w = v.getWidth();
                                int h = v.getHeight();
                                if (w <= 0 || h <= 0) return;

                                if (sCachedDrawerW != w || sCachedDrawerH != h || sDrawerTintShader == null) {
                                    sCachedDrawerW = w;
                                    sCachedDrawerH = h;
                                    sDrawerTintShader = new LinearGradient(
                                            0f, 0f, w * 0.25f, h,
                                            new int[]{0x9E061520, 0xAC040F17, 0xB8030C12},
                                            new float[]{0f, 0.52f, 1f},
                                            Shader.TileMode.CLAMP);
                                    sDrawerSheenShader = new RadialGradient(
                                            w * 0.16f, h * 0.04f, Math.max(w, h) * 0.65f,
                                            new int[]{0x2EFFFFFF, 0x06FFFFFF, 0x00FFFFFF},
                                            new float[]{0f, 0.45f, 1f},
                                            Shader.TileMode.CLAMP);
                                }

                                Bitmap bd = sDrawerBackdrop;
                                if (bd != null && !bd.isRecycled()) {
                                    SRC_RECT.set(0, 0, bd.getWidth(), bd.getHeight());
                                    DST_RECT.set(0f, 0f, w, h);
                                    DRAWER_IMG_PAINT.setAlpha(255);
                                    canvas.drawBitmap(bd, SRC_RECT, DST_RECT, DRAWER_IMG_PAINT);
                                    DRAWER_TINT_PAINT.setShader(sDrawerTintShader);
                                    DRAWER_TINT_PAINT.setAlpha(255);
                                    canvas.drawRect(0f, 0f, w, h, DRAWER_TINT_PAINT);
                                    DRAWER_SHEEN_PAINT.setShader(sDrawerSheenShader);
                                    DRAWER_SHEEN_PAINT.setAlpha(255);
                                    canvas.drawRect(0f, 0f, w, h, DRAWER_SHEEN_PAINT);
                                } else {
                                    // Instant clean dark ocean fallback while first PixelCopy runs (~30ms)
                                    canvas.drawColor(0xF505141E);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

        // Capture one-shot home snapshot when drawer pulls up & keep ScrimView clean transparent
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
                                int prevA = sDrawerScrimAlpha;
                                sDrawerScrimAlpha = a;
                                if (a >= 12 && prevA < 12) {
                                    captureDrawerBackdrop((View) param.thisObject);
                                } else if (a == 0 && prevA > 0) {
                                    sDrawerCapturing = false;
                                }
                                if (a >= 12) {
                                    param.args[0] = 0x00000000;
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

    /** Clean transparent floating 5-icon dock — max width spacing & native bottomMargin lift */
    private void hookHotseatLiquidGlass(ClassLoader cl) {
        // Widen horizontal dock space: zero out native 26dp side padding for max 5-icon gap!
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.launcher3.DeviceProfile", cl, "getHotseatLayoutPadding",
                    android.content.Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object res = param.getResult();
                                if (res instanceof Rect) {
                                    Rect r = (Rect) res;
                                    // Keep r.bottom intact (71px / 26dp) so icons stay crisp full size!
                                    r.left = 0;
                                    r.right = 0;
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
        } catch (Throwable ignored) {}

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
                                hotseat.setElevation(0f);
                                if (Build.VERSION.SDK_INT >= 31) {
                                    hotseat.setRenderEffect(null);
                                }
                                // Native bottomMargin can NEVER be reset by StateManager/AllApps transitions!
                                ViewGroup.LayoutParams lp = hotseat.getLayoutParams();
                                if (lp instanceof ViewGroup.MarginLayoutParams) {
                                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                                    int wantBot = (int) dp(hotseat, HOTSEAT_LIFT_DP);
                                    if (mlp.leftMargin != 0 || mlp.rightMargin != 0 || mlp.bottomMargin != wantBot) {
                                        mlp.leftMargin = 0;
                                        mlp.rightMargin = 0;
                                        mlp.bottomMargin = wantBot;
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

                                // Update Soft Light Glass specular sheen across all folders (0% idle drain!)
                                sScrollShift = Math.max(-1f, Math.min(1f, (l % 1080) / 540f - 1f));
                                if (l == 0) sScrollShift = 0f;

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
