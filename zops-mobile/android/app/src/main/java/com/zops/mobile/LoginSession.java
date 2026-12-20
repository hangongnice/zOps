package com.zops.mobile;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.FileOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

@CapacitorPlugin(name = "LoginSession")
public class LoginSession extends Plugin {
    private static final String ALIAS = "zops.login.v1";
    private static final int IV_BYTES = 12;

    private AtomicFile file() {
        return new AtomicFile(new File(getContext().getNoBackupFilesDir(), ALIAS));
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null || !create) return key;
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }

    // Changing the server, path or edition must invalidate the record before any request.
    private static byte[] scope(PluginCall call) throws Exception {
        URL base = new URL(call.getString("base", ""));
        String mode = call.getString("mode", "");
        if (!"https".equals(base.getProtocol()) || base.getUserInfo() != null ||
                base.getHost().isEmpty() || !mode.matches("personal|enterprise")) {
            throw new IllegalArgumentException();
        }
        return (mode + "\n" + base.toExternalForm()).getBytes(StandardCharsets.UTF_8);
    }

    @PluginMethod
    public synchronized void save(PluginCall call) {
        AtomicFile file = file();
        FileOutputStream out = null;
        try {
            JSObject data = new JSObject();
            for (String field : new String[]{"id", "username", "token"}) {
                String value = call.getString(field, "");
                if (value.isEmpty() || value.length() > 16384) throw new IllegalArgumentException();
                data.put(field, value);
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(scope(call));
            byte[] bytes = cipher.doFinal(data.toString().getBytes(StandardCharsets.UTF_8));
            if (cipher.getIV().length != IV_BYTES) throw new IllegalStateException();
            out = file.startWrite();
            out.write(cipher.getIV());
            out.write(bytes);
            file.finishWrite(out);
            call.resolve();
        } catch (Exception e) {
            if (out != null) file.failWrite(out);
            call.reject("无法在本机保存登录状态");
        }
    }

    @PluginMethod
    public synchronized void read(PluginCall call) {
        try {
            byte[] bytes = file().readFully();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, bytes, 0, IV_BYTES));
            cipher.updateAAD(scope(call));
            byte[] raw = cipher.doFinal(bytes, IV_BYTES, bytes.length - IV_BYTES);
            call.resolve(new JSObject(new String(raw, StandardCharsets.UTF_8)));
        } catch (Exception e) {
            call.reject("本机登录状态不可用，请重新登录");
        }
    }

    @PluginMethod
    public synchronized void clear(PluginCall call) {
        AtomicFile file = file();
        file.delete();
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            store.deleteEntry(ALIAS);
            call.resolve();
        } catch (Exception e) {
            if (file.getBaseFile().exists()) call.reject("本机登录状态清除失败");
            else call.resolve();
        }
    }
}
