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
        super.onCreate(state);
        // The native client uses bearer auth, never cookies left by a prior installation.
        CookieHandler.setDefault(null);
    }
}
