package com.prismarine.launcher;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

public class App extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        if (Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("L");
    }
}
