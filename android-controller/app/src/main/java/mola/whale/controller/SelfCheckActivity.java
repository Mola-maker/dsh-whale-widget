package mola.whale.controller;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class SelfCheckActivity extends Activity {
    static volatile SelfCheckActivity instance;
    private volatile int taps;
    private volatile String entered = "";
    private volatile boolean scrolled;

    @android.annotation.SuppressLint("SetTextI18n")
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState); instance = this;
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); int side = PixelUi.dp(this, 16); content.setPadding(side, side, side, side);
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setBackground(PixelUi.background()); scroll.addView(content); setContentView(scroll);
        PixelWhaleView whale = new PixelWhaleView(this); whale.setMood("working"); content.addView(whale, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PixelUi.dp(this, 110)));
        TextView title = PixelUi.text(this, "SELF_CHECK_TARGET", 22, PixelUi.TEXT); PixelUi.add(content, title);
        PixelButton tap = PixelUi.button(this, "SELF_CHECK_TAP", PixelUi.GREEN); tap.setOnClickListener(view -> { taps++; tap.flash(); }); PixelUi.add(content, tap, 8);
        EditText input = PixelUi.input(this, "SELF_CHECK_INPUT"); PixelUi.add(content, input, 8);
        input.addTextChangedListener(new TextWatcher() { @Override public void beforeTextChanged(CharSequence s,int a,int b,int c){} @Override public void onTextChanged(CharSequence s,int a,int b,int c){} @Override public void afterTextChanged(Editable s){entered=s.toString();} });
        for (int i = 0; i < 40; i++) { TextView row = PixelUi.text(this, "SELF_CHECK_ROW_" + i, 18, i % 2 == 0 ? PixelUi.TEXT : PixelUi.CYAN); row.setPadding(PixelUi.dp(this, 10), PixelUi.dp(this, 12), PixelUi.dp(this, 10), PixelUi.dp(this, 12)); row.setBackground(PixelUi.panel(this, i % 2 == 0 ? PixelUi.BORDER : PixelUi.BLUE)); PixelUi.add(content, row, 5); }
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> { if (y != oldY) scrolled = true; });
    }
    public int taps() { return taps; }
    public String entered() { return entered; }
    public boolean scrolled() { return scrolled; }
    @Override protected void onDestroy() { instance = null; super.onDestroy(); }
}
