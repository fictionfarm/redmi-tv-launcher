package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * Control Center as an activity, for when no key helper is bound to show it in an overlay (ControlCenterOverlay):
 * translucent and in a task of its own, like QuickSettingsActivity. The activity behind is paused while it is up,
 * which on Xiaomi stops an HDMI input's picture and sound until it closes. Asking for it again closes it, and
 * anything else taking the screen closes it too.
 */
public final class ControlCenterActivity extends Activity implements ControlCenter.Host {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    private ControlCenter center;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        overridePendingTransition(0, 0);
        center = new ControlCenter(this, this);
        setContentView(center.view());
    }

    @Override
    @SuppressWarnings("deprecation")
    public void dismiss() {
        if (isFinishing()) return;
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        center.close();
    }

    @Override
    protected void onPause() {
        super.onPause();
        dismiss();
    }
}
