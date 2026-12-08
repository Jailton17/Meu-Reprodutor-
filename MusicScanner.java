package com.meureprodutor.app;

import android.Manifest;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@CapacitorPlugin(
    name = "MusicScanner",
    permissions = {
        @Permission(alias = "audio", strings = { "android.permission.READ_MEDIA_AUDIO" }),
        @Permission(alias = "storage", strings = { Manifest.permission.READ_EXTERNAL_STORAGE })
    }
)
public class MusicScanner extends Plugin {

    private static final Pattern AUD = Pattern.compile(
        ".*\\.(mp3|m4a|aac|ogg|oga|opus|wav|flac|wma)$", Pattern.CASE_INSENSITIVE);

    private String alias() {
        return Build.VERSION.SDK_INT >= 33 ? "audio" : "storage";
    }

    private boolean granted() {
        return getPermissionState(alias()) == PermissionState.GRANTED;
    }

    @PluginMethod
    public void checkPermissions(PluginCall call) {
        JSObject o = new JSObject();
        o.put("music", getPermissionState(alias()).toString());
        call.resolve(o);
    }

    @PluginMethod
    public void requestPermissions(PluginCall call) {
        if (granted()) { checkPermissions(call); return; }
        requestPermissionForAlias(alias(), call, "permDone");
    }

    @PermissionCallback
    private void permDone(PluginCall call) {
        if ("scan".equals(call.getMethodName())) {
            if (granted()) doScan(call); else call.reject("permission");
        } else {
            checkPermissions(call);
        }
    }

    @PluginMethod
    public void scan(PluginCall call) {
        if (!granted()) { requestPermissionForAlias(alias(), call, "permDone"); return; }
        doScan(call);
    }

    private void doScan(PluginCall call) {
        JSArray files = new JSArray();
        Set<String> seen = new HashSet<>();
        try {
            Uri u = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            String[] pr = {
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM
            };
            String sel = MediaStore.Audio.Media.IS_RINGTONE + "=0 AND "
                + MediaStore.Audio.Media.IS_NOTIFICATION + "=0 AND "
                + MediaStore.Audio.Media.IS_ALARM + "=0 AND "
                + MediaStore.Audio.Media.DURATION + ">=30000";
            try (Cursor q = getContext().getContentResolver().query(
                    u, pr, sel, null, MediaStore.Audio.Media.DATE_ADDED + " ASC")) {
                while (q != null && q.moveToNext()) {
                    String path = q.getString(3);
                    if (path == null) continue;
                    JSObject o = new JSObject();
                    o.put("id", q.getLong(0));
                    o.put("name", q.getString(1));
                    o.put("size", q.getLong(2));
                    o.put("path", path);
                    o.put("title", q.getString(4));
                    o.put("artist", q.getString(5));
                    o.put("album", q.getString(6));
                    files.put(o);
                    seen.add(path);
                }
            }
        } catch (Exception e) { }

        // Músicas recém-baixadas que o Android ainda não registrou
        List<String> novos = new ArrayList<>();
        try {
            walk(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), 0, seen, files, novos);
            walk(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), 0, seen, files, novos);
            if (!novos.isEmpty()) {
                MediaScannerConnection.scanFile(getContext(), novos.toArray(new String[0]), null, null);
            }
        } catch (Exception e) { }

        JSObject r = new JSObject();
        r.put("files", files);
        call.resolve(r);
    }

    private void walk(File d, int dep, Set<String> seen, JSArray out, List<String> novos) {
        File[] fs = d == null ? null : d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) {
                if (dep < 3 && !f.getName().startsWith(".")) walk(f, dep + 1, seen, out, novos);
                continue;
            }
            String p = f.getAbsolutePath();
            if (seen.contains(p) || !AUD.matcher(f.getName()).matches() || f.length() < 100000) continue;
            JSObject o = new JSObject();
            o.put("name", f.getName());
            o.put("size", f.length());
            o.put("path", p);
            out.put(o);
            seen.add(p);
            novos.add(p);
        }
    }

    @PluginMethod
    public void cover(PluginCall call) {
        String path = call.getString("path");
        JSObject r = new JSObject();
        if (path == null) { call.resolve(r); return; }
        try {
            File dir = new File(getContext().getCacheDir(), "covers");
            dir.mkdirs();
            File out = new File(dir, Integer.toHexString(path.hashCode()) + "_" + new File(path).length() + ".jpg");
            if (!out.exists()) {
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                try {
                    m.setDataSource(path);
                    byte[] b = m.getEmbeddedPicture();
                    if (b == null) { call.resolve(r); return; }
                    try (FileOutputStream fo = new FileOutputStream(out)) { fo.write(b); }
                } finally {
                    m.release();
                }
            }
            r.put("path", out.getAbsolutePath());
        } catch (Exception e) { }
        call.resolve(r);
    }
}
