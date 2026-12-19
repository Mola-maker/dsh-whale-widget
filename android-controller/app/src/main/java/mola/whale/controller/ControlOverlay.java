package mola.whale.controller;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class ControlOverlay {
    private final ControllerService service;
    private final WindowManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager.LayoutParams layout;
    private DraggableLayout view;
    private TextView title;
    private PixelButton pause;

    public ControlOverlay(ControllerService service) { this.service = service; manager = service.getSystemService(WindowManager.class); }

    public void show() {
        if (view != null) { refresh(); return; }
        if (!Settings.canDrawOverlays(service)) return;
        view = new DraggableLayout(service); view.setOrientation(LinearLayout.HORIZONTAL); view.setGravity(Gravity.CENTER); view.setPadding(18, 4, 8, 4);
        view.setBackground(PixelUi.panel(service, PixelUi.BLUE));
        title = new TextView(service); title.setText("[whale] 控制中"); title.setTextColor(PixelUi.TEXT); title.setTypeface(android.graphics.Typeface.MONOSPACE); title.setTextSize(12); title.setPadding(8, 12, 12, 12);
        title.setOnClickListener(v -> service.startActivity(new Intent(service, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        pause = PixelUi.button(service, "暂停", PixelUi.YELLOW); pause.setCompact();
        pause.setOnClickListener(v -> { LocalServer server = service.getServer(); if (server != null) server.setPaused(!server.isPaused()); });
        PixelButton stop = PixelUi.button(service, "停止", PixelUi.RED); stop.setCompact(); stop.setOnClickListener(v -> service.stopSelf());
        view.addView(title); view.addView(pause, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)); view.addView(stop, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        layout = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; layout.y = 100;
        view.setOnTouchListener(new View.OnTouchListener() {
            private int x, y; private float startX, startY;
            @Override public boolean onTouch(View target, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) { x = layout.x; y = layout.y; startX = event.getRawX(); startY = event.getRawY(); return false; }
                if (event.getAction() == MotionEvent.ACTION_MOVE) { layout.x = x + Math.round(event.getRawX() - startX); layout.y = y + Math.round(event.getRawY() - startY); manager.updateViewLayout(view, layout); return true; }
                if (event.getAction() == MotionEvent.ACTION_UP) { target.performClick(); return true; }
                return false;
            }
        });
        manager.addView(view, layout);
        refresh();
    }

    private final Runnable update = new Runnable() {
        @Override public void run() {
            if (view == null) return;
            LocalServer server = service.getServer();
            if (server == null) return;
            LocalServer.ActivitySnapshot snapshot = server.activitySnapshot();
            pause.setText(server.isPaused() ? "继续" : "暂停");
            title.setText(server.isPaused() ? "[whale] 已暂停" : snapshot != null && snapshot.state.equals("awaiting_approval") ? "[whale] 待批准" : "[whale] 控制中");
        }
    };

    public void refresh() {
        main.removeCallbacks(update);
        main.post(update);
    }

    private static class DraggableLayout extends LinearLayout {
        DraggableLayout(ControllerService service) { super(service); }
        @Override public boolean performClick() { return super.performClick(); }
    }

    public void close() { main.removeCallbacks(update); if (view != null) { try { manager.removeView(view); } catch (Exception ignored) { } view = null; title = null; pause = null; } }
}
