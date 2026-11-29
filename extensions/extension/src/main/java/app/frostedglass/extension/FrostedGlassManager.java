package app.frostedglass.extension;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.AdapterView;
import android.widget.ImageView;
import android.widget.VideoView;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance universal real-time frosted glass engine:
 * - Configures Window flags/translucency ONLY when state changes (zero per-frame Window churn).
 * - Uses ViewRootImpl.createBackgroundBlurDrawable() -> MIUI RenderNode -> Window.setBackgroundBlurRadius.
 * - Frosts DecorView siblings (statusBarBackground, ActionBarContainer, AppBarLayout, CoordinatorLayout)
 *   so frosted glass extends seamlessly all the way to the top edge.
 * - Skips deep RecyclerView/ListView item subtrees and caches applied alpha per View for 60/120fps smoothness.
 */
public final class FrostedGlassManager {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean HIDDEN_API_READY = new AtomicBoolean(false);
    private static final long LAYOUT_DEBOUNCE_MS = 350L;
    private static final int MAX_TRAVERSAL_DEPTH = 10;

    private static final WeakHashMap<View, Integer> ORIGINAL_COLORS = new WeakHashMap<>();
    private static final WeakHashMap<View, Integer> ORIGINAL_ALPHAS = new WeakHashMap<>();
    private static final WeakHashMap<View, Integer> LAST_APPLIED_TARGET = new WeakHashMap<>();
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
                initActivity(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {
                refreshActivity(activity, false);
            }

            @Override
            public void onActivityResumed(Activity activity) {
                refreshActivity(activity, false);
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

    private static void initActivity(Activity activity) {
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
            ActivityGlassState state = getOrCreateState(activity, decor);
            configureWindowIfNeeded(activity, window, state, true);
        } catch (Throwable ignored) {
        }
    }

    private static void refreshActivity(Activity activity, boolean forceSettingsReload) {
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

            ActivityGlassState state = getOrCreateState(activity, decor);
            Runnable liveRefresh = () -> applyGlass(activity, decor, state, true);
            FrostedGlassControls.attachToActivity(activity, decor, liveRefresh);

            applyGlass(activity, decor, state, forceSettingsReload);
        } catch (Throwable ignored) {
        }
    }

    private static ActivityGlassState getOrCreateState(Activity activity, View decor) {
        ActivityGlassState state = STATES.get(activity);
        if (state == null) {
            state = new ActivityGlassState(activity, decor);
            STATES.put(activity, state);
            state.attach();
        }
        return state;
    }

    /**
     * Configures Window translucency, wallpaper flag, and transparent system bars
     * ONLY when those specific settings actually changed — never on layout ticks.
     */
    private static void configureWindowIfNeeded(
            Activity activity,
            Window window,
            ActivityGlassState state,
            boolean force
    ) {
        boolean enabled = FrostedGlassPrefs.isEnabled(activity);
        boolean showWallpaper = enabled && FrostedGlassPrefs.isShowWallpaper(activity);

        if (!force
                && state.windowConfigured
                && state.configuredEnabled == enabled
                && state.configuredWallpaper == showWallpaper) {
            return;
        }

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
            window.clearFlags(
                    WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                            | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
            );
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);

            try {
                window.setStatusBarColor(Color.TRANSPARENT);
                window.setNavigationBarColor(Color.TRANSPARENT);
                if (Build.VERSION.SDK_INT >= 29) {
                    window.setStatusBarContrastEnforced(false);
                    window.setNavigationBarContrastEnforced(false);
                }
            } catch (Throwable ignored) {
            }

            // Only set transparent window background if our compositor blur isn't already on decor.
            if (!state.blurApplied) {
                window.setBackgroundDrawable(createTransparentDrawable());
            }
        }

        state.windowConfigured = true;
        state.configuredEnabled = enabled;
        state.configuredWallpaper = showWallpaper;
    }

    private static void applyGlass(
            Activity activity,
            View decor,
            ActivityGlassState state,
            boolean forceSettingsReload
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null) {
            return;
        }

        if (forceSettingsReload && decor instanceof ViewGroup) {
            Runnable liveRefresh = () -> applyGlass(activity, decor, state, true);
            FrostedGlassControls.syncFloatingButton(activity, (ViewGroup) decor, liveRefresh);
        }

        boolean enabled = FrostedGlassPrefs.isEnabled(activity);
        configureWindowIfNeeded(activity, window, state, forceSettingsReload);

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
            applyCompositorBlur(window, decor, radiusPx, glassTint, state, forceSettingsReload);
        } else if (radiusPx == 0 || Build.VERSION.SDK_INT < 31) {
            if (state.blurApplied || forceSettingsReload || state.appliedTintColor != glassTint) {
                clearBlur(window, decor, state);
                decor.setBackground(new ColorDrawable(glassTint));
                state.appliedTintColor = glassTint;
            }
        }

        float density = activity.getResources().getDisplayMetrics().density;
        frostViewHierarchy(decor, surfaceAlpha, density, forceSettingsReload);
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

        // Fast O(1) live update when BackgroundBlurDrawable is already attached.
        if (state.blurApplied
                && state.windowToken == token
                && state.localBlurDrawable != null
                && state.localLayerDrawable != null) {
            boolean changed = false;
            if (state.appliedRadiusPx != radiusPx) {
                try {
                    Method setRadius = state.localBlurDrawable.getClass().getDeclaredMethod("setBlurRadius", int.class);
                    setRadius.setAccessible(true);
                    setRadius.invoke(state.localBlurDrawable, radiusPx);
                    state.appliedRadiusPx = radiusPx;
                    changed = true;
                } catch (Throwable ignored) {
                }
            }
            if (state.localTintDrawable != null && state.appliedTintColor != glassTint) {
                state.localTintDrawable.setColor(glassTint);
                state.appliedTintColor = glassTint;
                changed = true;
            }
            if (decor.getBackground() != state.localLayerDrawable) {
                decor.setBackground(state.localLayerDrawable);
                changed = true;
            }
            if (changed || forceRefresh) {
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

        // Tier 1: Real Android 12+ BackgroundBlurDrawable via ViewRootImpl.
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
            decor.setBackground(new ColorDrawable(glassTint));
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
                decor.setBackground(new ColorDrawable(glassTint));
                decor.invalidate();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Traverses starting from DecorView so system bar backgrounds, ActionBarContainer,
     * AppBarLayout, Toolbar, and CoordinatorLayout scrims are ALL frosted up to the top edge.
     */
    private static void frostViewHierarchy(
            View decor,
            int surfaceAlpha,
            float density,
            boolean forceReapply
    ) {
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        int minWidthPx = (int) (48f * density);
        int minHeightPx = (int) (24f * density);

        ViewGroup decorGroup = (ViewGroup) decor;
        for (int i = 0; i < decorGroup.getChildCount(); i++) {
            View child = decorGroup.getChildAt(i);
            if (child == null || child.getTag() == FrostedGlassControls.CONTROLS_VIEW_TAG) {
                continue;
            }

            int id = child.getId();
            if (id == android.R.id.statusBarBackground || id == android.R.id.navigationBarBackground) {
                // Make Android's status/nav bar background views transparent so glass extends to the edges.
                if (surfaceAlpha < 255) {
                    applyColorTarget(child, 0);
                } else {
                    restoreSingleView(child);
                }
                continue;
            }

            traverseAndFrost(child, 1, surfaceAlpha, minWidthPx, minHeightPx, forceReapply);
        }
    }

    private static void traverseAndFrost(
            View view,
            int depth,
            int surfaceAlpha,
            int minWidthPx,
            int minHeightPx,
            boolean forceReapply
    ) {
        if (view == null
                || depth > MAX_TRAVERSAL_DEPTH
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
            String className = view.getClass().getName();
            boolean isTopBarOrChrome = isTopOrBottomBar(className);

            // Clear opaque status bar / collapsing scrims on CoordinatorLayout & CollapsingToolbarLayout.
            if (surfaceAlpha < 255) {
                clearOpaqueChromeScrims(view, className, surfaceAlpha);
            }

            int width = view.getWidth();
            int height = view.getHeight();
            boolean isLargeEnough = isTopBarOrChrome
                    || (width == 0 && height == 0)
                    || (width >= minWidthPx && height >= minHeightPx);

            if (isLargeEnough) {
                int targetAlpha;
                if (surfaceAlpha >= 255) {
                    targetAlpha = 255;
                } else if (view.getId() == android.R.id.content) {
                    targetAlpha = 0;
                } else if (depth <= 3 || isTopBarOrChrome) {
                    targetAlpha = surfaceAlpha;
                } else {
                    targetAlpha = Math.min(220, surfaceAlpha + 25);
                }
                frostContainerBackground(view, targetAlpha, forceReapply);
            }

            // Performance guard: do NOT walk into every recycled item of a RecyclerView / ListView!
            if (view instanceof AdapterView || className.endsWith("RecyclerView")) {
                return;
            }

            ViewGroup group = (ViewGroup) view;
            int childCount = group.getChildCount();
            for (int i = 0; i < childCount; i++) {
                traverseAndFrost(
                        group.getChildAt(i),
                        depth + 1,
                        surfaceAlpha,
                        minWidthPx,
                        minHeightPx,
                        forceReapply
                );
            }
        }
    }

    private static boolean isTopOrBottomBar(String className) {
        return className.contains("AppBarLayout")
                || className.contains("Toolbar")
                || className.contains("ActionBarContainer")
                || className.contains("ActionBarOverlayLayout")
                || className.contains("BottomNavigationView")
                || className.contains("NavigationBarView")
                || className.contains("TabLayout");
    }

    private static void clearOpaqueChromeScrims(View view, String className, int surfaceAlpha) {
        try {
            if (className.endsWith("CoordinatorLayout")) {
                Method setStatusBarBg = view.getClass().getMethod("setStatusBarBackgroundColor", int.class);
                setStatusBarBg.invoke(view, Color.TRANSPARENT);
            } else if (className.endsWith("CollapsingToolbarLayout")) {
                Method setStatusScrim = view.getClass().getMethod("setStatusBarScrimColor", int.class);
                setStatusScrim.invoke(view, Color.TRANSPARENT);
                Method setContentScrim = view.getClass().getMethod("setContentScrimColor", int.class);
                setContentScrim.invoke(view, (surfaceAlpha << 24));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void frostContainerBackground(View view, int targetAlpha, boolean forceReapply) {
        Drawable bg = view.getBackground();
        if (bg == null || bg instanceof FrostedGlassLayerDrawable) {
            return;
        }

        // Fast O(1) skip if we already applied this exact targetAlpha to this view.
        Integer lastTarget = LAST_APPLIED_TARGET.get(view);
        if (!forceReapply && lastTarget != null && lastTarget == targetAlpha) {
            return;
        }

        if (bg instanceof ColorDrawable) {
            applyColorTarget(view, targetAlpha);
            LAST_APPLIED_TARGET.put(view, targetAlpha);
            return;
        }

        if (frostDrawableAlpha(view, bg, targetAlpha)) {
            LAST_APPLIED_TARGET.put(view, targetAlpha);
        }
    }

    private static void applyColorTarget(View view, int targetAlpha) {
        Drawable bg = view.getBackground();
        if (!(bg instanceof ColorDrawable)) {
            return;
        }
        int currentColor = ((ColorDrawable) bg).getColor();
        Integer stored = ORIGINAL_COLORS.get(view);
        if (stored == null) {
            stored = currentColor;
            ORIGINAL_COLORS.put(view, stored);
        }
        int origAlpha = Color.alpha(stored);
        int finalAlpha = Math.min(origAlpha, targetAlpha);
        int desiredColor = (finalAlpha << 24) | (stored & 0x00FFFFFF);
        if (currentColor != desiredColor) {
            view.setBackground(new ColorDrawable(desiredColor));
        }
    }

    private static boolean frostDrawableAlpha(View view, Drawable bg, int targetAlpha) {
        // Unwrap DrawableWrapper (e.g. InsetDrawable / Material wrapped backgrounds).
        Drawable effective = bg;
        int unwrapDepth = 0;
        while (effective instanceof DrawableWrapper && unwrapDepth < 3) {
            Drawable inner = ((DrawableWrapper) effective).getDrawable();
            if (inner == null) {
                break;
            }
            effective = inner;
            unwrapDepth++;
        }

        String name = effective.getClass().getName();
        boolean supported = (effective instanceof GradientDrawable)
                || (effective instanceof ColorDrawable)
                || (effective instanceof LayerDrawable)
                || name.endsWith("MaterialShapeDrawable");

        if (!supported) {
            return false;
        }

        Integer origAlpha = ORIGINAL_ALPHAS.get(view);
        if (origAlpha == null) {
            origAlpha = bg.getAlpha();
            ORIGINAL_ALPHAS.put(view, origAlpha);
        }
        int desiredAlpha = Math.min(origAlpha, targetAlpha);
        if (bg.getAlpha() != desiredAlpha) {
            bg.mutate().setAlpha(desiredAlpha);
        }
        return true;
    }

    private static void restoreViewHierarchy(View decor) {
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        traverseAndRestore(decor, 0);
    }

    private static void traverseAndRestore(View view, int depth) {
        if (view == null
                || depth > MAX_TRAVERSAL_DEPTH + 1
                || view.getTag() == FrostedGlassControls.CONTROLS_VIEW_TAG) {
            return;
        }
        restoreSingleView(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                traverseAndRestore(group.getChildAt(i), depth + 1);
            }
        }
    }

    private static void restoreSingleView(View view) {
        LAST_APPLIED_TARGET.remove(view);
        Integer origColor = ORIGINAL_COLORS.get(view);
        if (origColor != null && view.getBackground() instanceof ColorDrawable) {
            view.setBackground(new ColorDrawable(origColor));
        }
        Integer origAlpha = ORIGINAL_ALPHAS.get(view);
        if (origAlpha != null && view.getBackground() != null) {
            view.getBackground().mutate().setAlpha(origAlpha);
        }
    }

    private static GradientDrawable createTransparentDrawable() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(Color.TRANSPARENT);
        return drawable;
    }

    /**
     * Uses OnLayoutChangeListener on DecorView (only fires when DecorView layout changes,
     * NOT on every scroll/animation frame like OnGlobalLayoutListener!) with a 350ms debounce.
     */
    private static final class ActivityGlassState
            implements View.OnLayoutChangeListener, View.OnAttachStateChangeListener {

        private final Activity activity;
        private final View decor;
        private boolean scheduled;
        boolean windowConfigured;
        boolean configuredEnabled;
        boolean configuredWallpaper;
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
                    applyGlass(activity, decor, ActivityGlassState.this, false);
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
            decor.addOnLayoutChangeListener(this);
        }

        void detach() {
            decor.removeCallbacks(reapplyRunnable);
            decor.removeOnAttachStateChangeListener(this);
            decor.removeOnLayoutChangeListener(this);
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
        public void onLayoutChange(
                View v, int left, int top, int right, int bottom,
                int oldLeft, int oldTop, int oldRight, int oldBottom
        ) {
            // Only schedule a lightweight pass if not already scheduled.
            if (!scheduled) {
                scheduled = true;
                decor.postDelayed(reapplyRunnable, LAYOUT_DEBOUNCE_MS);
            }
        }
    }
}
