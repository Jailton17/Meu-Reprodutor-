package com.meureprodutor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

public class PlaybackService extends Service {
    static final String CH = "meu_reprodutor_playback";
    static final int NID = 4711;
    static final String A_UPDATE = "com.meureprodutor.app.UPDATE";
    static final String A_PLAY = "com.meureprodutor.app.PLAY";
    static final String A_PAUSE = "com.meureprodutor.app.PAUSE";
    static final String A_NEXT = "com.meureprodutor.app.NEXT";
    static final String A_PREV = "com.meureprodutor.app.PREV";
    static final String A_STOP = "com.meureprodutor.app.STOP";

    static PlaybackService inst;
    static volatile Bitmap art;

    private MediaSession session;
    private boolean fg = false;
    private String title = "";
    private String artist = "";
    private boolean playing = false;
    private long pos = 0;
    private long dur = 0;
    private float speed = 1f;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CH, "Reprodução", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
        session = new MediaSession(this, "MeuReprodutor");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { PlaybackPlugin.emit("play", 0); }
            @Override public void onPause() { PlaybackPlugin.emit("pause", 0); }
            @Override public void onStop() { PlaybackPlugin.emit("pause", 0); }
            @Override public void onSkipToNext() { PlaybackPlugin.emit("next", 0); }
            @Override public void onSkipToPrevious() { PlaybackPlugin.emit("prev", 0); }
            @Override public void onSeekTo(long p) { PlaybackPlugin.emit("seek", p); }
        });
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i == null || i.getAction() == null) {
            return START_NOT_STICKY;
        }
        String a = i.getAction();
        if (A_UPDATE.equals(a)) handle(i);
        else if (A_STOP.equals(a)) stopFg();
        else if (A_PLAY.equals(a)) PlaybackPlugin.emit("play", 0);
        else if (A_PAUSE.equals(a)) PlaybackPlugin.emit("pause", 0);
        else if (A_NEXT.equals(a)) PlaybackPlugin.emit("next", 0);
        else if (A_PREV.equals(a)) PlaybackPlugin.emit("prev", 0);
        return START_NOT_STICKY;
    }

    void handle(Intent i) {
        title = i.getStringExtra("title");
        if (title == null) title = "";
        artist = i.getStringExtra("artist");
        if (artist == null) artist = "";
        playing = i.getBooleanExtra("playing", false);
        pos = i.getLongExtra("pos", 0L);
        dur = i.getLongExtra("dur", 0L);
        speed = i.getFloatExtra("speed", 1f);
        refresh();
    }

    private void refresh() {
        Bitmap b = art;
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
        if (b != null) {
            mb.putBitmap(MediaMetadata.METADATA_KEY_ART, b);
            mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, b);
            mb.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, b);
        }
        session.setMetadata(mb.build());

        long acts = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
        PlaybackState ps = new PlaybackState.Builder()
                .setActions(acts)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        pos, playing ? speed : 0f, SystemClock.elapsedRealtime())
                .build();
        session.setPlaybackState(ps);

        Notification n = buildNotification(b);
        if (!fg) {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NID, n);
            }
            fg = true;
        } else {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NID, n);
        }
    }

    private PendingIntent pi(String action) {
        Intent in = new Intent(this, PlaybackService.class).setAction(action);
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) f |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, 0, in, f);
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(Bitmap b) {
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) f |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 1, launch, f);

        nb.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(playing)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (b != null) nb.setLargeIcon(b);

        nb.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Anterior", pi(A_PREV)).build());
        if (playing) {
            nb.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, "Pausar", pi(A_PAUSE)).build());
        } else {
            nb.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_play, "Tocar", pi(A_PLAY)).build());
        }
        nb.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Próxima", pi(A_NEXT)).build());

        nb.setStyle(new Notification.MediaStyle()
                .setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2));
        return nb.build();
    }

    @SuppressWarnings("deprecation")
    void stopFg() {
        fg = false;
        art = null;
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        stopFg();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        inst = null;
        try {
            session.setActive(false);
            session.release();
        } catch (Exception e) {
        }
        super.onDestroy();
    }
}
