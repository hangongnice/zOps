package com.zops.mobile;

import android.app.Activity;
import android.content.Intent;
import android.speech.RecognizerIntent;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name="AssistantBridge")
public class AssistantBridge extends Plugin {
    private final ExecutorService workers=Executors.newCachedThreadPool();
    private volatile HttpURLConnection active;
    private String subscription;

    @PluginMethod public void saveText(PluginCall call){
        String text=call.getString("text","");
        if(text.isEmpty()){call.reject("暂无可导出的内容");return;}
        Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("text/markdown")
            .putExtra(Intent.EXTRA_TITLE,call.getString("name","zOps.md"));
        try{startActivityForResult(call,picker,"saveMarkdown");}
        catch(RuntimeException e){call.reject("系统文件选择器不可用");}
    }
    @ActivityCallback private void saveMarkdown(PluginCall call,ActivityResult result){
        if(call==null)return;
        Intent intent=result.getData();
        if(result.getResultCode()!=Activity.RESULT_OK||intent==null||intent.getData()==null
                ||!"content".equals(intent.getData().getScheme())){call.reject("已取消保存");return;}
        workers.execute(()->{
            try{
                try(java.io.OutputStream os=getContext().getContentResolver().openOutputStream(intent.getData(),"w")){
                    if(os==null)throw new java.io.IOException();
                    os.write(call.getString("text","").getBytes(StandardCharsets.UTF_8));
                }
                call.resolve();
            }catch(Exception e){call.reject("导出未完成，请检查文件");}
        });
    }

    @PluginMethod public void hasDictation(PluginCall call) {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        JSObject result = new JSObject();
        result.put("available", intent.resolveActivity(getContext().getPackageManager()) != null);
        call.resolve(result);
    }

    @PluginMethod public void dictate(PluginCall call) {
        Intent intent=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1)
            .putExtra(RecognizerIntent.EXTRA_PROMPT,"描述运维问题");
        try { startActivityForResult(call,intent,"transcript"); }
        catch (RuntimeException unavailable) { call.reject("系统未提供语音识别，可使用输入法语音输入"); }
    }

    @ActivityCallback private void transcript(PluginCall call,ActivityResult result){
        if(call==null)return;
        Intent data=result.getData();
        if(result.getResultCode()!=Activity.RESULT_OK||data==null){call.resolve(new JSObject());return;}
        ArrayList<String> words=data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if(words==null||words.isEmpty()){call.reject("未识别到语音");return;}
        JSObject value=new JSObject();
        value.put("text",words.get(0));
        call.resolve(value);
    }

    @PluginMethod public synchronized void listen(PluginCall call){
        String key=call.getString("key","");
        try{
            URL url=new URL(call.getString("url",""));
            if(!url.getProtocol().matches("https?") || url.getUserInfo()!=null ||
                !url.getPath().matches("(/[a-zA-Z0-9_-]+)*/api/agent/sessions/[0-9]+/stream") ||
                url.getQuery()==null || !url.getQuery().matches("ticket=[^&]+")) {
                call.reject("无效的会话地址");return;
            }
            HttpURLConnection conn=(HttpURLConnection)url.openConnection();
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(65000);
            conn.setRequestProperty("Accept","text/event-stream");
            disconnect();
            active=conn;
            subscription=key;
            workers.execute(()->read(conn,key));
            call.resolve();
        }catch(Exception e){call.reject("实时连接不可用");}
    }

    private void event(String key,String event,String data,String id){
        JSObject obj=new JSObject();
        obj.put("key",key);
        obj.put("type",event);
        obj.put("data",data);
        obj.put("id",id);
        notifyListeners("stream",obj);
    }
    private void read(HttpURLConnection conn,String key){
        try{
            if(conn!=active||conn.getResponseCode()!=200||conn.getContentType()==null||
               !conn.getContentType().startsWith("text/event-stream"))return;
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(conn.getInputStream(),StandardCharsets.UTF_8))){
                String line,type="",id="";
                StringBuilder data=new StringBuilder();
                while(active==conn&&(line=reader.readLine())!=null){
                    if(line.isEmpty()){
                        if(!type.isEmpty()&&data.length()>0&&!type.equals("Reasoning"))event(key,type,data.toString(),id);
                        type=id="";
                        data.setLength(0);
                    }else if(line.startsWith("event:"))type=line.substring(6).trim();
                    else if(line.startsWith("id:"))id=line.substring(3).trim();
                    else if(line.startsWith("data:")){
                        if(data.length()+line.length()>2097152)break;
                        if(data.length()>0)data.append('\n');
                        data.append(line.substring(5));
                    }
                }
            }
        }catch(Exception ignored){ /* UI falls back to session snapshots. */ }
        finally{
            conn.disconnect();
            synchronized(this){if(active==conn){active=null;event(key,"Disconnected","","");}}
        }
    }
    private void disconnect(){
        HttpURLConnection old=active;
        active=null;
        if(old!=null)workers.execute(old::disconnect);
    }
    @PluginMethod public synchronized void stop(PluginCall call){
        if(call.getString("key","").equals(subscription))disconnect();
        call.resolve();
    }
    @Override protected synchronized void handleOnDestroy(){disconnect();workers.shutdownNow();}
}
