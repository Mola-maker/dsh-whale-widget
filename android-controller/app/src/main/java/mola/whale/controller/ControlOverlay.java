package mola.whale.controller;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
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
    private WindowManager.LayoutParams layout;
    private DraggableLayout view;

    public ControlOverlay(ControllerService service) { this.service = service; manager = service.getSystemService(WindowManager.class); }

    public void show() {
        if (view != null || !Settings.canDrawOverlays(service)) return;
        view = new DraggableLayout(service); view.setOrientation(LinearLayout.HORIZONTAL); view.setGravity(Gravity.CENTER); view.setPadding(18, 4, 8, 4);
        view.setBackgroundColor(Color.argb(225, 13, 17, 23));
        TextView title = new TextView(service); title.setText("鲸 · 控制中"); title.setTextColor(Color.rgb(230, 237, 243)); title.setTextSize(13); title.setPadding(8, 12, 16, 12);
        title.setOnClickListener(v -> service.startActivity(new Intent(service, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        Button pause = new Button(service); pause.setText("暂停"); pause.setTextSize(12);
        pause.setOnClickListener(v -> { LocalServer server = service.getServer(); if (server != null) { server.setPaused(!server.isPaused()); pause.setText(server.isPaused() ? "继续" : "暂停"); } });
        Button stop = new Button(service); stop.setText("停止"); stop.setTextSize(12); stop.setTextColor(Color.rgb(255, 123, 114)); stop.setOnClickListener(v -> service.stopSelf());
        view.addView(title); view.addView(pause); view.addView(stop);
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
    }

    private static class DraggableLayout extends LinearLayout {
        DraggableLayout(ControllerService service) { super(service); }
        @Override public boolean performClick() { return super.performClick(); }
    }

    public void close() { if (view != null) { try { manager.removeView(view); } catch (Exception ignored) { } view = null; } }
}
