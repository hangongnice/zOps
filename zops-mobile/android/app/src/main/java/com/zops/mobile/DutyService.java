package com.zops.mobile;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.getcapacitor.JSObject;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class DutyService extends Service {
    private static final String DUTY="zops_duty", INBOX="zops_inbox";
    private static final int ONGOING=210, ALERT=211;
    // Credentials live only in this process. A restarted service cannot revive a previous account.
    private static volatile Subscription current;
    private static volatile DutyService instance;
    private static int generation;
    private int started;
    private static final class Subscription {
        final URL url;
        final String token;
        long last, lastSuccessAt, recoveredAt;
        int failures;
        Subscription(URL url, String token, long last) { this.url=url; this.token=token; this.last=last; }
    }
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean queued=new AtomicBoolean();
    static boolean notificationsAllowed(Context context){
        if(!NotificationManagerCompat.from(context).areNotificationsEnabled())return false;
        if(Build.VERSION.SDK_INT<26)return true;
        NotificationChannel channel=context.getSystemService(NotificationManager.class).getNotificationChannel(INBOX);
        return channel==null||channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    static synchronized JSObject state(Context context){
        Subscription s=current;
        JSObject result=new JSObject();
        result.put("enabled",s!=null);
        result.put("notificationsAllowed",notificationsAllowed(context));
        result.put("lastSuccessAt",s==null?0:s.lastSuccessAt);
        result.put("failures",s==null?0:s.failures);
        result.put("recoveredAt",s==null?0:s.recoveredAt);
        return result;
    }

    static synchronized void start(Context context,URL url,String token,long last) {
        current=new Subscription(url,token,last);
        Intent intent=new Intent(context,DutyService.class).putExtra("generation",++generation);
        try {
            if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent);
            else context.startService(intent);
        } catch(RuntimeException e){ current=null;throw e; }
    }
    static synchronized void end(Context c){
        current=null;
        instance=null;
        c.getSystemService(NotificationManager.class).cancel(ALERT);
        c.stopService(new Intent(c,DutyService.class));
    }
    static void poke(){
        DutyService s=instance;
        if(s!=null && current!=null && !s.timer.isShutdown() && s.queued.compareAndSet(false,true)){
            try { s.timer.execute(()->{try{s.poll();}finally{s.queued.set(false);}}); }
            catch(java.util.concurrent.RejectedExecutionException ignored){s.queued.set(false);}
        }
    }
    private NotificationCompat.Builder card(String channel,String title,String text){
        PendingIntent enter=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this,channel)
            .setSmallIcon(R.drawable.ic_duty).setContentTitle(title).setContentText(text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(enter);
    }
    @Override public void onCreate(){
        super.onCreate();
        NotificationManager manager=getSystemService(NotificationManager.class);
        if(Build.VERSION.SDK_INT>=26){
            manager.createNotificationChannel(new NotificationChannel(DUTY,"值班状态",NotificationManager.IMPORTANCE_LOW));
            manager.createNotificationChannel(new NotificationChannel(INBOX,"新消息提醒",NotificationManager.IMPORTANCE_DEFAULT));
        }
        timer.scheduleWithFixedDelay(this::poll,60,60,TimeUnit.SECONDS);
    }
    private android.app.Notification ongoing(String text){
        PendingIntent stop=PendingIntent.getService(this,started,new Intent(this,DutyService.class)
            .setAction("STOP_DUTY").putExtra("generation",started),PendingIntent.FLAG_IMMUTABLE);
        return card(DUTY,"zOps 正在值班",text).setOnlyAlertOnce(true)
            .setOngoing(true).addAction(0,"结束值班",stop).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        synchronized(DutyService.class){
            if(current==null)stopSelfResult(startId);
            else if(intent!=null&&intent.getIntExtra("generation",-1)==generation){
                if("STOP_DUTY".equals(intent.getAction()))end(this);
                else{
                    started=generation;
                    instance=this;
                    startForeground(ONGOING,ongoing("正在检查未读消息，点此返回工作区"));
                    poke();
                }
            }
        }
        return START_NOT_STICKY;
    }
    private void poll(){
        Subscription s=current;
        if(s==null||instance!=this)return;
        HttpURLConnection conn=null;
        boolean checked=false;
        try{
            conn=(HttpURLConnection)s.url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Authorization","Bearer "+s.token);
            int code=conn.getResponseCode();
            if(code==401||code==403){expire(s);return;}
            if(code!=200)return;
            StringBuilder buf=new StringBuilder();
            try(BufferedReader r=new BufferedReader(new InputStreamReader(conn.getInputStream(),StandardCharsets.UTF_8))){
                char[] block=new char[4096];int n;
                while((n=r.read(block))!=-1){if(buf.length()+n>1048576)return;buf.append(block,0,n);}
            }
            JSONObject json=new JSONObject(buf.toString());
            if(json.optInt("code")==401||json.optInt("code")==403){expire(s);return;}
            if(json.getInt("code")!=0)return;
            JSONArray list=s.url.getPath().endsWith("/page")
                ? json.getJSONObject("data").getJSONArray("items") : json.getJSONArray("data");
            long top=list.length()==0?0:list.getJSONObject(0).getLong("id");
            synchronized(DutyService.class){
                if(current!=s||instance!=this)return;
                NotificationManager manager=getSystemService(NotificationManager.class);
                if(top==0)manager.cancel(ALERT);
                if(top>s.last&&notificationsAllowed(this)){
                    manager.notify(ALERT,card(INBOX,"zOps 有新消息","请打开待办查看详情").setAutoCancel(true).build());
                    s.last=top;
                }
                checked=true;
            }
        }catch(Exception ignored){ /* Retry on the next tick without logging credentials or payloads. */ }
        finally{
            if(conn!=null)conn.disconnect();
            report(s,checked);
        }
    }
    private void report(Subscription s, boolean checked){
        synchronized(DutyService.class){
            if(current!=s||instance!=this)return;
            if(checked){
                s.lastSuccessAt=System.currentTimeMillis();
                if(s.failures==0)return;
                s.recoveredAt=s.lastSuccessAt;
                s.failures=0;
            }else if(++s.failures>1)return;
            try{
                getSystemService(NotificationManager.class).notify(ONGOING,
                    ongoing(checked?"已恢复核对未读消息":"未读消息核对失败，将自动重试"));
            }catch(RuntimeException ignored){ /* Revoked notifications must not stop future checks. */ }
        }
    }
    private void expire(Subscription s){
        synchronized(DutyService.class){if(current==s)end(this);}
    }
    @Override public void onDestroy(){
        synchronized(DutyService.class){
            // A restart can enqueue the next subscription before the previous service is destroyed.
            if(instance==this){
                instance=null;
                if(started==generation){
                    current=null;
                    getSystemService(NotificationManager.class).cancel(ALERT);
                }
            }
        }
        timer.shutdownNow();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent i){return null;}
}
