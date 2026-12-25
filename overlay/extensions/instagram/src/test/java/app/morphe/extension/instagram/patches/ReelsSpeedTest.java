/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.crimera.sharedPreference.SharedPref;
import app.morphe.extension.instagram.settings.Settings;
import app.morphe.extension.instagram.settings.SettingsStatus;
import app.morphe.extension.shared.Utils;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, manifest = Config.NONE)
public class ReelsSpeedTest {
    private final List<String> applied = new ArrayList<>();
    private final List<Boolean> toasts = new ArrayList<>();
    private long fakeClockNanos;

    @Before
    public void setUp() {
        Utils.setContext(RuntimeEnvironment.getApplication());
        ReelsSpeed.resetForTest();
        applied.clear();
        toasts.clear();
        fakeClockNanos = 1_000_000_000L;
        ReelsSpeed.access = (player, speed) -> applied.add(player + ":" + speed);
        ReelsSpeed.clock = () -> fakeClockNanos;
        ReelsSpeed.toast = toasts::add;
        SettingsStatus.lockReels2xSpeed = true;
        SharedPref.setBooleanPref(Settings.LOCK_REELS_2X_SPEED.key, true);
    }

    @After
    public void tearDown() {
        ReelsSpeed.resetForTest();
        SettingsStatus.lockReels2xSpeed = false;
        SharedPref.setBooleanPref(Settings.LOCK_REELS_2X_SPEED.key, true);
    }

    @Test
    public void longPressEdgeTogglesCurrentReelTo1xAndNextReelRestores2x() {
        String player1 = "p1";
        String player2 = "p2";
        String reel1 = "reel1";
        String reel2 = "reel2";

        // Reel 1 starts at 2x.
        ReelsSpeed.onItem(reel1);
        ReelsSpeed.onResume(player1);
        assertEquals(List.of("p1:2.0"), applied);

        // User long-presses edge -> toggles current reel to 1x; lifting finger keeps 1x.
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);
        assertEquals(List.of(true), toasts);
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(1.0f), 0.0001f);

        // Pausing and resuming the SAME reel keeps 1x.
        ReelsSpeed.onPlayerPause(player1, "user_paused");
        ReelsSpeed.onItem(reel1);
        ReelsSpeed.onResume(player1);
        assertEquals(List.of("p1:2.0", "p1:1.0"), applied);

        // Background preloading of Reel 2 prepares player2 at 2x without disturbing Reel 1's 1x.
        ReelsSpeed.onPrepared(player2);
        assertEquals(List.of("p1:2.0", "p1:1.0", "p2:2.0"), applied);
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(1.0f), 0.0001f);

        // Scrolling to Reel 2 resets back to 2x automatically.
        ReelsSpeed.onPlayerPause(player1, ReelsSpeed.OUT_OF_PLAYBACK_RANGE);
        ReelsSpeed.onItem(reel2);
        ReelsSpeed.onResume(player2);
        assertEquals(List.of("p1:2.0", "p1:1.0", "p2:2.0", "p2:2.0"), applied);
        assertEquals(2.0f, ReelsSpeed.overrideSpeed(1.0f), 0.0001f);
    }

    @Test
    public void secondLongPressOnSameReelSwitchesBackTo2xAndDebouncesDuplicateCalls() {
        // First hold -> 1x.
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);
        // Duplicate hold callback within debounce window stays 1x without extra toast.
        fakeClockNanos += 100_000_000L;
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);
        assertEquals(List.of(true), toasts);

        // Second hold after debounce -> back to 2x; finger lift reset keeps 2x.
        fakeClockNanos += 500_000_000L;
        assertEquals(2.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);
        assertEquals(List.of(true, false), toasts);
        assertEquals(2.0f, ReelsSpeed.overrideSpeed(1.0f), 0.0001f);
    }

    @Test
    public void firstReelPreparedDirectlyPreservesManual1xAcrossTapPauseResume() {
        String player1 = "p1";
        String reel1 = "reel1";

        // First reel starts via prepareVideo without maybeResumePlayer.
        ReelsSpeed.onPrepared(player1);
        assertEquals(List.of("p1:2.0"), applied);

        // User toggles to 1x on that first reel.
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);

        // User taps to pause and taps to resume -> maybeResumePlayer runs with same player1.
        ReelsSpeed.onItem(reel1);
        ReelsSpeed.onResume(player1);
        assertEquals(List.of("p1:2.0", "p1:1.0"), applied);
    }

    @Test
    public void scrollingToNextReelReusingSamePlayerObjectRestores2x() {
        String sharedPlayer = "shared";
        ReelsSpeed.onItem("reel1");
        ReelsSpeed.onResume(sharedPlayer);
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);

        ReelsSpeed.onItem("reel2");
        ReelsSpeed.onResume(sharedPlayer);
        assertEquals(List.of("shared:2.0", "shared:2.0"), applied);
        assertEquals(2.0f, ReelsSpeed.overrideSpeed(1.0f), 0.0001f);
    }

    @Test
    public void settingToggleAndDisabledStateBehaveCorrectly() {
        String player = "p1";
        ReelsSpeed.onItem("reel1");
        ReelsSpeed.onResume(player);
        assertEquals(List.of("p1:2.0"), applied);

        SharedPref.setBooleanPref(Settings.LOCK_REELS_2X_SPEED.key, false);
        ReelsSpeed.onSettingChanged();
        assertEquals(List.of("p1:2.0", "p1:1.0"), applied);
        assertEquals(1.0f, ReelsSpeed.overrideSpeed(1.0f), 0.0001f);
        assertEquals(2.0f, ReelsSpeed.overrideSpeed(2.0f), 0.0001f);

        SharedPref.setBooleanPref(Settings.LOCK_REELS_2X_SPEED.key, true);
        ReelsSpeed.onSettingChanged();
        assertEquals(List.of("p1:2.0", "p1:1.0", "p1:2.0"), applied);
    }
}
