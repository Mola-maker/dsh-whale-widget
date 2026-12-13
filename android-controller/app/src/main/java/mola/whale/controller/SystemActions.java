package mola.whale.controller;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.AlarmClock;
import android.provider.CalendarContract;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

public class SystemActions {
    private final Context context;
    private final AtomicInteger notifications = new AtomicInteger(7100);
    private volatile boolean visible;

    public SystemActions(Context context) { this.context = context; }
    public void setVisible(boolean value) { visible = value; }

    public JSONObject apps(String query) throws Exception {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        PackageManager manager = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        JSONArray values = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo item : manager.queryIntentActivities(launcher, 0)) {
            String pkg = item.activityInfo.packageName;
            String label = item.loadLabel(manager).toString().trim();
            if (!seen.add(pkg) || !needle.isEmpty() && !(label.toLowerCase(Locale.ROOT).contains(needle) || pkg.toLowerCase(Locale.ROOT).contains(needle))) continue;
            values.put(new JSONObject().put("name", label.isEmpty() ? pkg : label).put("package", pkg));
        }
        return new JSONObject().put("ok", true).put("apps", values).put("count", values.length());
    }

    public JSONObject open(JSONObject data) throws Exception {
        Intent intent;
        String target;
        if (data.has("app")) {
            String requested = data.getString("app").trim();
            String pkg = resolvePackage(requested);
            if (pkg == null) throw new IllegalArgumentException("APP_NOT_FOUND");
            intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
            target = pkg;
        } else {
            String url = data.getString("url").trim();
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            if (scheme == null || !scheme.matches("[A-Za-z][A-Za-z0-9+.-]*") || scheme.matches("(?i)file|javascript|intent")) throw new IllegalArgumentException("URL_SCHEME_NOT_ALLOWED");
            intent = new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE);
            target = url;
        }
        if (intent == null) throw new IllegalArgumentException("NO_ACTIVITY");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        context.startActivity(intent);
        return new JSONObject().put("ok", true).put("target", target).put("message", "启动请求已交给 Android；不代表目标业务已完成");
    }

    private String resolvePackage(String requested) {
        PackageManager manager = context.getPackageManager();
        try { manager.getPackageInfo(requested, 0); return requested; }
        catch (Exception ignored) { }
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        String match = null;
        for (ResolveInfo item : manager.queryIntentActivities(launcher, 0)) {
            if (!item.loadLabel(manager).toString().trim().equals(requested)) continue;
            if (match != null) return null;
            match = item.activityInfo.packageName;
        }
        return match;
    }

    public JSONObject intent(JSONObject data) throws Exception {
        String kind = data.getString("kind");
        Intent intent;
        switch (kind) {
            case "alarm": {
                int hour = bounded(data, "hour", 0, 23), minute = bounded(data, "minute", 0, 59);
                intent = new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute);
                optional(intent, AlarmClock.EXTRA_MESSAGE, data, "message");
                if (data.has("days")) {
                    ArrayList<Integer> days = new ArrayList<>();
                    JSONArray values = data.getJSONArray("days");
                    for (int i = 0; i < values.length(); i++) { int day = values.getInt(i); if (day < 1 || day > 7) throw new IllegalArgumentException("BAD_DAY"); days.add(day % 7 + 1); }
                    intent.putExtra(AlarmClock.EXTRA_DAYS, days);
                }
                break;
            }
            case "timer":
                intent = new Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, bounded(data, "seconds", 1, 86400)).putExtra(AlarmClock.EXTRA_SKIP_UI, false);
                optional(intent, AlarmClock.EXTRA_MESSAGE, data, "message"); break;
            case "calendar": {
                long begin = parseDate(data.getString("begin"), data.optBoolean("all_day"));
                long end = data.has("end") ? parseDate(data.getString("end"), data.optBoolean("all_day")) : begin + (data.optBoolean("all_day") ? 86400000L : 3600000L);
                if (end <= begin) throw new IllegalArgumentException("END_BEFORE_BEGIN");
                intent = new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, data.optBoolean("all_day"))
                        .putExtra(CalendarContract.Events.TITLE, required(data, "title", 500));
                optional(intent, CalendarContract.Events.EVENT_LOCATION, data, "location");
                optional(intent, CalendarContract.Events.DESCRIPTION, data, "description"); break;
            }
            case "dial": intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(required(data, "number", 100)))); break;
            case "sms_draft": intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(data.optString("number")))).putExtra("sms_body", required(data, "text", 4000)); break;
            case "share": {
                intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, required(data, "text", 100000));
                if (data.has("app")) {
                    String pkg = resolvePackage(data.getString("app")); if (pkg == null) throw new IllegalArgumentException("APP_NOT_FOUND"); intent.setPackage(pkg);
                } else intent = Intent.createChooser(intent, "分享文字");
                break;
            }
            case "navigate": {
                String uri;
                if (data.has("destination")) uri = "geo:0,0?q=" + Uri.encode(required(data, "destination", 500));
                else {
                    double lat = data.getDouble("lat"), lng = data.getDouble("lng");
                    if (!Double.isFinite(lat) || !Double.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) throw new IllegalArgumentException("BAD_COORDINATES");
                    uri = "geo:" + lat + "," + lng + "?q=" + lat + "," + lng;
                }
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
                if (data.has("map")) {
                    String pkg = data.getString("map").equals("amap") ? "com.autonavi.minimap" : "com.baidu.BaiduMap";
                    intent.setPackage(pkg);
                }
                break;
            }
            case "settings": intent = settings(data); break;
            default: throw new IllegalArgumentException("UNKNOWN_INTENT_KIND");
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
        return new JSONObject().put("ok", true).put("kind", kind).put("message", "系统 Intent 已启动；后续界面与事务结果由处理应用决定");
    }

    private Intent settings(JSONObject data) throws Exception {
        String page = required(data, "page", 40), action;
        switch (page) {
            case "home": action = Settings.ACTION_SETTINGS; break;
            case "wifi": action = Settings.ACTION_WIFI_SETTINGS; break;
            case "bluetooth": action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "mobile_network": action = Settings.ACTION_WIRELESS_SETTINGS; break;
            case "airplane": action = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
            case "display": action = Settings.ACTION_DISPLAY_SETTINGS; break;
            case "sound": action = Settings.ACTION_SOUND_SETTINGS; break;
            case "battery": action = Intent.ACTION_POWER_USAGE_SUMMARY; break;
            case "location": action = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
            case "date": action = Settings.ACTION_DATE_SETTINGS; break;
            case "language": action = Settings.ACTION_LOCALE_SETTINGS; break;
            case "storage": action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
            case "nfc": action = Settings.ACTION_NFC_SETTINGS; break;
            case "app_notifications":
                action = Settings.ACTION_APP_NOTIFICATION_SETTINGS;
                String pkg = resolvePackage(required(data, "app", 200)); if (pkg == null) throw new IllegalArgumentException("APP_NOT_FOUND");
                Intent value = new Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, pkg); return value;
            default: throw new IllegalArgumentException("UNKNOWN_SETTINGS_PAGE");
        }
        return new Intent(action);
    }

    public JSONObject notifyUser(JSONObject data) {
        try {
            String title = required(data, "title", 100), text = required(data, "text", 2000);
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (!manager.areNotificationsEnabled()) throw new IllegalArgumentException("NOTIFICATION_PERMISSION_REQUIRED");
            manager.createNotificationChannel(new NotificationChannel("agent", "大肥鱼提醒", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            Notification notification = new Notification.Builder(context, "agent").setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open).setAutoCancel(true).build();
            manager.notify("whale-agent", notifications.incrementAndGet(), notification);
            return new JSONObject().put("ok", true).put("message", "通知已提交给 Android");
        } catch (Exception error) { throw new IllegalArgumentException(error.getMessage() == null ? "NOTIFY_FAILED" : error.getMessage()); }
    }

    public JSONObject clipboard(JSONObject data) throws Exception {
        ClipboardManager manager = context.getSystemService(ClipboardManager.class);
        if (data.has("set")) {
            String text = data.getString("set"); if (text.length() > 100000) throw new IllegalArgumentException("CLIPBOARD_TOO_LONG");
            manager.setPrimaryClip(ClipData.newPlainText("大肥鱼", text));
            return new JSONObject().put("ok", true).put("characters", text.length());
        }
        if (!visible) throw new IllegalArgumentException("CLIPBOARD_REQUIRES_APP_FOREGROUND");
        ClipData clip = manager.getPrimaryClip();
        String text = clip == null || clip.getItemCount() == 0 ? "" : clip.getItemAt(0).coerceToText(context).toString();
        boolean truncated = text.length() > 20000;
        return new JSONObject().put("ok", true).put("text", truncated ? text.substring(0, 20000) : text).put("truncated", truncated);
    }

    public JSONObject calendar(String start, String end) throws Exception {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) throw new IllegalArgumentException("CALENDAR_PERMISSION_REQUIRED");
        java.time.LocalDate from = java.time.LocalDate.parse(start), until = java.time.LocalDate.parse(end);
        if (until.isBefore(from) || until.isAfter(from.plusDays(31))) throw new IllegalArgumentException("CALENDAR_RANGE_31_DAYS");
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        long begin = from.atStartOfDay(zone).toInstant().toEpochMilli(), finish = until.atStartOfDay(zone).toInstant().toEpochMilli();
        Uri uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(String.valueOf(begin)).appendPath(String.valueOf(finish)).build();
        JSONArray values = new JSONArray();
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY}, null, null, CalendarContract.Instances.BEGIN + " ASC")) {
            if (cursor == null) throw new IllegalArgumentException("CALENDAR_UNAVAILABLE");
            while (cursor.moveToNext() && values.length() < 50) values.put(new JSONObject().put("title", cursor.getString(0)).put("begin", cursor.getLong(1)).put("end", cursor.getLong(2)).put("location", cursor.getString(3)).put("allDay", cursor.getInt(4) == 1));
        }
        return new JSONObject().put("ok", true).put("events", values).put("truncated", values.length() == 50).put("timeZone", zone.toString());
    }

    private static int bounded(JSONObject data, String key, int min, int max) throws Exception { int value = data.getInt(key); if (value < min || value > max) throw new IllegalArgumentException("BAD_" + key.toUpperCase(Locale.ROOT)); return value; }
    private static String required(JSONObject data, String key, int limit) throws Exception { String value = data.getString(key); if (value.isEmpty() || value.length() > limit) throw new IllegalArgumentException("BAD_" + key.toUpperCase(Locale.ROOT)); return value; }
    private static void optional(Intent intent, String extra, JSONObject data, String key) { String value = data.optString(key); if (!value.isEmpty()) intent.putExtra(extra, value.length() > 4000 ? value.substring(0, 4000) : value); }
    private static long parseDate(String value, boolean allDay) throws Exception {
        String pattern = allDay || value.length() == 10 ? "yyyy-MM-dd" : "yyyy-MM-dd'T'HH:mm";
        java.text.ParsePosition position = new java.text.ParsePosition(0);
        Date parsed = new SimpleDateFormat(pattern, Locale.ROOT).parse(value, position);
        if (parsed == null || position.getIndex() != value.length()) throw new IllegalArgumentException("BAD_DATE");
        return parsed.getTime();
    }
}
