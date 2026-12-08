package com.meureprodutor.app;

import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebView;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        PlaybackService.uiAlive = true;
        registerPlugin(MusicScanner.class);
        registerPlugin(PlaybackPlugin.class);
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        keepAlive();
    }

    @Override
    public void onStop() {
        super.onStop();
        keepAlive();
    }

    @Override
    protected void onDestroy() {
        // Janela fechada de verdade (deslizou nos recentes ou saiu do app):
        // o serviço assume a música de onde ela parou.
        if (isFinishing()) {
            PlaybackService.uiAlive = false;
            try {
                if (getBridge() != null) {
                    WebView w = getBridge().getWebView();
                    if (w != null) w.loadUrl("about:blank");
                }
            } catch (Exception e) {
            }
            PlaybackService s = PlaybackService.inst;
            if (s != null) s.startNative();
        }
        super.onDestroy();
    }

    private void keepAlive() {
        try {
            if (getBridge() != null) {
                WebView w = getBridge().getWebView();
                if (w != null) {
                    w.onResume();
                    w.resumeTimers();
                }
            }
        } catch (Exception e) {
        }
    }
}
