package com.zops.mobile;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.activity.result.ActivityResult;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name="AppUpdates")
public class AppUpdates extends Plugin {
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private static final String CHANNEL="/assets/zops-updates/android/";
    private static final int FLAGS=Build.VERSION.SDK_INT>=28 ?
            PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    private Release latest;

    private static class Release {
        final String name,hash,notes;
        final long version,size;
        final URL url;
        Release(URL index, JSONObject json, String packageName) throws Exception {
            name=json.getString("versionName");
            version=json.getLong("versionCode");
            hash=json.getString("sha256");
            size=json.getLong("bytes");
            notes=json.optString("notes","");
            if(!packageName.equals(json.getString("packageName"))||!name.matches("[0-9]+\\.[0-9]+\\.[0-9]+")
                    ||version<1||version>Integer.MAX_VALUE||size<1||size>160L*1024*1024
                    ||!hash.matches("[0-9a-fA-F]{64}")||notes.length()>4096)
                throw new IOException("manifest");
            url=new URL(index,"zOps-"+name+".apk");
        }
    }

    private static URL index(String origin) throws Exception {
        URL url=new URL(origin);
        boolean local="127.0.0.1".equals(url.getHost())&&"http".equals(url.getProtocol())
                &&android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted();
        if((!local&&!"https".equals(url.getProtocol()))||url.getHost().isEmpty()||url.getUserInfo()!=null
                ||url.getQuery()!=null||url.getRef()!=null||!url.getPath().matches("/?"))throw new IOException();
        // This host sets a long cache lifetime for /assets/. Only the versioned APK is immutable.
        return new URL(url,CHANNEL+"latest.json?t="+System.currentTimeMillis());
    }

    private static HttpURLConnection connect(URL url,long offset,long size) throws IOException {
        HttpURLConnection c=(HttpURLConnection)url.openConnection();
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Cache-Control","no-cache");
        c.setRequestProperty("Accept-Encoding","identity");
        if(offset>0)c.setRequestProperty("Range","bytes="+offset+"-");
        try{
            int status=c.getResponseCode();
            if(status==200)return c;
            if(offset>0&&(status==206||status==416)){
                String range="bytes "+offset+"-"+(size-1)+"/"+size;
                if(status==206&&range.equals(c.getHeaderField("Content-Range")))return c;
                c.disconnect();
                return connect(url,0,size);
            }
            throw new IOException();
        }catch(IOException e){c.disconnect();throw e;}
    }
    private PackageInfo installed() throws Exception {
        return getContext().getPackageManager().getPackageInfo(getContext().getPackageName(),FLAGS);
    }
    private static long version(PackageInfo info){
        return Build.VERSION.SDK_INT>=28 ? info.getLongVersionCode(): info.versionCode;
    }
    private static Signature[] signers(PackageInfo info){
        return Build.VERSION.SDK_INT>=28 ? info.signingInfo.getApkContentsSigners() : info.signatures;
    }
    private File cache(){return new File(getContext().getCacheDir(),"zops-update.apk");}

    private File partial(Release r){
        return new File(getContext().getCacheDir(),"zops-update-"+r.hash+".part");
    }

    @PluginMethod public void check(PluginCall call){
        io.execute(()->{
            latest=null;
            try{
                URL source=index(call.getString("origin",""));
                HttpURLConnection c=connect(source,0,0);
                ByteArrayOutputStream output=new ByteArrayOutputStream();
                try(InputStream in=c.getInputStream()){
                    byte[] buf=new byte[4096];
                    int n;
                    while((n=in.read(buf))!=-1){
                        if(output.size()+n>32768)throw new IOException();
                        output.write(buf,0,n);
                    }
                }finally{c.disconnect();}
                PackageInfo current=installed();
                Release r=new Release(source,new JSONObject(output.toString("UTF-8")),current.packageName);
                JSObject info=new JSObject();
                info.put("current",current.versionName);
                info.put("available",r.version>version(current));
                File part=partial(r);
                File[] old=getContext().getCacheDir().listFiles((dir,name)->name.matches("zops-update-[a-fA-F0-9]{64}[.]part"));
                if(old!=null)for(File file:old)if(!file.equals(part)||r.version<=version(current))file.delete();
                if(r.version>version(current)){
                    info.put("version",r.name);
                    info.put("bytes",r.size);
                    info.put("notes",r.notes);
                    info.put("sha256",r.hash);
                    if(part.length()>0&&part.length()<r.size)info.put("resumeBytes",part.length());
                    latest=r;
                }else cache().delete();
                call.resolve(info);
            }catch(Exception e){call.reject("未获取到有效的更新清单，请检查服务地址、网络和更新源。");}
        });
    }

    private void verify(File file,Release r) throws Exception {
        if(file.length()!=r.size)throw new IOException();
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(file)){
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))!=-1)digest.update(buf,0,n);
        }
        StringBuilder hash=new StringBuilder();
        for(byte b:digest.digest())hash.append(String.format("%02x",b&255));
        if(!r.hash.equalsIgnoreCase(hash.toString()))throw new IOException();
        PackageInfo local=installed();
        PackageInfo apk=getContext().getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(),FLAGS);
        if(apk==null||!local.packageName.equals(apk.packageName)||!r.name.equals(apk.versionName)
                ||version(apk)!=r.version||r.version<=version(local))throw new IOException();
        if(apk.applicationInfo==null||((getContext().getApplicationInfo().flags&ApplicationInfo.FLAG_DEBUGGABLE)==0
                &&(apk.applicationInfo.flags&ApplicationInfo.FLAG_DEBUGGABLE)!=0))throw new IOException();
        Signature[] expected=signers(local);
        if(expected==null||expected.length==0||!Arrays.equals(expected,signers(apk)))throw new IOException();
    }

    private void fetch(File file,Release r)throws IOException{
        long offset=file.length();
        if(offset>=r.size)offset=0;
        HttpURLConnection c=connect(r.url,offset,r.size);
        try(InputStream in=c.getInputStream();
            OutputStream out=new FileOutputStream(file,c.getResponseCode()==206)){
            long total=c.getResponseCode()==206?offset:0;
            int previous=-1;
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))!=-1){
                total+=n;
                if(total>r.size||Thread.currentThread().isInterrupted())throw new IOException();
                out.write(buf,0,n);
                int percent=(int)(total*100/r.size);
                if(percent!=previous){
                    previous=percent;
                    JSObject event=new JSObject();event.put("percent",percent);
                    notifyListeners("progress",event);
                }
            }
            if(total!=r.size)throw new IOException();
        }finally{c.disconnect();}
    }

    @PluginMethod public void install(PluginCall call){
        io.execute(()->{
            Release r=latest;
            if(r==null||!r.hash.equals(call.getString("sha256"))){call.reject("版本信息已变化，请重新检查");return;}
            File file=cache();
            try{
                if(file.exists()){
                    try{verify(file,r);}
                    catch(Exception stale){if(!file.delete())throw new IOException();}
                }
                if(!file.exists()){
                    File part=partial(r);
                    try{fetch(part,r);}
                    catch(IOException interrupted){
                        if(part.length()>0&&part.length()<r.size){
                            call.reject("下载中断，已保留进度。请检查网络后重试。");
                            return;
                        }
                        part.delete();
                        throw interrupted;
                    }
                    if(!part.renameTo(file))throw new IOException();
                    verify(file,r);
                }
            }catch(Exception e){
                file.delete();
                call.reject("更新包下载或校验失败，原版本未修改。请重新检查更新。");
                return;
            }
            getActivity().runOnUiThread(()->launch(call,file));
        });
    }

    private void launch(PluginCall call,File file){
        try{
            if(Build.VERSION.SDK_INT>=26&&!getContext().getPackageManager().canRequestPackageInstalls()){
                Intent permissions=new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+getContext().getPackageName()));
                startActivityForResult(call,permissions,"onPermission");
                return;
            }
            Uri uri=FileProvider.getUriForFile(getContext(),getContext().getPackageName()+".fileprovider",file);
            Intent intent=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getActivity().startActivity(intent);
            call.resolve();
        }catch(Exception e){call.reject("系统无法打开安装界面，请检查本应用的安装权限。");}
    }

    @ActivityCallback private void onPermission(PluginCall call,ActivityResult ignored){
        if(call==null)return;
        if(Build.VERSION.SDK_INT>=26&&!getContext().getPackageManager().canRequestPackageInstalls()){
            call.reject("未允许此来源安装应用。更新包已保留，稍后可继续。");return;
        }
        install(call);
    }
    @Override protected void handleOnDestroy(){io.shutdownNow();}
}
