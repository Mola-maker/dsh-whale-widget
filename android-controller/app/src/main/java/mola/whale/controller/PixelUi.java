package mola.whale.controller;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

public class PixelUi {
    public static final int BACKGROUND = Color.rgb(4, 11, 19), PANEL = Color.rgb(13, 23, 36), PANEL_ALT = Color.rgb(8, 19, 31);
    public static final int TEXT = Color.rgb(230, 237, 243), MUTED = Color.rgb(139, 148, 158), BORDER = Color.rgb(48, 54, 61);
    public static final int BLUE = Color.rgb(88, 166, 255), GREEN = Color.rgb(63, 185, 80), CYAN = Color.rgb(57, 197, 207), RED = Color.rgb(255, 123, 114), YELLOW = Color.rgb(227, 179, 65), PURPLE = Color.rgb(163, 113, 247);

    public static int withAlpha(int color, float alpha) { return Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color), Color.blue(color)); }
    public static int dp(Context context, float value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    public static GradientDrawable background() {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Color.rgb(7, 17, 31), BACKGROUND, Color.rgb(2, 8, 16)}); return drawable;
    }

    public static TextView text(Context context, String value, int size, int color) {
        TextView view = new TextView(context); view.setText(value); view.setTextSize(size); view.setTextColor(color); view.setTypeface(Typeface.MONOSPACE);
        view.setLineSpacing(dp(context, 3), 1.05f); view.setPadding(0, dp(context, 5), 0, dp(context, 5)); return view;
    }
    public static TextView title(Context context, String kicker, String title) {
        TextView view = text(context, kicker + "\n" + title, 22, TEXT); view.setPadding(0, dp(context, 8), 0, dp(context, 10)); return view;
    }
    public static PixelButton button(Context context, String value, int tone) { PixelButton view = new PixelButton(context); view.setText(value); view.setTone(tone); return view; }
    public static EditText input(Context context, String hint) {
        EditText view = new EditText(context); view.setHint(hint); view.setTextColor(TEXT); view.setHintTextColor(MUTED); view.setTypeface(Typeface.MONOSPACE); view.setTextSize(14); view.setSingleLine(true);
        view.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8)); view.setBackground(panel(context, BORDER)); return view;
    }
    public static GradientDrawable panel(Context context, int tint) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(PANEL_ALT); drawable.setStroke(dp(context, 1), tint); drawable.setCornerRadius(0); return drawable;
    }
    public static LinearLayout card(Context context, String heading, int tint) {
        LinearLayout card = new LinearLayout(context); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 14)); card.setBackground(panel(context, tint));
        if (heading != null) { TextView title = text(context, heading, 12, tint); title.setLetterSpacing(.08f); card.addView(title); }
        return card;
    }
    public static LinearLayout row(Context context) { LinearLayout row = new LinearLayout(context); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); return row; }
    public static void add(LinearLayout parent, View child) { add(parent, child, 0); }
    public static void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); params.topMargin = dp(parent.getContext(), top); parent.addView(child, params);
    }
    public static void addRow(LinearLayout parent, View left, View right) {
        LinearLayout row = row(parent.getContext());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); params.rightMargin = dp(parent.getContext(), 5); row.addView(left, params);
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); second.leftMargin = dp(parent.getContext(), 5); row.addView(right, second); add(parent, row, 8);
    }
}
