package app.frostedglass.extension;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.VideoView;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Universal real-time frosted glass engine modeled after Android 12+ compositor blur:
 * 1. Primary: ViewRootImpl.createBackgroundBlurDrawable() wrapped in FrostedGlassLayerDrawable.
 * 2. Fallback (Xiaomi/HyperOS/MIUI): View.mRenderNode background blur + Window.setBackgroundBlurRadius.
 * 3. Fallback (Standard Android 12+): Transparent Window background + Window.setBackgroundBlurRadius.
 */
public final class FrostedGlassManager {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean HIDDEN_API_READY = new AtomicBoolean(false);
    private static final long LAYOUT_DEBOUNCE_MS = 100L;

    private static final WeakHashMap<View, Drawable> PROCESSED_DRAWABLES = new WeakHashMap<>();
    private static final WeakHashMap<Activity, ActivityGlassState> STATES = new WeakHashMap<>();

    private FrostedGlassManager() {
    }

    public static void install(Application application) {
        if (application == null || !INSTALLED.compareAndSet(false, true)) {
            return;
        }

        ensureHiddenApiAccess();

        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                prepareWindowEarly(activity);
                scheduleGlassApply(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {
                scheduleGlassApply(activity);
            }

            @Override
            public void onActivityResumed(Activity activity) {
                scheduleGlassApply(activity);
            }

            @Override
            public void onActivityPaused(Activity activity) {
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                try {
                    ActivityGlassState state = STATES.remove(activity);
                    if (state != null) {
                        state.detach();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void ensureHiddenApiAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return;
        }
        if (!HIDDEN_API_READY.compareAndSet(false, true)) {
            return;
        }
        try {
            HiddenApiBypass.addHiddenApiExemptions("L");
        } catch (Throwable ignored) {
        }
    }

    private static void prepareWindowEarly(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }

            // Convert opaque Activity surface to translucent on Android 11+ so SurfaceFlinger
            // composites the wallpaper / behind-window content for real-time blur.
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    activity.setTranslucent(true);
                } catch (Throwable ignored) {
                }
            }

            window.setFormat(PixelFormat.TRANSLUCENT);
            // Clear FLAG_BLUR_BEHIND so it doesn't dim/override BackgroundBlurDrawable or setBackgroundBlurRadius.
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);

            if (FrostedGlassConfig.isShowWallpaper()) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
            }

            // Transparent window background lets the compositor blur layer shine cleanly.
            window.setBackgroundDrawable(createTransparentDrawable());

            try {
                window.setStatusBarColor(Color.TRANSPARENT);
                window.setNavigationBarColor(Color.TRANSPARENT);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleGlassApply(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            View decor = window.getDecorView();
            if (decor == null) {
                return;
            }

            ActivityGlassState state = STATES.get(activity);
            if (state == null) {
                state = new ActivityGlassState(activity, decor);
                STATES.put(activity, state);
                state.attach();
            }

            applyGlassNow(activity, decor, state);
        } catch (Throwable ignored) {
        }
    }

    private static void applyGlassNow(Activity activity, View decor, ActivityGlassState state) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }

        prepareWindowEarly(activity);

        int radiusPx = Math.max(0, FrostedGlassConfig.getBlurRadius());
        int glassTint = FrostedGlassConfig.getGlassTintColor();
        int opacityPercent = clampPercent(FrostedGlassConfig.getOpacityPercent());
        int surfaceAlpha = Math.round(opacityPercent * 255f / 100f);

        // Apply compositor blur once the DecorView is attached to its ViewRootImpl.
        if (Build.VERSION.SDK_INT >= 31 && radiusPx > 0 && decor.isAttachedToWindow()) {
            applyCompositorBlur(window, decor, radiusPx, glassTint, state);
        } else if (radiusPx == 0 || Build.VERSION.SDK_INT < 31) {
            // Translucent-only mode (no blur): apply the glass tint directly on DecorView.
            if (!(decor.getBackground() instanceof FrostedGlassLayerDrawable)) {
                ColorDrawable tintDrawable = new ColorDrawable(glassTint);
                decor.setBackground(tintDrawable);
                PROCESSED_DRAWABLES.put(decor, tintDrawable);
            }
        }

        // Frost opaque app containers so the blurred backdrop shows through cleanly.
        if (opacityPercent < 100) {
            float density = activity.getResources().getDisplayMetrics().density;
            frostViewHierarchy(decor, surfaceAlpha, density);
        }
    }

    private static void applyCompositorBlur(
            Window window,
            View decor,
            int radiusPx,
            int glassTint,
            ActivityGlassState state
    ) {
        Object token = decor.getWindowToken();
        if (state.blurApplied && state.appliedRadiusPx == radiusPx && state.windowToken == token) {
            // Re-ensure our layer drawable wasn't overwritten by the host app.
            if (state.localLayerDrawable != null && decor.getBackground() != state.localLayerDrawable) {
                decor.setBackground(state.localLayerDrawable);
            }
            return;
        }

        // Tier 1: Real Android 12+ BackgroundBlurDrawable via ViewRootImpl (same as Gboard-patches).
        Drawable blurDrawable = createBackgroundBlurDrawable(decor, radiusPx);
        if (blurDrawable != null) {
            try {
                window.setBackgroundBlurRadius(0);
            } catch (Throwable ignored) {
            }
            ColorDrawable tintOverlay = new ColorDrawable(glassTint);
            FrostedGlassLayerDrawable combined = new FrostedGlassLayerDrawable(
                    new Drawable[]{blurDrawable, tintOverlay},
                    blurDrawable
            );
            decor.setBackground(combined);
            decor.invalidate();

            state.blurApplied = true;
            state.appliedRadiusPx = radiusPx;
            state.windowToken = token;
            state.localLayerDrawable = combined;
            return;
        }

        // Tier 2: Xiaomi / HyperOS / MIUI RenderNode blur fallback.
        if (tryApplyMiuiRenderNodeBlur(window, decor, radiusPx, glassTint, state)) {
            state.blurApplied = true;
            state.appliedRadiusPx = radiusPx;
            state.windowToken = token;
            return;
        }

        // Tier 3: Standard Android 12+ public Window.setBackgroundBlurRadius fallback.
        try {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            window.setBackgroundDrawable(createTransparentDrawable());
            window.setBackgroundBlurRadius(radiusPx);
            ColorDrawable tintOverlay = new ColorDrawable(glassTint);
            decor.setBackground(tintOverlay);
            decor.invalidate();

            state.blurApplied = true;
            state.appliedRadiusPx = radiusPx;
            state.windowToken = token;
        } catch (Throwable ignored) {
        }
    }

    private static Drawable createBackgroundBlurDrawable(View target, int radiusPx) {
        try {
            ensureHiddenApiAccess();
            Method getViewRoot = View.class.getDeclaredMethod("getViewRootImpl");
            getViewRoot.setAccessible(true);
            Object viewRoot = getViewRoot.invoke(target);
            if (viewRoot == null) {
                return null;
            }
            Method create = viewRoot.getClass().getDeclaredMethod("createBackgroundBlurDrawable");
            create.setAccessible(true);
            Object drawable = create.invoke(viewRoot);
            if (!(drawable instanceof Drawable)) {
                return null;
            }
            Method setRadius = drawable.getClass().getDeclaredMethod("setBlurRadius", int.class);
            setRadius.setAccessible(true);
            setRadius.invoke(drawable, radiusPx);

            Method setVisible = drawable.getClass().getDeclaredMethod(
                    "setVisible", boolean.class, boolean.class);
            setVisible.setAccessible(true);
            setVisible.invoke(drawable, true, false);
            return (Drawable) drawable;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean tryApplyMiuiRenderNodeBlur(
            Window window,
            View decor,
            int radiusPx,
            int glassTint,
            ActivityGlassState state
    ) {
        try {
            ensureHiddenApiAccess();
            Field renderNodeField = View.class.getDeclaredField("mRenderNode");
            renderNodeField.setAccessible(true);
            Object renderNode = renderNodeField.get(decor);
            if (renderNode == null) {
                return false;
            }
            Class<?> cls = renderNode.getClass();
            Method setMode = cls.getDeclaredMethod("setBackgroundBlurMode", int.class);
            Method setRadius = cls.getDeclaredMethod("setBackgroundBlurRadius", int.class);
            Method setScale = cls.getDeclaredMethod("setBackgroundBlurScaleRatio", float.class);
            setMode.setAccessible(true);
            setRadius.setAccessible(true);
            setScale.setAccessible(true);

            boolean modeApplied = Boolean.TRUE.equals(setMode.invoke(renderNode, 1));
            boolean radiusApplied = Boolean.TRUE.equals(setRadius.invoke(renderNode, radiusPx));
            setScale.invoke(renderNode, 0.5f);

            try {
                Method enhance = cls.getDeclaredMethod("setMiBackgroundBlurEnhanceFlag", int.class);
                enhance.setAccessible(true);
                enhance.invoke(renderNode, 1);
            } catch (Throwable ignored) {
            }

            if (modeApplied || radiusApplied) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                window.setBackgroundDrawable(createTransparentDrawable());
                window.setBackgroundBlurRadius(radiusPx);
                ColorDrawable tintOverlay = new ColorDrawable(glassTint);
                decor.setBackground(tintOverlay);
                decor.invalidate();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void frostViewHierarchy(View decor, int surfaceAlpha, float density) {
        View contentRoot = decor.findViewById(android.R.id.content);
        View startNode = contentRoot != null ? contentRoot : decor;
        int minWidthPx = (int) (48f * density);
        int minHeightPx = (int) (32f * density);

        // Make android.R.id.content itself transparent if it holds an opaque background.
        if (contentRoot != null) {
            Drawable contentBg = contentRoot.getBackground();
            if (contentBg instanceof ColorDrawable && Color.alpha(((ColorDrawable) contentBg).getColor()) > 0) {
                ColorDrawable clear = new ColorDrawable(Color.TRANSPARENT);
                contentRoot.setBackground(clear);
                PROCESSED_DRAWABLES.put(contentRoot, clear);
            }
        }

        traverseAndFrost(startNode, 0, surfaceAlpha, minWidthPx, minHeightPx);
    }

    private static void traverseAndFrost(
            View view,
            int depth,
            int surfaceAlpha,
            int minWidthPx,
            int minHeightPx
    ) {
        if (view == null || view.getVisibility() == View.GONE) {
            return;
        }

        // Never alter media, video, camera, or web content views.
        if (view instanceof ImageView
                || view instanceof SurfaceView
                || view instanceof TextureView
                || view instanceof WebView
                || view instanceof VideoView) {
            return;
        }

        if (view instanceof ViewGroup) {
            int width = view.getWidth();
            int height = view.getHeight();
            boolean isLargeEnough = (width == 0 && height == 0)
                    || (width >= minWidthPx && height >= minHeightPx);

            if (isLargeEnough && depth > 0) {
                // Full-screen root containers get the exact configured surfaceAlpha;
                // nested bars/cards get slightly more body (+30 alpha) so text stays crisp.
                int targetAlpha = depth <= 2
                        ? surfaceAlpha
                        : Math.min(220, surfaceAlpha + 30);
                frostContainerBackground(view, targetAlpha);
            }

            ViewGroup group = (ViewGroup) view;
            int childCount = group.getChildCount();
            for (int i = 0; i < childCount; i++) {
                traverseAndFrost(group.getChildAt(i), depth + 1, surfaceAlpha, minWidthPx, minHeightPx);
            }
        }
    }

    private static void frostContainerBackground(View view, int targetAlpha) {
        Drawable bg = view.getBackground();
        if (bg == null || bg instanceof FrostedGlassLayerDrawable) {
            return;
        }

        Drawable lastProcessed = PROCESSED_DRAWABLES.get(view);
        if (lastProcessed == bg) {
            return;
        }

        if (bg instanceof ColorDrawable) {
            int color = ((ColorDrawable) bg).getColor();
            if (Color.alpha(color) > targetAlpha) {
                int frostedColor = (targetAlpha << 24) | (color & 0x00FFFFFF);
                ColorDrawable frosted = new ColorDrawable(frostedColor);
                view.setBackground(frosted);
                PROCESSED_DRAWABLES.put(view, frosted);
            }
            return;
        }

        if (bg instanceof GradientDrawable) {
            if (bg.getAlpha() > targetAlpha) {
                Drawable mutated = bg.mutate();
                mutated.setAlpha(targetAlpha);
                PROCESSED_DRAWABLES.put(view, mutated);
            }
            return;
        }

        String className = bg.getClass().getName();
        if (className.endsWith("MaterialShapeDrawable") && bg.getAlpha() > targetAlpha) {
            Drawable mutated = bg.mutate();
            mutated.setAlpha(targetAlpha);
            PROCESSED_DRAWABLES.put(view, mutated);
        }
    }

    private static GradientDrawable createTransparentDrawable() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(Color.TRANSPARENT);
        return drawable;
    }

    private static int clampPercent(int percent) {
        if (percent < 0) return 0;
        if (percent > 100) return 100;
        return percent;
    }

    private static final class ActivityGlassState
            implements ViewTreeObserver.OnGlobalLayoutListener, View.OnAttachStateChangeListener {

        private final Activity activity;
        private final View decor;
        private boolean scheduled;
        boolean blurApplied;
        int appliedRadiusPx;
        Object windowToken;
        FrostedGlassLayerDrawable localLayerDrawable;

        private final Runnable reapplyRunnable = new Runnable() {
            @Override
            public void run() {
                scheduled = false;
                try {
                    applyGlassNow(activity, decor, ActivityGlassState.this);
                } catch (Throwable ignored) {
                }
            }
        };

        ActivityGlassState(Activity activity, View decor) {
            this.activity = activity;
            this.decor = decor;
        }

        void attach() {
            decor.addOnAttachStateChangeListener(this);
            ViewTreeObserver observer = decor.getViewTreeObserver();
            if (observer != null && observer.isAlive()) {
                observer.addOnGlobalLayoutListener(this);
            }
        }

        void detach() {
            decor.removeCallbacks(reapplyRunnable);
            decor.removeOnAttachStateChangeListener(this);
            ViewTreeObserver observer = decor.getViewTreeObserver();
            if (observer != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(this);
            }
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            blurApplied = false;
            decor.post(reapplyRunnable);
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            blurApplied = false;
        }

        @Override
        public void onGlobalLayout() {
            if (!scheduled) {
                scheduled = true;
                decor.postDelayed(reapplyRunnable, LAYOUT_DEBOUNCE_MS);
            }
        }
    }
}
