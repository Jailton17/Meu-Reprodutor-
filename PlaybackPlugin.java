package com.meureprodutor.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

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

    /** O app envia as próximas músicas, para o serviço continuar sozinho se o app for fechado. */
    @PluginMethod
    public void setQueue(PluginCall call) {
        try {
            JSArray arr = call.getArray("items");
            List<PlaybackService.Track> l = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String path = o.optString("path", "");
                    if (path.isEmpty()) continue;
                    PlaybackService.Track t = new PlaybackService.Track();
                    t.path = path;
                    t.title = o.optString("t", "");
                    t.artist = o.optString("a", "");
                    t.key = o.optString("k", "");
                    l.add(t);
                }
            }
            PlaybackService.queue = l;
            Boolean r = call.getBoolean("rep", false);
            PlaybackService.queueRep = r != null && r;
            call.resolve();
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    /** O app reaberto pergunta se o serviço está tocando sozinho (e onde). */
    @PluginMethod
    public void nativeState(PluginCall call) {
        PlaybackService s = PlaybackService.inst;
        if (s == null) {
            JSObject o = new JSObject();
            o.put("active", false);
            call.resolve(o);
        } else {
            call.resolve(s.nativeState());
        }
    }

    /** O app reaberto assume a reprodução de volta. */
    @PluginMethod
    public void takeBack(PluginCall call) {
        PlaybackService s = PlaybackService.inst;
        if (s != null) s.takeBack();
        call.resolve();
    }
            }
