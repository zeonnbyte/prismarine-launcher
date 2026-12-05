package com.prismarine.launcher;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;

public class LauncherActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(48, 48, 48, 48);

        TextView info = new TextView(this);
        info.setTextSize(16);
        Button play = new Button(this);
        play.setText("Mulai Minecraft");

        try {
            String v = getPackageManager().getPackageInfo(MinecraftLoader.MC_PKG, 0).versionName;
            info.setText("Minecraft terdeteksi: " + v + "\nABI: " + MinecraftLoader.abi());
        } catch (Exception e) {
            info.setText("Minecraft asli belum terinstal.\nInstal dulu dari Play Store.");
            play.setEnabled(false);
        }

        play.setOnClickListener(v -> {
            try {
                MinecraftLoader.addNativePath(getClassLoader(), MinecraftLoader.extract(this));
                startActivity(new Intent(this, GameActivity.class));
            } catch (Exception e) {
                Toast.makeText(this, "Gagal: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        root.addView(info);
        root.addView(play);
        setContentView(root);
    }
}
