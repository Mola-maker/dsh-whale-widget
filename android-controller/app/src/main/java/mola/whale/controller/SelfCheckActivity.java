package mola.whale.controller;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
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
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(30, 30, 30, 30);
        ScrollView scroll = new ScrollView(this); scroll.addView(content); setContentView(scroll);
        TextView title = new TextView(this); title.setText("SELF_CHECK_TARGET"); title.setTextSize(22); content.addView(title);
        Button tap = new Button(this); tap.setText("SELF_CHECK_TAP"); tap.setOnClickListener(view -> taps++); content.addView(tap);
        EditText input = new EditText(this); input.setHint("SELF_CHECK_INPUT"); input.setSingleLine(true); content.addView(input);
        input.addTextChangedListener(new TextWatcher() { @Override public void beforeTextChanged(CharSequence s,int a,int b,int c){} @Override public void onTextChanged(CharSequence s,int a,int b,int c){} @Override public void afterTextChanged(Editable s){entered=s.toString();} });
        for (int i = 0; i < 40; i++) { TextView row = new TextView(this); row.setText("SELF_CHECK_ROW_" + i); row.setTextSize(18); row.setPadding(10, 25, 10, 25); content.addView(row); }
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> { if (y != oldY) scrolled = true; });
    }
    public int taps() { return taps; }
    public String entered() { return entered; }
    public boolean scrolled() { return scrolled; }
    @Override protected void onDestroy() { instance = null; super.onDestroy(); }
}
