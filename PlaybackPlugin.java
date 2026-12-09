package com.meureprodutor.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.ArrayList;

import org.json.JSONObject;

@CapacitorPlugin(name = "Playback")
public class PlaybackPlugin extends Plugin {
    static PlaybackPlugin instance;

    @Override
    public void load() {
        instance = this;
    }

    static void emit(String action, long pos) {
        PlaybackPlugin p = instance;
        if (p == null) return;
        JSObject o = new JSObject();
        o.put("action", action);
        o.put("pos", pos);
        p.notifyListeners("action", o);
    }

    @PluginMethod
    public void update(PluginCall call) {
        try {
            if (call.hasOption("art")) {
                String a = call.getString("art", "");
                Bitmap b = null;
                if (a != null && !a.isEmpty()) {
                    int k = a.indexOf(',');
                    String raw = k >= 0 ? a.substring(k + 1) : a;
                    byte[] d = Base64.decode(raw, Base64.DEFAULT);
                    b = BitmapFactory.decodeByteArray(d, 0, d.length);
                }
                PlaybackService.art = b;
            }
            Intent i = new Intent(getContext(), PlaybackService.class);
            i.setAction(PlaybackService.A_UPDATE);
            i.putExtra("title", call.getString("title", ""));
            i.putExtra("artist", call.getString("artist", ""));
            i.putExtra("playing", call.getBoolean("playing", false));
            i.putExtra("pos", (long) call.getInt("pos", 0));
            i.putExtra("dur", (long) call.getInt("dur", 0));
            i.putExtra("speed", call.getFloat("speed", 1f));
            PlaybackService s = PlaybackService.inst;
            if (s != null) {
                s.handle(i);
            } else {
                ContextCompat.startForegroundService(getContext(), i);
            }
            call.resolve();
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void queue(PluginCall call) {
        try {
            JSArray arr = call.getArray("items");
            ArrayList<PlaybackService.Track> l = new ArrayList<PlaybackService.Track>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    l.add(new PlaybackService.Track(
                            o.optString("path", ""),
                            o.optString("title", ""),
                            o.optString("artist", ""),
                            o.optString("key", "")));
                }
            }
            PlaybackService.queue = l;
            PlaybackService.repeat = call.getBoolean("repeat", false);
            PlaybackService s = PlaybackService.inst;
            if (s != null) s.ensurePre();
            call.resolve();
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void prewarm(PluginCall call) {
        PlaybackService s = PlaybackService.inst;
        if (s != null) s.prewarm(call.getBoolean("on", false));
        call.resolve();
    }

    @PluginMethod
    public void sync(PluginCall call) {
        JSObject o = new JSObject();
        final PlaybackService s = PlaybackService.inst;
        if (s != null && s.nativeMode) {
            o.put("active", true);
            o.put("key", s.nativeKey());
            o.put("pos", s.nativePos());
            o.put("playing", s.nativePlaying());
            if (call.getBoolean("release", false)) {
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        s.releaseNative();
                    }
                });
            }
        } else {
            o.put("active", false);
        }
        call.resolve(o);
    }

    @PluginMethod
    public void diag(PluginCall call) {
        JSObject o = new JSObject();
        android.content.SharedPreferences sp = getContext().getSharedPreferences("diag", android.content.Context.MODE_PRIVATE);
        o.put("log", sp.getString("log", ""));
        o.put("queue", PlaybackService.queue == null ? 0 : PlaybackService.queue.size());
        if (call.getBoolean("clear", false)) sp.edit().remove("log").commit();
        call.resolve(o);
    }

    @PluginMethod
    public void stop(PluginCall call) {
        PlaybackService s = PlaybackService.inst;
        if (s != null) s.stopFg();
        call.resolve();
    }
}
