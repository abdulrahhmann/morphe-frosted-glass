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
 * Universal real-time frosted glass engine with live in-app controls:
 * 1. Primary: ViewRootImpl.createBackgroundBlurDrawable() wrapped in FrostedGlassLayerDrawable.
 * 2. Fallback (Xiaomi/HyperOS/MIUI): View.mRenderNode background blur + Window.setBackgroundBlurRadius.
 * 3. Fallback (Standard Android 12+): Transparent Window background + Window.setBackgroundBlurRadius.
 */
public final class FrostedGlassManager {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean HIDDEN_API_READY = new AtomicBoolean(false);
    private static final long LAYOUT_DEBOUNCE_MS = 100L;

    /**
     * Original opaque ARGB colors of ColorDrawable views, so dragging the opacity slider
     * up and down or disabling frosted glass restores colors accurately in real time.
     */
    private static final WeakHashMap<View, Integer> ORIGINAL_COLORS = new WeakHashMap<>();
    private static final WeakHashMap<View, Integer> ORIGINAL_ALPHAS = new WeakHashMap<>();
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
                prepareWindow(activity);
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

    private static void prepareWindow(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            boolean enabled = FrostedGlassPrefs.isEnabled(activity);
            boolean showWallpaper = enabled && FrostedGlassPrefs.isShowWallpaper(activity);

            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    activity.setTranslucent(enabled);
                } catch (Throwable ignored) {
                }
            }

            window.setFormat(enabled ? PixelFormat.TRANSLUCENT : PixelFormat.OPAQUE);
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);

            if (showWallpaper) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
            }

            if (enabled) {
                window.setBackgroundDrawable(createTransparentDrawable());
                try {
                    window.setStatusBarColor(Color.TRANSPARENT);
                    window.setNavigationBarColor(Color.TRANSPARENT);
                } catch (Throwable ignored) {
                }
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

            final ActivityGlassState finalState = state;
            Runnable liveRefresh = () -> applyGlassNow(activity, decor, finalState, true);
            FrostedGlassControls.attachToActivity(activity, decor, liveRefresh);

            applyGlassNow(activity, decor, state, false);
        } catch (Throwable ignored) {
        }
    }

    private static void applyGlassNow(
            Activity activity,
            View decor,
            ActivityGlassState state,
            boolean forceRefresh
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }

        if (decor instanceof ViewGroup) {
            Runnable liveRefresh = () -> applyGlassNow(activity, decor, state, true);
            FrostedGlassControls.syncFloatingButton(activity, (ViewGroup) decor, liveRefresh);
        }

        boolean enabled = FrostedGlassPrefs.isEnabled(activity);
        prepareWindow(activity);

        if (!enabled) {
            clearBlur(window, decor, state);
            restoreViewHierarchy(decor);
            return;
        }

        int radiusPx = FrostedGlassPrefs.getBlurRadius(activity);
        int glassTint = FrostedGlassPrefs.getTintColor(activity);
        int opacityPercent = FrostedGlassPrefs.getOpacityPercent(activity);
        int surfaceAlpha = Math.round(opacityPercent * 255f / 100f);

        if (Build.VERSION.SDK_INT >= 31 && radiusPx > 0 && decor.isAttachedToWindow()) {
            applyCompositorBlur(window, decor, radiusPx, glassTint, state, forceRefresh);
        } else {
            clearBlur(window, decor, state);
            ColorDrawable tintDrawable = new ColorDrawable(glassTint);
            decor.setBackground(tintDrawable);
        }

        float density = activity.getResources().getDisplayMetrics().density;
        frostViewHierarchy(decor, surfaceAlpha, density);
    }

    private static void clearBlur(Window window, View decor, ActivityGlassState state) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                window.setBackgroundBlurRadius(0);
            }
        } catch (Throwable ignored) {
        }
        if (state.localBlurDrawable != null) {
            try {
                Method setRadius = state.localBlurDrawable.getClass().getDeclaredMethod("setBlurRadius", int.class);
                setRadius.setAccessible(true);
                setRadius.invoke(state.localBlurDrawable, 0);
            } catch (Throwable ignored) {
            }
        }
        if (decor.getBackground() instanceof FrostedGlassLayerDrawable) {
            decor.setBackground(null);
        }
        state.blurApplied = false;
        state.localBlurDrawable = null;
        state.localTintDrawable = null;
        state.localLayerDrawable = null;
    }

    private static void applyCompositorBlur(
            Window window,
            View decor,
            int radiusPx,
            int glassTint,
            ActivityGlassState state,
            boolean forceRefresh
    ) {
        Object token = decor.getWindowToken();

        // Fast live update when BackgroundBlurDrawable is already attached to the same window.
        if (state.blurApplied
                && state.windowToken == token
                && state.localBlurDrawable != null
                && state.localLayerDrawable != null) {
            if (state.appliedRadiusPx != radiusPx) {
                try {
                    Method setRadius = state.localBlurDrawable.getClass().getDeclaredMethod("setBlurRadius", int.class);
                    setRadius.setAccessible(true);
                    setRadius.invoke(state.localBlurDrawable, radiusPx);
                    state.appliedRadiusPx = radiusPx;
                } catch (Throwable ignored) {
                }
            }
            if (state.localTintDrawable != null && state.appliedTintColor != glassTint) {
                state.localTintDrawable.setColor(glassTint);
                state.appliedTintColor = glassTint;
            }
            if (decor.getBackground() != state.localLayerDrawable) {
                decor.setBackground(state.localLayerDrawable);
            }
            if (forceRefresh) {
                decor.invalidate();
            }
            return;
        }

        if (!forceRefresh
                && state.blurApplied
                && state.windowToken == token
                && state.appliedRadiusPx == radiusPx
                && state.appliedTintColor == glassTint) {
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
            state.appliedTintColor = glassTint;
            state.windowToken = token;
            state.localBlurDrawable = blurDrawable;
            state.localTintDrawable = tintOverlay;
            state.localLayerDrawable = combined;
            return;
        }

        // Tier 2: Xiaomi / HyperOS / MIUI RenderNode blur fallback.
        if (tryApplyMiuiRenderNodeBlur(window, decor, radiusPx, glassTint)) {
            state.blurApplied = true;
            state.appliedRadiusPx = radiusPx;
            state.appliedTintColor = glassTint;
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
            state.appliedTintColor = glassTint;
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
            int glassTint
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

        if (contentRoot != null) {
            Drawable contentBg = contentRoot.getBackground();
            if (contentBg instanceof ColorDrawable) {
                int color = ((ColorDrawable) contentBg).getColor();
                if (!ORIGINAL_COLORS.containsKey(contentRoot)) {
                    ORIGINAL_COLORS.put(contentRoot, color);
                }
                int orig = ORIGINAL_COLORS.get(contentRoot);
                if (Color.alpha(orig) > 0) {
                    int target = surfaceAlpha >= 255 ? orig : Color.TRANSPARENT;
                    if (color != target) {
                        contentRoot.setBackground(new ColorDrawable(target));
                    }
                }
            }
        }

        traverseAndFrost(startNode, 0, surfaceAlpha, minWidthPx, minHeightPx);
    }

    private static void restoreViewHierarchy(View decor) {
        View contentRoot = decor.findViewById(android.R.id.content);
        View startNode = contentRoot != null ? contentRoot : decor;
        traverseAndRestore(startNode);
    }

    private static void traverseAndRestore(View view) {
        if (view == null || view.getTag() == FrostedGlassControls.CONTROLS_VIEW_TAG) {
            return;
        }
        Integer origColor = ORIGINAL_COLORS.get(view);
        if (origColor != null && view.getBackground() instanceof ColorDrawable) {
            view.setBackground(new ColorDrawable(origColor));
        }
        Integer origAlpha = ORIGINAL_ALPHAS.get(view);
        if (origAlpha != null && view.getBackground() != null) {
            view.getBackground().mutate().setAlpha(origAlpha);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                traverseAndRestore(group.getChildAt(i));
            }
        }
    }

    private static void traverseAndFrost(
            View view,
            int depth,
            int surfaceAlpha,
            int minWidthPx,
            int minHeightPx
    ) {
        if (view == null
                || view.getVisibility() == View.GONE
                || view.getTag() == FrostedGlassControls.CONTROLS_VIEW_TAG) {
            return;
        }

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
                int targetAlpha = surfaceAlpha >= 255
                        ? 255
                        : (depth <= 2 ? surfaceAlpha : Math.min(220, surfaceAlpha + 30));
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

        if (bg instanceof ColorDrawable) {
            int currentColor = ((ColorDrawable) bg).getColor();
            if (!ORIGINAL_COLORS.containsKey(view)) {
                ORIGINAL_COLORS.put(view, currentColor);
            }
            int origColor = ORIGINAL_COLORS.get(view);
            int origAlpha = Color.alpha(origColor);
            int finalAlpha = Math.min(origAlpha, targetAlpha);
            int desiredColor = (finalAlpha << 24) | (origColor & 0x00FFFFFF);
            if (currentColor != desiredColor) {
                view.setBackground(new ColorDrawable(desiredColor));
            }
            return;
        }

        if (bg instanceof GradientDrawable || bg.getClass().getName().endsWith("MaterialShapeDrawable")) {
            if (!ORIGINAL_ALPHAS.containsKey(view)) {
                ORIGINAL_ALPHAS.put(view, bg.getAlpha());
            }
            int origAlpha = ORIGINAL_ALPHAS.get(view);
            int desiredAlpha = Math.min(origAlpha, targetAlpha);
            if (bg.getAlpha() != desiredAlpha) {
                bg.mutate().setAlpha(desiredAlpha);
            }
        }
    }

    private static GradientDrawable createTransparentDrawable() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(Color.TRANSPARENT);
        return drawable;
    }

    private static final class ActivityGlassState
            implements ViewTreeObserver.OnGlobalLayoutListener, View.OnAttachStateChangeListener {

        private final Activity activity;
        private final View decor;
        private boolean scheduled;
        boolean blurApplied;
        int appliedRadiusPx;
        int appliedTintColor;
        Object windowToken;
        Drawable localBlurDrawable;
        ColorDrawable localTintDrawable;
        FrostedGlassLayerDrawable localLayerDrawable;

        private final Runnable reapplyRunnable = new Runnable() {
            @Override
            public void run() {
                scheduled = false;
                try {
                    applyGlassNow(activity, decor, ActivityGlassState.this, false);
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
