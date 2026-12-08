package com.microsoft.xal.browser;

import java.util.Locale;

/**
 * V0.0.120: pengganti BrowserSelectionResult milik Minecraft (API publik sama).
 * Dipasangkan dengan BrowserSelector pengganti yang selalu memilih WebView (WK).
 */
public class BrowserSelectionResult {
    public final BrowserInfo m_defaultBrowserInfo;
    public final String m_notes;
    public final boolean m_useCustomTabs;

    static class BrowserInfo {
        public final String packageName;
        public final int versionCode;
        public final String versionName;

        public BrowserInfo(String str, int i, String str2) {
            this.packageName = str;
            this.versionCode = i;
            this.versionName = str2;
        }
    }

    public BrowserSelectionResult(BrowserInfo browserInfo, String str, boolean z) {
        this.m_defaultBrowserInfo = browserInfo;
        this.m_notes = str;
        this.m_useCustomTabs = z;
    }

    @Override
    public String toString() {
        return String.format(Locale.US, "%s-%s-%s::%s", this.m_useCustomTabs ? "CT" : "WK",
                this.m_defaultBrowserInfo.packageName, this.m_notes, this.m_defaultBrowserInfo.versionName);
    }

    public String packageName() {
        return this.m_useCustomTabs ? this.m_defaultBrowserInfo.packageName : null;
    }
}
