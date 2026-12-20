package com.zops.mobile;

import android.Manifest;
import android.os.Build;
import androidx.core.app.NotificationManagerCompat;
import com.getcapacitor.*;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.net.URL;

@CapacitorPlugin(name="Duty",permissions={
    @Permission(alias="notify",strings={ Manifest.permission.POST_NOTIFICATIONS })
})
public class Duty extends Plugin {
    @PluginMethod public void permission(PluginCall call){
        if(Build.VERSION.SDK_INT>=33 && getPermissionState("notify")!=PermissionState.GRANTED)
            requestPermissionForAlias("notify",call,"permissionResult");
        else permissionResult(call);
    }
    @PermissionCallback private void permissionResult(PluginCall call){
        if(NotificationManagerCompat.from(getContext()).areNotificationsEnabled())call.resolve();
        else call.reject("请在系统设置中允许 zOps 发送通知");
    }
    @PluginMethod public void enable(PluginCall call){
        try{
            URL url=new URL(call.getString("base","")+"/api/notifications/my?read=false&limit=1");
            String token=call.getString("token","");
            if(!url.getProtocol().matches("https?")||url.getUserInfo()!=null||token.isEmpty()||
                    !NotificationManagerCompat.from(getContext()).areNotificationsEnabled()){
                call.reject("请核对服务地址或通知权限");return;
            }
            DutyService.start(getContext(),url,token,Long.parseLong(call.getString("last","0")));
            call.resolve();
        }catch(Exception e){call.reject("无法开始值班，请在前台重新开启");}
    }
    @PluginMethod public void stop(PluginCall call){DutyService.end(getContext());call.resolve();}
    @PluginMethod public void poke(PluginCall call){DutyService.poke();call.resolve();}
    @PluginMethod public void state(PluginCall call){
        JSObject result=new JSObject();result.put("enabled",DutyService.enabled());call.resolve(result);
    }
    @Override protected void handleOnDestroy(){DutyService.end(getContext());}
}
