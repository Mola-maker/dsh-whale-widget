package mola.whale.controller;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Locale;

final class LiveActivity {
    private static final String CHANNEL = "control_activity";
    private static final String KEY_ENABLED = "liveActivityEnabled";
    private static final String PROMOTED_EXTRA = "android.requestPromotedOngoing";
    private static final int ID = 2;
    private static final long MIN_GAP_MS = 400;

    private final ControllerService service;
    private final NotificationManager notifications;
    private final SharedPreferences preferences;
    private final HandlerThread thread;
    private final Handler handler;
    private volatile boolean closed, enabled;
    private volatile Capabilities capabilities = new Capabilities();
    private long postedAt, probedAt;
    private volatile String lastSignature = "";

    LiveActivity(ControllerService service) {
        this.service = service;
        notifications = service.getSystemService(NotificationManager.class);
        preferences = service.getSharedPreferences("pairing", Context.MODE_PRIVATE);
        enabled = isEnabled(service);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "手机控制实时活动", NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("显示真实动作的审批、执行、暂停和结束状态");
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setShowBadge(false);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        notifications.createNotificationChannel(channel);
        thread = new HandlerThread("whale-live-activity");
        thread.start();
        handler = new Handler(thread.getLooper());
        probe(true);
    }

    static boolean isEnabled(Context context) {
        return context.getSharedPreferences("pairing", Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true);
    }

    void setEnabled(boolean value) {
        preferences.edit().putBoolean(KEY_ENABLED, value).apply();
        enabled = value;
        lastSignature = "";
        probe(true);
    }

    void refresh() {
        if (closed) return;
        handler.removeCallbacks(apply);
        long delay = Math.max(0, postedAt + MIN_GAP_MS - SystemClock.elapsedRealtime());
        handler.postDelayed(apply, delay);
    }

    void probe(boolean force) {
        if (closed) return;
        handler.removeCallbacks(probe);
        if (force || SystemClock.elapsedRealtime() - probedAt > 30000) handler.post(probe);
    }

    private final Runnable probe = new Runnable() {
        @Override public void run() {
            if (closed) return;
            capabilities = readCapabilities();
            probedAt = SystemClock.elapsedRealtime();
            lastSignature = "";
            apply.run();
        }
    };

    private final Runnable apply = new Runnable() {
        @Override public void run() { update(); }
    };

    private final Runnable expire = new Runnable() {
        @Override public void run() { update(); }
    };

    private void update() {
        if (closed) return;
        handler.removeCallbacks(expire);
        LocalServer server = service.getServer();
        LocalServer.ActivitySnapshot snapshot = server == null ? null : server.activitySnapshot();
        Capabilities current = capabilities;
        if (!enabled || snapshot == null || !notificationsEnabled()) {
            notifications.cancel(ID);
            lastSignature = "";
            return;
        }
        String signature = snapshot.kind + "|" + snapshot.state + "|" + snapshot.paused + "|" + snapshot.target + "|" + snapshot.error + "|" + current.focusAllowed + "|" + current.promotedAllowed;
        if (signature.equals(lastSignature)) return;
        try {
            notifications.notify(ID, build(snapshot, current));
            lastSignature = signature;
            postedAt = SystemClock.elapsedRealtime();
            if (snapshot.expiresAt > 0) handler.postDelayed(expire, Math.max(50, snapshot.expiresAt - System.currentTimeMillis() + 50));
        } catch (Exception error) {
            lastSignature = "";
        }
    }

    private Notification build(LocalServer.ActivitySnapshot snapshot, Capabilities current) throws JSONException {
        boolean terminal = snapshot.terminal();
        String title = "鲸 · " + kindLabel(snapshot.kind);
        String state = stateLabel(snapshot);
        String target = targetLabel(snapshot.target);
        String detail = target.isEmpty() ? state : target + " · " + state;
        String chip = chipLabel(snapshot);
        Intent open = new Intent(service, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Notification.Builder builder = new Notification.Builder(service, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setColor(Color.rgb(88, 166, 255))
                .setContentTitle(title)
                .setContentText(detail)
                .setContentIntent(PendingIntent.getActivity(service, 20, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .setOngoing(!terminal)
                .setOnlyAlertOnce(true)
                .setCategory(terminal ? Notification.CATEGORY_STATUS : Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNotification(!terminal))
                .setShowWhen(false);
        if (terminal) builder.setTimeoutAfter(8000);
        else {
            Bundle promotion = new Bundle();
            promotion.putBoolean(PROMOTED_EXTRA, true);
            builder.addExtras(promotion);
            addActions(builder, snapshot.paused);
            if (current.focusAllowed) addXiaomiFocus(builder, title, detail, chip);
        }
        if (Build.VERSION.SDK_INT >= 36) {
            setShortCriticalText(builder, chip);
            if (!terminal && !snapshot.paused) {
                if (!setProgressStyle(builder)) builder.setProgress(0, 0, true);
            } else builder.setStyle(new Notification.BigTextStyle().bigText(detail));
        } else {
            builder.setStyle(new Notification.BigTextStyle().bigText(detail));
            if (!terminal && !snapshot.paused) builder.setProgress(0, 0, true);
        }
        return builder.build();
    }

    private void addActions(Notification.Builder builder, boolean paused) {
        Intent pause = new Intent(service, ControllerService.class).setAction(paused ? "RESUME" : "PAUSE");
        Intent stop = new Intent(service, ControllerService.class).setAction("STOP");
        builder.addAction(new Notification.Action.Builder(null, paused ? "继续" : "暂停",
                PendingIntent.getService(service, paused ? 22 : 21, pause, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
        builder.addAction(new Notification.Action.Builder(null, "停止",
                PendingIntent.getService(service, 23, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
        Intent open = new Intent(service, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        builder.addAction(new Notification.Action.Builder(null, "打开",
                PendingIntent.getActivity(service, 24, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
    }

    private Notification publicNotification(boolean ongoing) {
        return new Notification.Builder(service, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("大肥鱼控制桥")
                .setContentText(ongoing ? "手机控制活动进行中" : "手机控制活动已结束")
                .setOngoing(ongoing)
                .build();
    }

    private boolean notificationsEnabled() {
        try {
            NotificationChannel channel = notifications.getNotificationChannel(CHANNEL);
            return notifications.areNotificationsEnabled() && (channel == null || channel.getImportance() > NotificationManager.IMPORTANCE_MIN);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private Capabilities readCapabilities() {
        Capabilities result = new Capabilities();
        result.notifications = notificationsEnabled();
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                Method method = NotificationManager.class.getMethod("canPostPromotedNotifications");
                result.promotionApi = true;
                result.promotedAllowed = Boolean.TRUE.equals(method.invoke(notifications));
            } catch (Exception | LinkageError ignored) { }
            try {
                Intent intent = promotionSettingsIntent();
                result.settings = intent.resolveActivity(service.getPackageManager()) != null;
            } catch (RuntimeException ignored) { }
        }
        String manufacturer = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.ROOT);
        result.xiaomi = manufacturer.startsWith("xiaomi") || manufacturer.startsWith("redmi") || manufacturer.startsWith("poco") || manufacturer.contains(" xiaomi") || manufacturer.contains(" redmi") || manufacturer.contains(" poco");
        if (result.xiaomi) {
            try {
                result.focusProtocol = Settings.System.getInt(service.getContentResolver(), "notification_focus_protocol", 0);
                if (result.focusProtocol > 0) {
                    Bundle arguments = new Bundle();
                    arguments.putString("package", service.getPackageName());
                    Bundle answer = service.getContentResolver().call(Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null, arguments);
                    result.focusAllowed = answer != null && answer.getBoolean("canShowFocus", false);
                }
            } catch (Exception | LinkageError ignored) { }
        }
        return result;
    }

    private void addXiaomiFocus(Notification.Builder builder, String title, String detail, String chip) throws JSONException {
        JSONObject picture = new JSONObject().put("type", 1).put("pic", "miui.focus.pic_icon");
        JSONObject island = new JSONObject()
                .put("islandProperty", 1)
                .put("smallIslandArea", new JSONObject().put("picInfo", picture))
                .put("bigIslandArea", new JSONObject().put("imageTextInfoLeft", new JSONObject()
                        .put("type", 1).put("picInfo", picture)
                        .put("textInfo", new JSONObject().put("title", chip).put("content", title))));
        JSONObject parameters = new JSONObject().put("param_v2", new JSONObject()
                .put("protocol", 1)
                .put("business", "whale_phone_control")
                .put("updatable", true)
                .put("enableFloat", false)
                .put("ticker", chip + " · " + title)
                .put("aodTitle", chip)
                .put("baseInfo", new JSONObject().put("type", 2).put("title", title).put("content", detail))
                .put("param_island", island));
        String encoded = parameters.toString();
        if (encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 3072) return;
        Bundle pictures = new Bundle();
        pictures.putParcelable("miui.focus.pic_icon", Icon.createWithResource(service, R.drawable.ic_launcher));
        Bundle extras = new Bundle();
        extras.putString("miui.focus.param", encoded);
        extras.putBundle("miui.focus.pics", pictures);
        builder.addExtras(extras);
    }

    private static boolean setProgressStyle(Notification.Builder builder) {
        try {
            Class<?> type = Class.forName("android.app.Notification$ProgressStyle");
            Object style = type.getConstructor().newInstance();
            type.getMethod("setProgressIndeterminate", boolean.class).invoke(style, true);
            builder.setStyle((Notification.Style) style);
            return true;
        } catch (Exception | LinkageError error) {
            return false;
        }
    }

    private static void setShortCriticalText(Notification.Builder builder, String value) {
        try {
            Notification.Builder.class.getMethod("setShortCriticalText", String.class).invoke(builder, value);
        } catch (Exception | LinkageError ignored) { }
    }

    private Intent promotionSettingsIntent() {
        Intent intent = new Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS");
        String extra = "package";
        try {
            extra = (String) Settings.class.getField("EXTRA_APP_PACKAGE").get(null);
        } catch (Exception | LinkageError ignored) { }
        return intent.putExtra(extra, service.getPackageName());
    }

    boolean openSettings(Activity activity) {
        Intent intent;
        if (Build.VERSION.SDK_INT >= 36 && capabilities.settings) intent = promotionSettingsIntent();
        else intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, service.getPackageName());
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException error) {
            return false;
        }
    }

    String statusText() {
        Capabilities current = capabilities;
        StringBuilder text = new StringBuilder();
        text.append(enabled ? "[ok] 实时活动已开启" : "[--] 实时活动已关闭").append("\n");
        if (!current.notifications) text.append("通知未允许或活动渠道被关闭；悬浮控制条仍可使用。\n");
        if (current.focusAllowed) text.append("HyperOS 焦点通知：系统明确允许；实际超级岛外观由 SystemUI 决定。\n");
        else if (current.xiaomi && current.focusProtocol > 0) text.append("检测到 HyperOS 焦点协议，但本 APK 未获焦点通知授权，不附加厂商模板。\n");
        if (current.promotedAllowed) text.append("Android Live Update：系统允许请求；状态栏芯片、锁屏及 OEM 灵动岛由系统决定是否展示。\n");
        else if (Build.VERSION.SDK_INT >= 36 && current.promotionApi) text.append("Android Live Update 未获用户授权；当前使用标准活动通知。\n");
        else if (Build.VERSION.SDK_INT >= 36) text.append("此系统缺少完整 Live Update 接口；已降级为标准活动通知。\n");
        else text.append("Android 11–15 使用标准活动通知，不提供系统 Live Update。\n");
        text.append("待批准 / 执行 / 暂停状态来自 LocalServer；点通知打开 APK，按钮可暂停、继续或停止。无常驻轮询。");
        return text.toString();
    }

    JSONObject statusJson() {
        Capabilities current = capabilities;
        try {
            return new JSONObject().put("enabled", enabled).put("notifications", current.notifications)
                    .put("promotionApi", current.promotionApi).put("promotedAllowed", current.promotedAllowed)
                    .put("settings", current.settings).put("xiaomi", current.xiaomi)
                    .put("focusProtocol", current.focusProtocol).put("focusAllowed", current.focusAllowed);
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        handler.removeCallbacksAndMessages(null);
        notifications.cancel(ID);
        thread.quitSafely();
    }

    private static String kindLabel(String kind) {
        switch (kind) {
            case "tap": return "点按";
            case "swipe": case "visual": return "手势";
            case "text": case "type": case "bg_text": return "文字输入";
            case "scroll": return "滚动";
            case "key": case "bg_key": return "系统按键";
            case "collect": return "收集列表";
            case "open": case "bg_open": return "打开应用";
            case "intent": return "系统工具";
            case "notify": return "发送通知";
            case "clipboard": return "剪贴板";
            case "shell": return "Android Shell";
            case "handoff": return "人工接管";
            case "bg_visual": return "后台屏操作";
            default: return "手机控制";
        }
    }

    private static String stateLabel(LocalServer.ActivitySnapshot snapshot) {
        if (snapshot.paused) return "已暂停，点继续恢复当前动作";
        switch (snapshot.state) {
            case "awaiting_approval": return "等待在 APK 中批准";
            case "approved": return "已批准，等待执行";
            case "running": return "正在执行";
            case "succeeded": return "已完成";
            case "failed": return "失败" + (snapshot.error == null ? "" : " · " + snapshot.error);
            case "denied": return "已拒绝";
            case "expired": return "审批已过期";
            case "cancelled": return "已停止";
            default: return snapshot.state;
        }
    }

    private static String chipLabel(LocalServer.ActivitySnapshot snapshot) {
        if (snapshot.paused) return "已暂停";
        switch (snapshot.state) {
            case "awaiting_approval": return "待批准";
            case "approved": return "待执行";
            case "running": return "执行中";
            case "succeeded": return "已完成";
            case "failed": return "失败";
            case "denied": return "已拒绝";
            case "expired": return "已过期";
            default: return "已停止";
        }
    }

    private String targetLabel(String target) {
        if (target == null || target.isEmpty()) return "";
        if (target.startsWith("http://") || target.startsWith("https://")) {
            String host = Uri.parse(target).getHost();
            return host == null ? "网页" : host;
        }
        if (!target.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) return target.substring(0, Math.min(48, target.length()));
        try {
            CharSequence label = service.getPackageManager().getApplicationLabel(service.getPackageManager().getApplicationInfo(target, 0));
            return label.toString().substring(0, Math.min(48, label.length()));
        } catch (Exception error) {
            return target.substring(0, Math.min(48, target.length()));
        }
    }

    private static class Capabilities {
        boolean notifications, promotionApi, promotedAllowed, settings, xiaomi, focusAllowed;
        int focusProtocol;
    }
}
