package com.meureprodutor.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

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
    public void stop(PluginCall call) {
        PlaybackService s = PlaybackService.inst;
        if (s != null) s.stopFg();
        call.resolve();
    }
}
