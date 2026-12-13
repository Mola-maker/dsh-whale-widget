package mola.whale.controller;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.provider.Settings;
import android.text.TextUtils;

import java.util.LinkedHashSet;
import java.util.Set;

public class A11yKeeper {
    private final Context context;
    private final SharedPreferences preferences;
    private final Handler handler;
    private long delay = 15000;
    private long failures;
    private String lastResult = "idle";

    public A11yKeeper(Context context, Handler handler) { this.context = context; this.handler = handler; preferences = context.getSharedPreferences("pairing", Context.MODE_PRIVATE); }
    public boolean enabled() { return preferences.getBoolean("a11yKeeper", false); }
    public boolean granted() { return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED; }
    public void setEnabled(boolean value) { preferences.edit().putBoolean("a11yKeeper", value).apply(); delay = 15000; start(); }
    public String status() { return !enabled() ? "off" : granted() ? lastResult : "permission_required"; }
    public void start() { handler.removeCallbacks(check); if (enabled()) handler.postDelayed(check, 1000); }

    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (!enabled()) return;
            if (!granted()) { lastResult = "permission_required"; return; }
            if (WhaleAccessibilityService.instance == null) {
                try {
                    ComponentName component = new ComponentName(context, WhaleAccessibilityService.class);
                    String target = component.flattenToString();
                    String current = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                    Set<String> services = new LinkedHashSet<>();
                    if (current != null) for (String item : current.split(":")) if (!item.isEmpty()) services.add(item);
                    if (!services.contains(target)) {
                        services.add(target); Settings.Secure.putString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, TextUtils.join(":", services));
                    }
                    Settings.Secure.putInt(context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                    failures = 0; delay = 15000; lastResult = "restore_requested";
                } catch (Exception error) {
                    failures++; delay = Math.min(600000, Math.max(15000, delay * 2)); lastResult = "restore_failed_" + failures;
                }
            } else { failures = 0; delay = 15000; lastResult = "service_running"; }
            handler.postDelayed(this, delay);
        }
    };
    public void close() { handler.removeCallbacks(check); }
}
