package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GamepadPassthroughTest {
    // Sources as dumpsys input reports them on a TCL G07.
    @Test public void xboxControllerIsAGamepad() {
        assertTrue(GamepadPassthrough.isGamepad(0x01000511));
    }

    @Test public void voiceRemoteWithJoystickIsNot() {
        assertFalse(GamepadPassthrough.isGamepad(0x01000311));
    }

    @Test public void virtualSearchKeyboardIsNot() {
        assertFalse(GamepadPassthrough.isGamepad(0x00000701));
    }

    @Test public void keypadIsNot() {
        assertFalse(GamepadPassthrough.isGamepad(0x00000101));
    }

    // pause_key_filter_apps, as on a Redmi A Pro: Mango TV freezes the helper on every key press, Tencent Video does not.
    private static final List<String> PAUSE = Arrays.asList("com.hunantv.license", "com.gitvdemo.video");

    @Test public void listedAppInFrontStopsFiltering() {
        assertFalse(GamepadPassthrough.filters(false, PAUSE, "com.hunantv.license"));
    }

    @Test public void otherAppsAndHomeKeepFiltering() {
        assertTrue(GamepadPassthrough.filters(false, PAUSE, "com.ktcp.video"));
        assertTrue(GamepadPassthrough.filters(false, PAUSE, "com.gathin.tvhome"));
        assertTrue(GamepadPassthrough.filters(false, PAUSE, ""));
    }

    @Test public void emptyListNeverPauses() {
        assertTrue(GamepadPassthrough.filters(false, Collections.emptyList(), "com.hunantv.license"));
    }

    @Test public void gamepadStillPausesOutsideTheList() {
        assertFalse(GamepadPassthrough.filters(true, PAUSE, "com.ktcp.video"));
    }
}
