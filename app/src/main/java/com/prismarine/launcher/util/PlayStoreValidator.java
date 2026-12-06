package com.prismarine.launcher.util;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

public class PlayStoreValidator {
    private static final String MINECRAFT_PACKAGE_NAME = "com.mojang.minecraftpe";
    private static final String PLAY_STORE_INSTALLER = "com.android.vending";

    public static boolean isMinecraftFromPlayStore(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            try {
                pm.getPackageInfo(MINECRAFT_PACKAGE_NAME, 0);
            } catch (PackageManager.NameNotFoundException e) {
                return false;
            }
            String installer;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    installer = pm.getInstallSourceInfo(MINECRAFT_PACKAGE_NAME).getInstallingPackageName();
                } catch (PackageManager.NameNotFoundException e) {
                    return false;
                }
            } else {
                installer = pm.getInstallerPackageName(MINECRAFT_PACKAGE_NAME);
            }
            return PLAY_STORE_INSTALLER.equals(installer);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isMinecraftInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(MINECRAFT_PACKAGE_NAME, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    public static boolean isLicenseVerified(Context context) {
        return isMinecraftFromPlayStore(context);
    }
}
