package com.zops.mobile;

import android.os.Build;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;
import androidx.lifecycle.Lifecycle;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name="TouchFeedback")
public class TouchFeedback extends Plugin {
    private long lastTouch;

    @PluginMethod public void touch(PluginCall call) {
        String kind = call.getString("kind");
        if (!"select".equals(kind) && !"confirm".equals(kind)) {
            call.resolve();
            return;
        }
        var activity = getActivity();
        activity.runOnUiThread(() -> {
            try {
                long now = SystemClock.uptimeMillis();
                if (now - lastTouch < 80 || !activity.hasWindowFocus()
                        || activity.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) return;
                View view = getBridge().getWebView();
                if (view == null || !view.isShown()) return;
                lastTouch = now;
                int effect = HapticFeedbackConstants.CLOCK_TICK;
                if ("confirm".equals(kind)) effect = Build.VERSION.SDK_INT >= 30
                        ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY;
                view.performHapticFeedback(effect);
            } catch (RuntimeException ignored) {
                // Device feedback is optional and must not interrupt the action.
            } finally {
                call.resolve();
            }
        });
    }
}
