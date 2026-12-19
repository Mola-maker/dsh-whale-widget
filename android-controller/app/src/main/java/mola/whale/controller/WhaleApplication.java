package mola.whale.controller;

import android.app.Application;
import android.content.Context;
import rikka.sui.Sui;

public class WhaleApplication extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        Sui.init(getPackageName());
    }
}
