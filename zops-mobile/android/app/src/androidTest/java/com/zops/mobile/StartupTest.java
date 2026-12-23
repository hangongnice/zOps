package com.zops.mobile;

import android.content.pm.ApplicationInfo;
import android.security.NetworkSecurityPolicy;
import android.webkit.WebSettings;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class StartupTest {
    @Test public void startsWithExpectedNetworkPolicyAndLocalWebView() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                assertEquals("com.zops.mobile", activity.getPackageName());
                boolean debug = (activity.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
                assertEquals(debug, NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted());
                var settings = activity.getBridge().getWebView().getSettings();
                assertEquals(debug ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW : WebSettings.MIXED_CONTENT_NEVER_ALLOW,
                    settings.getMixedContentMode());
            });
            var mounted = new CountDownLatch(1);
            for (int i = 0; i < 50; i++) {
                scenario.onActivity(activity -> activity.getBridge().getWebView().evaluateJavascript(
                    "location.origin === 'https://localhost' && !!document.querySelector('#app[data-v-app]')",
                    result -> { if ("true".equals(result)) mounted.countDown(); }));
                if (mounted.await(200, TimeUnit.MILLISECONDS)) return;
            }
            fail("Vue did not mount in the local WebView");
        }
    }
}
