package mola.whale.controller;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.ViewGroup;
import androidx.appcompat.widget.AppCompatButton;

public class PixelButton extends AppCompatButton {
    private int tone = PixelUi.BLUE;
    private float density;

    public PixelButton(Context context) { this(context, null); }
    public PixelButton(Context context, AttributeSet attrs) {
        super(context, attrs); density = getResources().getDisplayMetrics().density;
        setTypeface(android.graphics.Typeface.MONOSPACE); setAllCaps(false); setTextSize(14); setGravity(android.view.Gravity.CENTER);
        setMinHeight(Math.round(48 * density)); setPadding(Math.round(14 * density), Math.round(10 * density), Math.round(14 * density), Math.round(10 * density));
        setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{PixelUi.MUTED, PixelUi.TEXT}));
        setStateListAnimator(null); setTone(PixelUi.BLUE);
        setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public void setCompact() {
        setMinHeight(Math.round(36 * density)); setTextSize(12); setPadding(Math.round(9 * density), Math.round(5 * density), Math.round(9 * density), Math.round(5 * density));
    }

    public void setTone(int color) {
        tone = color; StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, new PixelDrawable(color, true, false));
        states.addState(new int[]{android.R.attr.state_focused}, new PixelDrawable(Color.WHITE, false, true));
        states.addState(new int[]{}, new PixelDrawable(color, false, false)); setBackground(states); invalidate();
    }

    @Override public void setPressed(boolean pressed) {
        if (isPressed() == pressed) { super.setPressed(pressed); return; }
        super.setPressed(pressed);
        animate().cancel(); animate().scaleX(pressed ? .975f : 1f).scaleY(pressed ? .975f : 1f).translationY(pressed ? 2 * density : 0).setDuration(pressed ? 55 : 110).start();
    }

    @Override public boolean performClick() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); return super.performClick();
    }

    public void flash() {
        animate().cancel(); animate().scaleX(1.035f).scaleY(1.035f).setDuration(90).withEndAction(() -> animate().scaleX(1).scaleY(1).setDuration(130).start()).start();
    }

    private class PixelDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;
        private final boolean pressed, focused;
        PixelDrawable(int color, boolean pressed, boolean focused) { this.color = color; this.pressed = pressed; this.focused = focused; }
        @Override public void draw(Canvas canvas) {
            RectF b = new RectF(getBounds()); float unit = density, corner = 3 * unit;
            paint.setStyle(Paint.Style.FILL); paint.setColor(pressed ? PixelUi.withAlpha(color, .30f) : PixelUi.PANEL_ALT);
            Path path = new Path(); path.moveTo(b.left + corner, b.top); path.lineTo(b.right - corner, b.top); path.lineTo(b.right - corner, b.top + corner); path.lineTo(b.right, b.top + corner);
            path.lineTo(b.right, b.bottom - corner); path.lineTo(b.right - corner, b.bottom - corner); path.lineTo(b.right - corner, b.bottom); path.lineTo(b.left + corner, b.bottom);
            path.lineTo(b.left + corner, b.bottom - corner); path.lineTo(b.left, b.bottom - corner); path.lineTo(b.left, b.top + corner); path.lineTo(b.left + corner, b.top + corner); path.close();
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth((focused ? 2 : 1) * unit); paint.setColor(isEnabled() ? color : PixelUi.BORDER); canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL); paint.setColor(PixelUi.withAlpha(color, pressed ? .9f : .45f));
            canvas.drawRect(b.left + corner * 2, b.top + unit, b.right - corner * 2, b.top + 2 * unit, paint);
            canvas.drawRect(b.left + unit, b.top + corner * 2, b.left + 2 * unit, b.bottom - corner * 2, paint);
            paint.setColor(PixelUi.withAlpha(color, .30f)); canvas.drawRect(b.left + corner, b.bottom - 3 * unit, b.right - corner, b.bottom - 2 * unit, paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
