package com.zops.mobile;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;
import java.net.CookieHandler;

public class MainActivity extends BridgeActivity {
    @Override
    protected void onCreate(Bundle state) {
        registerPlugin(ZopsHttp.class);
        registerPlugin(LoginSession.class);
        registerPlugin(Duty.class);
        registerPlugin(AssistantBridge.class);
        registerPlugin(AppUpdates.class);
        registerPlugin(TouchFeedback.class);
        super.onCreate(state);
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            getBridge().getWebView().getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        // The native client uses bearer auth, never cookies left by a prior installation.
        CookieHandler.setDefault(null);
    }
}
