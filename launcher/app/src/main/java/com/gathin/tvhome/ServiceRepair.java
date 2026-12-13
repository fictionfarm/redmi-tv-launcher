package com.gathin.tvhome;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Android takes an app's accessibility services off the enabled list when the app is force-stopped (Settings, a
 * cleaner app, or am force-stop), and the remote's Home, Input and app buttons then stop working until the helper
 * is turned on again over ADB. With restore_key_services on, a running helper records itself here and drops the
 * record when Android unbinds it (the user turned it off); a force stop kills the process before that, so the
 * record stays. Home starting again puts recorded helpers back on the list, when the installer granted
 * WRITE_SECURE_SETTINGS. With the flag off nothing is recorded and nothing is restored.
 *
 * A cold boot of a Redmi MiTV-ASTR0 (Android 14) has left Android's accessibility manager with no installed
 * services at all (dumpsys accessibility: installedServiceCount=0). It then empties the enabled list, the firmware's
 * own voice service included, and empties it again within seconds of every write, so the cycle below restored
 * nothing. The manager reads the installed services again when any package changes, so when it does not know this
 * app's helpers, restore first switches {@link RescanNudge} on and off, waits for the helpers to show up, and also
 * puts back the other apps' services that were on the list when a helper last connected.
 */
final class ServiceRepair {
    private static final String PREFS = "accessibility_helpers";

    private ServiceRepair() {
    }

    /** The other apps' entries on the enabled list when a helper last connected, for a list the system emptied. */
    private static final String OTHERS_PREFS = "accessibility_others";
    private static final String OTHERS_KEY = "list";

    static void connected(Context context, Class<?> service) {
        prefs(context).edit().putBoolean(service.getName(), true).apply();
        try {
            String list = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder others = new StringBuilder();
            if (list != null) {
                for (String entry : list.split(":")) {
                    ComponentName name = ComponentName.unflattenFromString(entry);
                    if (name == null || name.getPackageName().equals(context.getPackageName())) continue;
                    if (others.length() > 0) others.append(':');
                    others.append(name.flattenToShortString());
                }
            }
            context.getSharedPreferences(OTHERS_PREFS, Context.MODE_PRIVATE).edit()
                    .putString(OTHERS_KEY, others.toString()).apply();
        } catch (RuntimeException ignored) {
            // The setting is the system's; without a snapshot only this app's helpers are put back.
        }
    }

    static void disconnected(Context context, Class<?> service) {
        prefs(context).edit().remove(service.getName()).apply();
    }

    static void restore(Context context) {
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                != PackageManager.PERMISSION_GRANTED) return;
        Context app = context.getApplicationContext();
        boolean known;
        try {
            known = prefs(app).getAll().isEmpty() || installed(app);
        } catch (RuntimeException unreadable) {
            known = true;
        }
        if (known) {
            repair(app, false);
            return;
        }
        // Off the main thread: the rescan takes a moment, and Home does not wait for it.
        new Thread(() -> {
            rescan(app);
            repair(app, true);
        }, "ServiceRescan").start();
    }

    /** True when Android's accessibility manager lists a service of this app as installed. */
    private static boolean installed(Context context) {
        AccessibilityManager manager = context.getSystemService(AccessibilityManager.class);
        if (manager == null) return true;
        List<AccessibilityServiceInfo> services = manager.getInstalledAccessibilityServiceList();
        if (services == null) return true;
        for (AccessibilityServiceInfo info : services) {
            if (info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null
                    && context.getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)) return true;
        }
        return false;
    }

    /** How long rescan waits for the accessibility manager to list this app's helpers. */
    private static final long RESCAN_WAIT_MS = 6000;

    /** A package change makes the accessibility manager read the installed services again. */
    private static void rescan(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            ComponentName nudge = new ComponentName(context, RescanNudge.class);
            pm.setComponentEnabledSetting(nudge, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            Thread.sleep(500);
            pm.setComponentEnabledSetting(nudge, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP);
            for (long waited = 0; waited < RESCAN_WAIT_MS && !installed(context); waited += 500) Thread.sleep(500);
        } catch (RuntimeException | InterruptedException ignored) {
            // The repair below still runs; without the rescan it restores nothing, as before.
        }
    }

    /** rescanned: the accessibility manager had lost the installed services, and with them the whole list. */
    private static void repair(Context context, boolean rescanned) {
        try {
            ContentResolver cr = context.getContentResolver();
            String list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            List<ComponentName> enabled = new ArrayList<>();
            if (list != null) {
                for (String entry : list.split(":")) {
                    ComponentName name = ComponentName.unflattenFromString(entry);
                    if (name != null) enabled.add(name);
                }
            }
            if (rescanned && enabled.isEmpty()) {
                String others = context.getSharedPreferences(OTHERS_PREFS, Context.MODE_PRIVATE)
                        .getString(OTHERS_KEY, "");
                for (String entry : others.split(":")) {
                    ComponentName name = ComponentName.unflattenFromString(entry);
                    if (name != null) enabled.add(name);
                }
            }
            List<ComponentName> recorded = new ArrayList<>();
            for (String service : prefs(context).getAll().keySet()) {
                recorded.add(new ComponentName(context.getPackageName(), service));
            }
            if (recorded.isEmpty()) return;
            // The list without our recorded helpers, then with all of them.
            StringBuilder others = new StringBuilder();
            for (ComponentName name : enabled) {
                if (recorded.contains(name)) continue;
                if (others.length() > 0) others.append(':');
                others.append(name.flattenToShortString());
            }
            StringBuilder updated = new StringBuilder(others);
            boolean missing = false;
            for (ComponentName name : recorded) {
                if (!enabled.contains(name)) missing = true;
                if (updated.length() > 0) updated.append(':');
                updated.append(name.flattenToShortString());
            }
            // Hisense songshan's standby kill leaves the list naming the helper and only drops the switch to 0, with
            // the helper marked crashed (#3404): a confirmed 0 needs the same cycle. Default -1, so an absent or
            // unreadable switch with a complete list is left alone.
            if (!missing && Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, -1) != 0) return;
            // A killed helper also lands on Android's "Crashed services" list (dumpsys accessibility), and a
            // crashed service is never bound again, so putting it back on the list alone binds nothing and the
            // switch falls back to 0 (Hisense songshan, Android 11, whose standby kills third-party apps). Android
            // drops the crashed mark when it sees the helper leave the enabled list, so add, remove, add: after a
            // force stop the list is already empty, and a removal that changes nothing is not seen. Off the main
            // thread, so Home does not wait for the pauses. Each write first checks the list still reads what the
            // previous step left, and the cycle stops otherwise: a service turned on or off during a pause stays
            // that way instead of being overwritten by a snapshot.
            final String without = others.toString();
            final String with = updated.toString();
            new Thread(() -> {
                try {
                    if (!replaceList(cr, list, with)) return;
                    Thread.sleep(1000);
                    if (!replaceList(cr, with, without)) return;
                    Thread.sleep(1000);
                    if (!replaceList(cr, without, with)) return;
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                } catch (RuntimeException | InterruptedException ignored) {
                    // The setting is the system's; a refusal leaves the helper off, as before.
                }
            }, "ServiceRepair").start();
        } catch (RuntimeException ignored) {
            // The setting is the system's; a refusal leaves the helper off, as before.
        }
    }

    /** Writes the enabled list only while it still reads {@code expected}; an absent list counts as empty. */
    private static boolean replaceList(ContentResolver cr, String expected, String updated) {
        String now = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return Objects.equals(now == null ? "" : now, expected == null ? "" : expected)
                && Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
