package mola.whale.controller;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

public class ControllerService extends Service {
    static ControllerService instance;
    private LocalServer server;
    private ControlOverlay overlay;
    private LiveActivity liveActivity;
    private A11yKeeper keeper;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationChannel channel = new NotificationChannel("controller", "手机控制桥", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("显示本机手机控制服务正在运行");
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        Intent open = new Intent(this, MainActivity.class);
        Intent stop = new Intent(this, ControllerService.class).setAction("STOP");
        Notification notification = new Notification.Builder(this, "controller")
                .setSmallIcon(R.drawable.ic_launcher).setContentTitle("大肥鱼控制桥运行中")
                .setContentText("仅限本机 · 每次操作都需在 APK 中确认")
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .addAction(new Notification.Action.Builder(null, "停止", PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE)).build())
                .setOngoing(true).build();
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, notification);
        server = new LocalServer(this);
        overlay = new ControlOverlay(this);
        liveActivity = new LiveActivity(this);
        server.setActivityListener(this::activityChanged);
        keeper = new A11yKeeper(this, new Handler(Looper.getMainLooper()));
        keeper.start();
        overlay.show();
        new Thread(server, "whale-loopback").start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            if ("STOP".equals(intent.getAction())) stopSelf();
            else if ("PAUSE".equals(intent.getAction()) && server != null) server.setPaused(true);
            else if ("RESUME".equals(intent.getAction()) && server != null) server.setPaused(false);
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (server != null) server.setActivityListener(null);
        if (keeper != null) keeper.close();
        if (liveActivity != null) liveActivity.close();
        if (overlay != null) overlay.close();
        if (server != null) server.close();
        instance = null;
        super.onDestroy();
    }

    private void activityChanged() {
        if (liveActivity != null) liveActivity.refresh();
        if (overlay != null) overlay.refresh();
    }

    LocalServer getServer() { return server; }
    LiveActivity getLiveActivity() { return liveActivity; }
    A11yKeeper getKeeper() { return keeper; }
    void showOverlay() { if (overlay != null) overlay.show(); }

    static void stopLater() {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(() -> { if (instance != null) instance.stopSelf(); }, 250);
    }

    static void failed() { stopLater(); }
}
