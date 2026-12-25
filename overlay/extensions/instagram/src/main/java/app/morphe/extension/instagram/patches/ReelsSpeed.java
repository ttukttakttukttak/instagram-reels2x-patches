/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches;

import java.lang.ref.WeakReference;

import app.morphe.extension.instagram.utils.IgStr;
import app.morphe.extension.instagram.utils.Pref;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

@SuppressWarnings("unused")
public final class ReelsSpeed {
    static final float LOCKED_SPEED = 2.0f;
    static final float NORMAL_SPEED = 1.0f;
    static final float HOLD_TRIGGER_MIN_SPEED = 1.99f;
    static final float RESET_MAX_SPEED = 1.01f;
    static final long TOGGLE_DEBOUNCE_NANOS = 400_000_000L;
    static final String OUT_OF_PLAYBACK_RANGE = "out_of_playback_range";

    interface PlayerAccess {
        void setSpeed(Object player, float speed);
    }

    interface Clock {
        long nanoTime();
    }

    interface ToastFeedback {
        void show(boolean normalSpeed);
    }

    static final PlayerAccess PATCHED = ReelsSpeed::setPlayerSpeed;
    static final Clock SYSTEM_CLOCK = System::nanoTime;
    static final ToastFeedback DEFAULT_TOAST = normalSpeed -> {
        String label = normalSpeed ? "1x" : "2x";
        try {
            String localized = IgStr.str(normalSpeed ? "piko_reels_speed_1x" : "piko_reels_speed_2x");
            if (localized != null && !localized.isEmpty()) {
                label = localized;
            }
        } catch (Throwable ignored) {
        }
        Utils.showToastShort(label);
    };

    static volatile PlayerAccess access = PATCHED;
    static volatile Clock clock = SYSTEM_CLOCK;
    static volatile ToastFeedback toast = DEFAULT_TOAST;

    private static final Object LOCK = new Object();
    private static final ThreadLocal<Object> PENDING_ITEM = new ThreadLocal<>();

    private static WeakReference<Object> currentPlayer;
    private static Object activeItem;
    private static boolean manualNormal;
    private static boolean hasToggled;
    private static long lastToggleNanos;

    private ReelsSpeed() {}

    /** Filled in by the bytecode patch with the Reels player's speed setter. */
    public static void setPlayerSpeed(Object player, float speed) {
    }

    /**
     * Hooked at entry of ClipsVideoPlayerController.setPlaybackSpeed(Function1, float).
     *
     * <p>When 2x lock is enabled:
     * <ul>
     *   <li>Long-pressing the reel edge (speed >= 2x) toggles the current reel between 2x and 1x.</li>
     *   <li>Release/reset calls (speed <= 1x) keep the current reel's active mode (1x if manually switched, otherwise 2x).</li>
     *   <li>Scrolling to the next reel automatically restores 2x.</li>
     * </ul>
     */
    public static float overrideSpeed(float speed) {
        try {
            if (!Pref.lockReels2xSpeed()) {
                clearManualState();
                return speed;
            }
            if (speed >= HOLD_TRIGGER_MIN_SPEED) {
                boolean switchedToNormal;
                boolean toggled = false;
                long now = clock.nanoTime();
                synchronized (LOCK) {
                    if (!hasToggled || now - lastToggleNanos >= TOGGLE_DEBOUNCE_NANOS) {
                        manualNormal = !manualNormal;
                        lastToggleNanos = now;
                        hasToggled = true;
                        toggled = true;
                    }
                    switchedToNormal = manualNormal;
                }
                if (toggled) {
                    try {
                        toast.show(switchedToNormal);
                    } catch (Throwable ignored) {
                    }
                }
                return switchedToNormal ? NORMAL_SPEED : LOCKED_SPEED;
            }
            if (speed <= RESET_MAX_SPEED) {
                synchronized (LOCK) {
                    return manualNormal ? NORMAL_SPEED : LOCKED_SPEED;
                }
            }
            return speed;
        } catch (Throwable ex) {
            Logger.printException(() -> "Failed to override Reels playback speed", ex);
            return speed;
        }
    }

    /** Hooked at entry of ClipsVideoPlayerController.maybeResumePlayer to capture the reel item. */
    public static void onItem(Object item) {
        PENDING_ITEM.set(item);
    }

    /** Hooked right before ClipsVideoPlayer.resume(...) in maybeResumePlayer. */
    public static void onResume(Object player) {
        Object item = PENDING_ITEM.get();
        PENDING_ITEM.remove();
        if (player == null) return;
        try {
            if (!Pref.lockReels2xSpeed()) {
                synchronized (LOCK) {
                    currentPlayer = new WeakReference<>(player);
                    manualNormal = false;
                    activeItem = item;
                }
                return;
            }
            float targetSpeed;
            synchronized (LOCK) {
                Object prevPlayer = currentPlayer == null ? null : currentPlayer.get();
                boolean switchedReel = (activeItem != null && item != null && !item.equals(activeItem))
                        || (prevPlayer != null && prevPlayer != player);
                if (switchedReel) {
                    manualNormal = false;
                    activeItem = item;
                } else if (activeItem == null && item != null) {
                    activeItem = item;
                }
                currentPlayer = new WeakReference<>(player);
                targetSpeed = manualNormal ? NORMAL_SPEED : LOCKED_SPEED;
            }
            access.setSpeed(player, targetSpeed);
        } catch (Throwable ex) {
            Logger.printException(() -> "Failed to apply Reels playback speed on resume", ex);
        }
    }

    /** Hooked right before ClipsVideoPlayer.prepareVideo returns true. */
    public static void onPrepared(Object player) {
        if (player == null) return;
        try {
            if (!Pref.lockReels2xSpeed()) {
                clearManualState();
                return;
            }
            float targetSpeed;
            synchronized (LOCK) {
                Object prevPlayer = currentPlayer == null ? null : currentPlayer.get();
                if (prevPlayer == null) {
                    currentPlayer = new WeakReference<>(player);
                    targetSpeed = manualNormal ? NORMAL_SPEED : LOCKED_SPEED;
                } else if (prevPlayer == player) {
                    targetSpeed = manualNormal ? NORMAL_SPEED : LOCKED_SPEED;
                } else {
                    // Preloading/preparing a different player: start it at 2x without altering the active reel's mode.
                    targetSpeed = LOCKED_SPEED;
                }
            }
            access.setSpeed(player, targetSpeed);
        } catch (Throwable ex) {
            Logger.printException(() -> "Failed to apply Reels playback speed on prepare", ex);
        }
    }

    /** Hooked at entry of ClipsVideoPlayer.pause(String) to reset manual 1x when scrolling away. */
    public static void onPlayerPause(Object player, String reason) {
        if (player == null || !OUT_OF_PLAYBACK_RANGE.equals(reason)) return;
        synchronized (LOCK) {
            if (currentPlayer != null && currentPlayer.get() == player) {
                manualNormal = false;
                activeItem = null;
                currentPlayer = null;
            }
        }
    }

    /** Called when the user toggles the setting in Piko settings. */
    public static void onSettingChanged() {
        try {
            boolean enabled = Pref.lockReels2xSpeed();
            Object player;
            synchronized (LOCK) {
                manualNormal = false;
                player = currentPlayer == null ? null : currentPlayer.get();
            }
            if (player != null) {
                access.setSpeed(player, enabled ? LOCKED_SPEED : NORMAL_SPEED);
            }
        } catch (Throwable ex) {
            Logger.printException(() -> "Failed to update Reels playback speed after setting change", ex);
        }
    }

    private static void clearManualState() {
        synchronized (LOCK) {
            manualNormal = false;
            activeItem = null;
        }
    }

    static void resetForTest() {
        PENDING_ITEM.remove();
        synchronized (LOCK) {
            currentPlayer = null;
            activeItem = null;
            manualNormal = false;
            hasToggled = false;
            lastToggleNanos = 0L;
        }
        access = PATCHED;
        clock = SYSTEM_CLOCK;
        toast = DEFAULT_TOAST;
    }
}
