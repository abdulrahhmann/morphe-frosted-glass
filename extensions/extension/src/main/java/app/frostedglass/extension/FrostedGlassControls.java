package app.frostedglass.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * In-app floating glass pill, 3-finger tap trigger, and live controls dialog.
 * Zero external dependencies and zero extra permissions required.
 */
final class FrostedGlassControls {

    static final Object CONTROLS_VIEW_TAG = new Object();
    private static long lastDialogOpenMs = 0L;

    private FrostedGlassControls() {
    }

    static void attachToActivity(Activity activity, View decorView, Runnable onSettingsChanged) {
        if (activity == null || !(decorView instanceof ViewGroup)) {
            return;
        }
        installThreeFingerTrigger(activity, onSettingsChanged);
        syncFloatingButton(activity, (ViewGroup) decorView, onSettingsChanged);
    }

    static void syncFloatingButton(Activity activity, ViewGroup decorView, Runnable onSettingsChanged) {
        try {
            View existing = findFloatingButton(decorView);
            boolean shouldShow = FrostedGlassPrefs.isShowFloatingButton(activity);

            if (!shouldShow) {
                if (existing != null) {
                    decorView.removeView(existing);
                }
                return;
            }

            if (existing != null) {
                existing.bringToFront();
                return;
            }

            float density = activity.getResources().getDisplayMetrics().density;
            int sizePx = Math.round(38f * density);
            int marginEndPx = Math.round(8f * density);
            int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
            int topMargin = Math.round(screenHeight * FrostedGlassPrefs.getButtonYFraction(activity));

            TextView pill = new TextView(activity);
            pill.setTag(CONTROLS_VIEW_TAG);
            pill.setText("\u2726");
            pill.setTextColor(0xE6FFFFFF);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            pill.setGravity(Gravity.CENTER);
            pill.setElevation(12f * density);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0x66161B26);
            bg.setStroke(Math.max(1, Math.round(1f * density)), 0x66FFFFFF);
            pill.setBackground(bg);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sizePx, sizePx);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.topMargin = topMargin;
            lp.rightMargin = marginEndPx;
            pill.setLayoutParams(lp);

            final int touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
            pill.setOnTouchListener(new View.OnTouchListener() {
                private float downRawY;
                private int startTopMargin;
                private boolean dragged;

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) v.getLayoutParams();
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downRawY = event.getRawY();
                            startTopMargin = params.topMargin;
                            dragged = false;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            float dy = event.getRawY() - downRawY;
                            if (Math.abs(dy) > touchSlop) {
                                dragged = true;
                            }
                            if (dragged) {
                                int maxTop = Math.max(sizePx, decorView.getHeight() - sizePx - Math.round(24f * density));
                                int newTop = Math.max(Math.round(36f * density), Math.min(maxTop, Math.round(startTopMargin + dy)));
                                params.topMargin = newTop;
                                v.setLayoutParams(params);
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (dragged) {
                                int totalH = Math.max(1, decorView.getHeight());
                                FrostedGlassPrefs.setButtonYFraction(activity, params.topMargin / (float) totalH);
                            } else {
                                showDialog(activity, onSettingsChanged);
                            }
                            return true;
                        default:
                            return false;
                    }
                }
            });

            decorView.addView(pill);
        } catch (Throwable ignored) {
        }
    }

    private static View findFloatingButton(ViewGroup decorView) {
        for (int i = decorView.getChildCount() - 1; i >= 0; i--) {
            View child = decorView.getChildAt(i);
            if (child != null && child.getTag() == CONTROLS_VIEW_TAG) {
                return child;
            }
        }
        return null;
    }

    private static void installThreeFingerTrigger(Activity activity, Runnable onSettingsChanged) {
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            Window.Callback current = window.getCallback();
            if (current == null || current instanceof GestureWindowCallback) {
                return;
            }
            window.setCallback(new GestureWindowCallback(current, activity, onSettingsChanged));
        } catch (Throwable ignored) {
        }
    }

    static void showDialog(Activity activity, Runnable onSettingsChanged) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastDialogOpenMs < 500L) {
            return;
        }
        lastDialogOpenMs = now;

        try {
            float density = activity.getResources().getDisplayMetrics().density;
            int pad = Math.round(18f * density);
            int smallGap = Math.round(10f * density);

            ScrollView scroll = new ScrollView(activity);
            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(pad, Math.round(12f * density), pad, Math.round(8f * density));
            scroll.addView(root);

            // 1. Enable switch
            Switch enableSwitch = new Switch(activity);
            enableSwitch.setText("Enable frosted glass");
            enableSwitch.setChecked(FrostedGlassPrefs.isEnabled(activity));
            enableSwitch.setPadding(0, smallGap / 2, 0, smallGap / 2);
            enableSwitch.setOnCheckedChangeListener((btn, checked) -> {
                FrostedGlassPrefs.setEnabled(activity, checked);
                onSettingsChanged.run();
            });
            root.addView(enableSwitch);

            // 1b. One-Tap Presets row
            TextView presetLabel = new TextView(activity);
            presetLabel.setText("Quick presets");
            presetLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            presetLabel.setPadding(0, smallGap / 2, 0, Math.round(4f * density));
            root.addView(presetLabel);

            HorizontalScrollView presetScroll = new HorizontalScrollView(activity);
            presetScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout presetRow = new LinearLayout(activity);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            presetScroll.addView(presetRow);
            root.addView(presetScroll);

            // 2. Blur level slider (0 - 160 px)
            int initialBlur = FrostedGlassPrefs.getBlurRadius(activity);
            TextView blurLabel = new TextView(activity);
            blurLabel.setText("Blur level: " + initialBlur + " px");
            blurLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            blurLabel.setPadding(0, smallGap, 0, Math.round(4f * density));
            root.addView(blurLabel);

            SeekBar blurSeek = new SeekBar(activity);
            blurSeek.setMax(FrostedGlassPrefs.MAX_BLUR_RADIUS);
            blurSeek.setProgress(initialBlur);
            blurSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    blurLabel.setText("Blur level: " + progress + " px");
                    if (fromUser) {
                        FrostedGlassPrefs.setBlurRadius(activity, progress);
                        onSettingsChanged.run();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                }
            });
            root.addView(blurSeek);

            // 3. Surface opacity slider (0 - 100%)
            int initialOpacity = FrostedGlassPrefs.getOpacityPercent(activity);
            TextView opacityLabel = new TextView(activity);
            opacityLabel.setText("Surface opacity: " + initialOpacity + "%");
            opacityLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            opacityLabel.setPadding(0, smallGap, 0, Math.round(4f * density));
            root.addView(opacityLabel);

            SeekBar opacitySeek = new SeekBar(activity);
            opacitySeek.setMax(100);
            opacitySeek.setProgress(initialOpacity);
            opacitySeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    opacityLabel.setText("Surface opacity: " + progress + "%");
                    if (fromUser) {
                        FrostedGlassPrefs.setOpacityPercent(activity, progress);
                        onSettingsChanged.run();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                }
            });
            root.addView(opacitySeek);

            // 3b. Wallpaper Dimmer / Brightness slider (-60% to +30%)
            int initialDimmer = FrostedGlassPrefs.getDimmerPercent(activity);
            TextView dimmerLabel = new TextView(activity);
            dimmerLabel.setText("Wallpaper brightness: " + (initialDimmer > 0 ? "+" : "") + initialDimmer + "%");
            dimmerLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            dimmerLabel.setPadding(0, smallGap, 0, Math.round(4f * density));
            root.addView(dimmerLabel);

            SeekBar dimmerSeek = new SeekBar(activity);
            dimmerSeek.setMax(FrostedGlassPrefs.MAX_DIMMER - FrostedGlassPrefs.MIN_DIMMER);
            dimmerSeek.setProgress(initialDimmer - FrostedGlassPrefs.MIN_DIMMER);
            dimmerSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    int val = progress + FrostedGlassPrefs.MIN_DIMMER;
                    dimmerLabel.setText("Wallpaper brightness: " + (val > 0 ? "+" : "") + val + "%");
                    if (fromUser) {
                        FrostedGlassPrefs.setDimmerPercent(activity, val);
                        onSettingsChanged.run();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                }
            });
            root.addView(dimmerSeek);

            // 4. Glass tint swatches
            TextView tintLabel = new TextView(activity);
            tintLabel.setText("Glass tint");
            tintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            tintLabel.setPadding(0, smallGap, 0, Math.round(6f * density));
            root.addView(tintLabel);

            LinearLayout swatchRow = new LinearLayout(activity);
            swatchRow.setOrientation(LinearLayout.HORIZONTAL);
            swatchRow.setGravity(Gravity.CENTER_VERTICAL);
            root.addView(swatchRow);

            final View[] swatchViews = new View[FrostedGlassPrefs.TINT_COLORS.length];
            final Runnable refreshSwatches = () -> {
                int selected = FrostedGlassPrefs.getTintColor(activity);
                boolean autoAcc = FrostedGlassPrefs.isAutoAccent(activity);
                for (int i = 0; i < swatchViews.length; i++) {
                    int color = FrostedGlassPrefs.TINT_COLORS[i];
                    GradientDrawable gd = new GradientDrawable();
                    gd.setShape(GradientDrawable.OVAL);
                    int previewColor = (color == 0) ? 0x22FFFFFF : ((0xCC << 24) | (color & 0x00FFFFFF));
                    gd.setColor(previewColor);
                    boolean isSelected = (!autoAcc && color == selected);
                    gd.setStroke(
                            Math.round((isSelected ? 2.5f : 1f) * density),
                            isSelected ? 0xFF64B5F6 : 0x66FFFFFF
                    );
                    swatchViews[i].setBackground(gd);
                }
            };

            Switch autoAccentSwitch = new Switch(activity);
            autoAccentSwitch.setText("Dynamic wallpaper accent tint");
            autoAccentSwitch.setChecked(FrostedGlassPrefs.isAutoAccent(activity));
            autoAccentSwitch.setPadding(0, smallGap, 0, smallGap / 2);
            autoAccentSwitch.setOnCheckedChangeListener((btn, checked) -> {
                FrostedGlassPrefs.setAutoAccent(activity, checked);
                refreshSwatches.run();
                onSettingsChanged.run();
            });

            int swatchSize = Math.round(32f * density);
            int swatchMargin = Math.round(6f * density);
            for (int i = 0; i < FrostedGlassPrefs.TINT_COLORS.length; i++) {
                final int color = FrostedGlassPrefs.TINT_COLORS[i];
                View swatch = new View(activity);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(swatchSize, swatchSize);
                slp.setMargins(0, 0, swatchMargin, 0);
                swatch.setLayoutParams(slp);
                swatch.setContentDescription(FrostedGlassPrefs.TINT_NAMES[i]);
                swatch.setOnClickListener(v -> {
                    FrostedGlassPrefs.setAutoAccent(activity, false);
                    autoAccentSwitch.setChecked(false);
                    FrostedGlassPrefs.setTintColor(activity, color);
                    refreshSwatches.run();
                    onSettingsChanged.run();
                });
                swatchViews[i] = swatch;
                swatchRow.addView(swatch);
            }
            refreshSwatches.run();
            root.addView(autoAccentSwitch);

            // 4b. Frosted grain & glass borders switches
            Switch grainSwitch = new Switch(activity);
            grainSwitch.setText("Frosted acrylic grain texture");
            grainSwitch.setChecked(FrostedGlassPrefs.isGrainEnabled(activity));
            grainSwitch.setPadding(0, smallGap / 2, 0, smallGap / 2);
            grainSwitch.setOnCheckedChangeListener((btn, checked) -> {
                FrostedGlassPrefs.setGrainEnabled(activity, checked);
                onSettingsChanged.run();
            });
            root.addView(grainSwitch);

            Switch bordersSwitch = new Switch(activity);
            bordersSwitch.setText("Glass edge highlights on bars");
            bordersSwitch.setChecked(FrostedGlassPrefs.isGlassBorders(activity));
            bordersSwitch.setPadding(0, smallGap / 2, 0, smallGap / 2);
            bordersSwitch.setOnCheckedChangeListener((btn, checked) -> {
                FrostedGlassPrefs.setGlassBorders(activity, checked);
                onSettingsChanged.run();
            });
            root.addView(bordersSwitch);

            // Sync helper for presets and clipboard import
            Runnable syncAllUi = () -> {
                enableSwitch.setChecked(FrostedGlassPrefs.isEnabled(activity));
                int b = FrostedGlassPrefs.getBlurRadius(activity);
                blurSeek.setProgress(b);
                blurLabel.setText("Blur level: " + b + " px");
                int o = FrostedGlassPrefs.getOpacityPercent(activity);
                opacitySeek.setProgress(o);
                opacityLabel.setText("Surface opacity: " + o + "%");
                int d = FrostedGlassPrefs.getDimmerPercent(activity);
                dimmerSeek.setProgress(d - FrostedGlassPrefs.MIN_DIMMER);
                dimmerLabel.setText("Wallpaper brightness: " + (d > 0 ? "+" : "") + d + "%");
                autoAccentSwitch.setChecked(FrostedGlassPrefs.isAutoAccent(activity));
                grainSwitch.setChecked(FrostedGlassPrefs.isGrainEnabled(activity));
                bordersSwitch.setChecked(FrostedGlassPrefs.isGlassBorders(activity));
                refreshSwatches.run();
            };

            // Populate one-tap preset buttons
            for (int i = 0; i < FrostedGlassPrefs.PRESET_NAMES.length; i++) {
                final int presetIdx = i;
                Button presetBtn = new Button(activity);
                presetBtn.setText(FrostedGlassPrefs.PRESET_NAMES[i]);
                presetBtn.setAllCaps(false);
                presetBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                presetBtn.setOnClickListener(v -> {
                    FrostedGlassPrefs.applyPreset(activity, presetIdx);
                    syncAllUi.run();
                    onSettingsChanged.run();
                });
                presetRow.addView(presetBtn);
            }

            // 5. Lock screen wallpaper switch (fast cached blur, zero lag)
            Switch lockscreenSwitch = new Switch(activity);
            lockscreenSwitch.setText("Use lock screen wallpaper (Smooth)");
            lockscreenSwitch.setChecked(FrostedGlassPrefs.isUseLockscreenWallpaper(activity));
            lockscreenSwitch.setPadding(0, smallGap / 2, 0, smallGap / 2);
            lockscreenSwitch.setOnCheckedChangeListener((btn, checked) -> {
                FrostedGlassPrefs.setUseLockscreenWallpaper(activity, checked);
                onSettingsChanged.run();
            });
            root.addView(lockscreenSwitch);

            // 5b. Pick custom / lockscreen wallpaper image (zero storage permissions needed)
            LinearLayout pickerRow = new LinearLayout(activity);
            pickerRow.setOrientation(LinearLayout.HORIZONTAL);
            pickerRow.setPadding(0, Math.round(2f * density), 0, smallGap / 2);

            Button pickBtn = new Button(activity);
            pickBtn.setText(FrostedGlassWallpaper.hasCustomWallpaper(activity)
                    ? "Change Wallpaper Image"
                    : "Pick Lockscreen Wallpaper");
            pickBtn.setAllCaps(false);
            pickBtn.setOnClickListener(v -> launchWallpaperPicker(activity, () -> {
                FrostedGlassPrefs.setUseLockscreenWallpaper(activity, true);
                lockscreenSwitch.setChecked(true);
                pickBtn.setText("Change Wallpaper Image");
                onSettingsChanged.run();
            }));
            pickerRow.addView(pickBtn);

            if (FrostedGlassWallpaper.hasCustomWallpaper(activity)) {
                Button clearBtn = new Button(activity);
                clearBtn.setText("Clear");
                clearBtn.setAllCaps(false);
                clearBtn.setOnClickListener(v -> {
                    FrostedGlassWallpaper.clearCustomWallpaper(activity);
                    pickBtn.setText("Pick Lockscreen Wallpaper");
                    clearBtn.setVisibility(View.GONE);
                    onSettingsChanged.run();
                });
                pickerRow.addView(clearBtn);
            }
            root.addView(pickerRow);

            // 5c. Export / Import config across apps (Clipboard)
            LinearLayout shareRow = new LinearLayout(activity);
            shareRow.setOrientation(LinearLayout.HORIZONTAL);
            shareRow.setPadding(0, Math.round(2f * density), 0, smallGap / 2);

            Button copyCfgBtn = new Button(activity);
            copyCfgBtn.setText("Copy Config");
            copyCfgBtn.setAllCaps(false);
            copyCfgBtn.setOnClickListener(v -> {
                try {
                    ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("FrostedGlassConfig", FrostedGlassPrefs.exportConfig(activity)));
                        Toast.makeText(activity, "Config copied! Paste in any other patched app.", Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable ignored) {
                }
            });
            shareRow.addView(copyCfgBtn);

            Button pasteCfgBtn = new Button(activity);
            pasteCfgBtn.setText("Paste Config");
            pasteCfgBtn.setAllCaps(false);
            pasteCfgBtn.setOnClickListener(v -> {
                try {
                    ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(activity);
                        if (text != null && FrostedGlassPrefs.importConfig(activity, text.toString())) {
                            syncAllUi.run();
                            lockscreenSwitch.setChecked(FrostedGlassPrefs.isUseLockscreenWallpaper(activity));
                            onSettingsChanged.run();
                            Toast.makeText(activity, "Frosted glass config applied!", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(activity, "Clipboard does not contain a valid FG1 config", Toast.LENGTH_SHORT).show();
                        }
                    }
                } catch (Throwable ignored) {
                }
            });
            shareRow.addView(pasteCfgBtn);
            root.addView(shareRow);

            // 6. Floating button switch
            Switch pillSwitch = new Switch(activity);
            pillSwitch.setText("Show floating controls button");
            pillSwitch.setChecked(FrostedGlassPrefs.isShowFloatingButton(activity));
            pillSwitch.setPadding(0, smallGap / 2, 0, Math.round(4f * density));
            pillSwitch.setOnCheckedChangeListener((btn, checked) -> {
                FrostedGlassPrefs.setShowFloatingButton(activity, checked);
                onSettingsChanged.run();
            });
            root.addView(pillSwitch);

            TextView hint = new TextView(activity);
            hint.setText("Tip: 3-finger tap anywhere to reopen controls if the button is hidden.");
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            hint.setAlpha(0.75f);
            hint.setPadding(0, Math.round(2f * density), 0, smallGap / 2);
            root.addView(hint);

            AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Frosted Glass Controls")
                    .setView(scroll)
                    .setPositiveButton("Done", null)
                    .setNeutralButton("Reset", (d, which) -> {
                        FrostedGlassPrefs.reset(activity);
                        FrostedGlassWallpaper.clearCustomWallpaper(activity);
                        onSettingsChanged.run();
                    })
                    .create();

            dialog.show();

            // Keep dialog dim light so you can see the live frosted glass change behind it!
            Window dialogWindow = dialog.getWindow();
            if (dialogWindow != null) {
                dialogWindow.setDimAmount(0.15f);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private static void launchWallpaperPicker(Activity activity, Runnable onPicked) {
        try {
            FragmentManager fm = activity.getFragmentManager();
            if (fm == null) {
                return;
            }
            WallpaperPickerFragment frag = new WallpaperPickerFragment();
            frag.onPicked = onPicked;
            fm.beginTransaction().add(frag, "frosted_glass_wp_picker").commitAllowingStateLoss();
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    public static final class WallpaperPickerFragment extends Fragment {
        private static final int REQ_PICK_WALLPAPER = 7742;
        Runnable onPicked;

        @Override
        public void onAttach(Activity activity) {
            super.onAttach(activity);
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("image/*");
                startActivityForResult(intent, REQ_PICK_WALLPAPER);
            } catch (Throwable t) {
                removeSelf();
            }
        }

        @Override
        public void onActivityResult(int requestCode, int resultCode, Intent data) {
            super.onActivityResult(requestCode, resultCode, data);
            try {
                Activity act = getActivity();
                if (requestCode == REQ_PICK_WALLPAPER
                        && resultCode == Activity.RESULT_OK
                        && data != null
                        && data.getData() != null
                        && act != null) {
                    Uri uri = data.getData();
                    if (FrostedGlassWallpaper.saveCustomWallpaper(act, uri)) {
                        if (onPicked != null) {
                            onPicked.run();
                        }
                        Toast.makeText(act, "Frosted glass wallpaper updated", Toast.LENGTH_SHORT).show();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                removeSelf();
            }
        }

        private void removeSelf() {
            try {
                if (getFragmentManager() != null) {
                    getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class GestureWindowCallback implements Window.Callback {
        private final Window.Callback delegate;
        private final Activity activity;
        private final Runnable onSettingsChanged;

        GestureWindowCallback(Window.Callback delegate, Activity activity, Runnable onSettingsChanged) {
            this.delegate = delegate;
            this.activity = activity;
            this.onSettingsChanged = onSettingsChanged;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            try {
                if (event != null
                        && event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                        && event.getPointerCount() == 3) {
                    showDialog(activity, onSettingsChanged);
                }
            } catch (Throwable ignored) {
            }
            return delegate.dispatchTouchEvent(event);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return delegate.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchKeyShortcutEvent(KeyEvent event) {
            return delegate.dispatchKeyShortcutEvent(event);
        }

        @Override
        public boolean dispatchTrackballEvent(MotionEvent event) {
            return delegate.dispatchTrackballEvent(event);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return delegate.dispatchGenericMotionEvent(event);
        }

        @Override
        public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent event) {
            return delegate.dispatchPopulateAccessibilityEvent(event);
        }

        @Override
        public View onCreatePanelView(int featureId) {
            return delegate.onCreatePanelView(featureId);
        }

        @Override
        public boolean onCreatePanelMenu(int featureId, Menu menu) {
            return delegate.onCreatePanelMenu(featureId, menu);
        }

        @Override
        public boolean onPreparePanel(int featureId, View view, Menu menu) {
            return delegate.onPreparePanel(featureId, view, menu);
        }

        @Override
        public boolean onMenuOpened(int featureId, Menu menu) {
            return delegate.onMenuOpened(featureId, menu);
        }

        @Override
        public boolean onMenuItemSelected(int featureId, MenuItem item) {
            return delegate.onMenuItemSelected(featureId, item);
        }

        @Override
        public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) {
            delegate.onWindowAttributesChanged(attrs);
        }

        @Override
        public void onContentChanged() {
            delegate.onContentChanged();
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            delegate.onWindowFocusChanged(hasFocus);
        }

        @Override
        public void onAttachedToWindow() {
            delegate.onAttachedToWindow();
        }

        @Override
        public void onDetachedFromWindow() {
            delegate.onDetachedFromWindow();
        }

        @Override
        public void onPanelClosed(int featureId, Menu menu) {
            delegate.onPanelClosed(featureId, menu);
        }

        @Override
        public boolean onSearchRequested() {
            return delegate.onSearchRequested();
        }

        @Override
        public boolean onSearchRequested(SearchEvent searchEvent) {
            return delegate.onSearchRequested(searchEvent);
        }

        @Override
        public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) {
            return delegate.onWindowStartingActionMode(callback);
        }

        @Override
        public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) {
            return delegate.onWindowStartingActionMode(callback, type);
        }

        @Override
        public void onActionModeStarted(ActionMode mode) {
            delegate.onActionModeStarted(mode);
        }

        @Override
        public void onActionModeFinished(ActionMode mode) {
            delegate.onActionModeFinished(mode);
        }
    }
}
