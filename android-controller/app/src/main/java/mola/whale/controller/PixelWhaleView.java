package mola.whale.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;

public class PixelWhaleView extends View {
    private static final int[] BOB = {0, -1, -1, 0, 1, 1, 0, -1};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int frame;
    private boolean running;
    private String mood = "idle";

    public PixelWhaleView(Context context) { this(context, null); }
    public PixelWhaleView(Context context, AttributeSet attrs) {
        super(context, attrs); paint.setTypeface(android.graphics.Typeface.MONOSPACE); setContentDescription("大肥鱼像素动画");
    }
    public void setMood(String value) { if (!value.equals(mood)) { mood = value; setContentDescription("大肥鱼 · " + value); invalidate(); } }

    private final Runnable tick = new Runnable() { @Override public void run() { if (!running) return; frame = (frame + 1) % 8; invalidate(); handler.postDelayed(this, 125); } };
    private void start() { if (running || !isShown()) return; running = true; handler.removeCallbacks(tick); handler.postDelayed(tick, 125); }
    private void stop() { running = false; handler.removeCallbacks(tick); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); start(); }
    @Override protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }
    @Override protected void onVisibilityChanged(View changed, int visibility) { super.onVisibilityChanged(changed, visibility); if (isShown()) start(); else stop(); }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); if (visibility == VISIBLE) start(); else stop(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas); float scale = Math.max(2, (float) Math.floor(Math.min(getWidth() / 64f, getHeight() / 48f)));
        canvas.save(); canvas.translate((getWidth() - 64 * scale) / 2, (getHeight() - 48 * scale) / 2); canvas.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL); paint.setStrokeWidth(1);
        for (int i = 0; i < 5; i++) {
            int x = 5 + i * 13, y = 4 + ((i * 9 - frame + 16) % 30); paint.setColor(PixelUi.withAlpha(PixelUi.CYAN, .24f)); r(canvas, x, y, 1, 1);
        }
        paint.setColor(PixelUi.withAlpha(PixelUi.BLUE, .18f));
        for (int i = 0; i < 8; i++) { r(canvas, i * 9 - (frame % 3), 43 + (i % 2), 6, 1); }
        int dy = BOB[frame]; int blue = mood.equals("waiting") ? PixelUi.YELLOW : mood.equals("paused") ? PixelUi.PURPLE : PixelUi.BLUE;
        int dark = PixelUi.withAlpha(blue, .72f), light = mood.equals("sleep") ? Color.rgb(125, 133, 144) : blue;
        paint.setColor(PixelUi.BORDER);
        tail(canvas, 4, 14 + dy, true); r(canvas, 14, 10 + dy, 34, 2); r(canvas, 10, 12 + dy, 44, 4); r(canvas, 8, 16 + dy, 46, 12); r(canvas, 12, 28 + dy, 40, 6); r(canvas, 18, 34 + dy, 28, 4);
        paint.setColor(dark); tail(canvas, 5, 15 + dy, false); r(canvas, 15, 11 + dy, 32, 2); r(canvas, 12, 13 + dy, 39, 3); r(canvas, 10, 16 + dy, 42, 11); r(canvas, 13, 27 + dy, 37, 6); r(canvas, 19, 33 + dy, 26, 3);
        paint.setColor(light); r(canvas, 17, 12 + dy, 28, 2); r(canvas, 13, 15 + dy, 35, 5); r(canvas, 12, 20 + dy, 34, 6); r(canvas, 17, 26 + dy, 30, 4);
        paint.setColor(Color.rgb(210, 238, 255)); r(canvas, 21, 28 + dy, 25, 4); r(canvas, 25, 32 + dy, 17, 2);
        paint.setColor(dark); path(canvas, new float[]{27, 29 + dy, 35, 30 + dy, 32, 37 + dy, 25, 34 + dy});
        paint.setColor(Color.rgb(1, 4, 9));
        if (frame == 6 || mood.equals("sleep")) r(canvas, 42, 20 + dy, 4, 1); else { r(canvas, 43, 18 + dy, 3, 4); r(canvas, 44, 18 + dy, 1, 1, Color.WHITE); }
        r(canvas, 46, 26 + dy, 4, 1); paint.setColor(Color.rgb(255, 123, 150)); r(canvas, 38, 24 + dy, 3, 2);
        paint.setColor(Color.rgb(255, 123, 150)); r(canvas, 50, 11 + dy, 4, 3); r(canvas, 54, 10 + dy, 4, 4); r(canvas, 53, 12 + dy, 2, 2, Color.rgb(227, 179, 65));
        if (mood.equals("working")) {
            paint.setColor(Color.rgb(1, 4, 9)); r(canvas, 14, 31 + dy, 37, 11); paint.setColor(PixelUi.BLUE); outline(canvas, 14, 31 + dy, 37, 11);
            for (int i = 0; i < 3; i++) { paint.setColor(i == 1 ? PixelUi.BLUE : PixelUi.GREEN); r(canvas, 17 + (frame + i) % 3, 34 + dy + i * 2, 12 + (frame * 3 + i) % 14, 1); }
            if (frame % 2 == 0) { paint.setColor(PixelUi.TEXT); r(canvas, 45, 35 + dy, 1, 4); }
        } else if (mood.equals("sleep") || mood.equals("paused")) {
            label(canvas, mood.equals("paused") ? "II" : "Z", 52, 8 + dy, 6, PixelUi.MUTED); if (mood.equals("sleep")) label(canvas, "z", 57, 3 + dy, 4, PixelUi.MUTED);
        } else if (mood.equals("waiting")) {
            paint.setColor(PixelUi.PANEL); r(canvas, 52, 2 + dy, 9, 10); paint.setColor(PixelUi.YELLOW); outline(canvas, 52, 2 + dy, 9, 10); label(canvas, "!", 55, 3 + dy, 6, PixelUi.YELLOW);
        } else {
            paint.setColor(PixelUi.withAlpha(PixelUi.CYAN, .75f)); r(canvas, 37, 8 + dy, 2, 3); r(canvas, 35, 5 + dy, 1, 3); r(canvas, 40, 3 + dy, 1, 4); if (frame % 2 == 0) r(canvas, 43, 6 + dy, 1, 2);
        }
        canvas.restore();
    }
    private void tail(Canvas canvas, int x, int y, boolean outline) { path(canvas, new float[]{x + 10, y + 7, x, y, x + 3, y + 9, x - 1, y + 16, x + 12, y + 12}); }
    private void path(Canvas canvas, float[] points) { Path path = new Path(); path.moveTo(points[0], points[1]); for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]); path.close(); canvas.drawPath(path, paint); }
    private void r(Canvas canvas, float x, float y, float w, float h) { canvas.drawRect(x, y, x + w, y + h, paint); }
    private void r(Canvas canvas, float x, float y, float w, float h, int color) { paint.setColor(color); r(canvas, x, y, w, h); }
    private void outline(Canvas canvas, float x, float y, float w, float h) { paint.setStyle(Paint.Style.STROKE); canvas.drawRect(x, y, x + w, y + h, paint); paint.setStyle(Paint.Style.FILL); }
    private void label(Canvas canvas, String value, float x, float y, float size, int color) { paint.setColor(color); paint.setTextSize(size); canvas.drawText(value, x, y + size, paint); }
}
