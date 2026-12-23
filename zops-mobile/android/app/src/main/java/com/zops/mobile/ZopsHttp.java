package com.zops.mobile;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.net.HttpURLConnection;
import java.net.URL;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.annotation.ActivityCallback;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "ZopsHttp")
public class ZopsHttp extends Plugin {
    private final ExecutorService io = Executors.newFixedThreadPool(5);

    @PluginMethod
    public void request(PluginCall call) {
        io.execute(() -> send(call));
    }

    // Return raw JSON so 64-bit IDs can be preserved before JS parses the response.
    private void send(PluginCall call) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(call.getString("url", ""));
            if (!(url.getProtocol().equals("https") || url.getProtocol().equals("http"))
                    || url.getUserInfo() != null || !url.getPath().contains("/api/")) {
                call.reject("服务地址无效");
                return;
            }
            if (url.getProtocol().equals("http") && !android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted()) {
                call.reject("正式版仅支持 HTTPS，请修改服务地址");
                return;
            }
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(Math.min(120000, call.getInt("timeout", 20000)));
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json");
            String token = call.getString("token", "");
            if (!token.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + token);
            String method = call.getString("method","GET");
            if (!method.matches("GET|POST|PUT|DELETE")) { call.reject("不支持的请求方式"); return; }
            conn.setRequestMethod(method);
            String key=call.getString("key");
            if (key!=null && key.matches("[a-zA-Z0-9_-]{1,96}")) conn.setRequestProperty("Idempotency-Key",key);
            String body = call.getString("body");
            if (body != null) {
                boolean chunk=Boolean.TRUE.equals(call.getBoolean("binary", false));
                byte[] bytes = chunk?Base64.decode(body,Base64.NO_WRAP):body.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                String boundary = call.getString("boundary");
                if (boundary != null) {
                    if (!chunk || !"https".equals(url.getProtocol()) || !"POST".equals(method) ||
                        !url.getPath().endsWith("/api/llm/my/speech/transcribe") ||
                        !boundary.matches("[a-fA-F0-9-]{36}")) {
                        call.reject("语音请求无效");
                        return;
                    }
                    conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                } else {
                    conn.setRequestProperty("Content-Type", chunk ? "application/octet-stream" : "application/json; charset=utf-8");
                }
                try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            }
            int status = conn.getResponseCode();
            JSObject result = new JSObject();
            result.put("status", status);
            try (InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
                ByteArrayOutputStream os = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while (in != null && (n = in.read(buf)) != -1) {
                    if (os.size() + n > 8388608) { call.reject("响应过大，请缩小查询范围"); return; }
                    os.write(buf, 0, n);
                }
                result.put("text", os.toString("UTF-8"));
            }
            call.resolve(result);
        } catch (java.net.SocketTimeoutException e) {
            call.reject("连接超时，请检查网络");
        } catch (javax.net.ssl.SSLException e) {
            call.reject("无法建立可信的 HTTPS 连接，请核对服务地址和证书");
        } catch (Exception e) {
            call.reject("无法连接服务，请检查网络和地址");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @PluginMethod
    public void save(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, call.getString("name","download.bin"));
        startActivityForResult(call,intent,"destination");
    }

    @ActivityCallback
    private void destination(PluginCall call,ActivityResult result) {
        if (call == null) return;
        Intent intent=result.getData();
        Uri uri=intent==null?null:intent.getData();
        if (result.getResultCode()!=Activity.RESULT_OK || uri==null || !"content".equals(uri.getScheme())) {
            call.reject("已取消保存");
            return;
        }
        io.execute(()->{
            HttpURLConnection conn=null;
            try {
                URL url=new URL(call.getString("url",""));
                if (!url.getProtocol().matches("https?") || url.getUserInfo()!=null ||
                    !url.getPath().matches(".*/api/ops/files/download/[a-fA-F0-9-]{36}")) {
                    call.reject("下载地址无效");
                    return;
                }
                long size=Long.parseLong(call.getString("size","-1"));
                conn=(HttpURLConnection)url.openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(120000);
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setRequestProperty("Authorization","Bearer "+call.getString("token",""));
                if (size<0 || conn.getResponseCode()!=200 || conn.getContentType()==null ||
                        !conn.getContentType().startsWith("application/octet-stream")) {
                    call.reject("下载失败，请核对权限及下载有效期");
                    return;
                }
                long total=0;
                try (InputStream in=conn.getInputStream();
                     OutputStream out=getContext().getContentResolver().openOutputStream(uri,"w")) {
                    if(out==null)throw new java.io.IOException();
                    byte[] buffer=new byte[65536];
                    int n;
                    while((n=in.read(buffer))!=-1){
                        total+=n;
                        if(total>size || Thread.currentThread().isInterrupted())throw new java.io.IOException();
                        out.write(buffer,0,n);
                    }
                    if(total!=size)throw new java.io.IOException();
                }
                call.resolve();
            } catch(Exception e){call.reject("下载未完成，请检查本地文件，不要使用残缺内容");}
            finally {if(conn!=null)conn.disconnect();}
        });
    }

    @Override protected void handleOnDestroy() { io.shutdownNow(); }
}
