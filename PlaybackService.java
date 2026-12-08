package com.meureprodutor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import com.getcapacitor.JSObject;

import java.util.ArrayList;
import java.util.List;

public class PlaybackService extends Service {
    static final String CH = "meu_reprodutor_playback";
    static final int NID = 4711;
    static final String A_UPDATE = "com.meureprodutor.app.UPDATE";
    static final String A_PLAY = "com.meureprodutor.app.PLAY";
    static final String A_PAUSE = "com.meureprodutor.app.PAUSE";
    static final String A_NEXT = "com.meureprodutor.app.NEXT";
    static final String A_PREV = "com.meureprodutor.app.PREV";
    static final String A_STOP = "com.meureprodutor.app.STOP";

    /** Uma música da fila que o serviço toca sozinho quando o app é fechado. */
    static class Track {
        String path = "";
        String title = "";
        String artist = "";
        String key = "";
    }

    static PlaybackService inst;
    static volatile Bitmap art;
    /** Fila enviada pelo app (a primeira é a música atual). */
    static volatile List<Track> queue = new ArrayList<>();
    static volatile boolean queueRep = false;
    /** true enquanto a tela do app está aberta. */
    static volatile boolean uiAlive = false;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaSession session;
    private boolean fg = false;
    private String title = "";
    private String artist = "";
    private volatile boolean playing = false;
    private long pos = 0;
    private long dur = 0;
    private float speed = 1f;
    private long updAt = 0;

    // ---- reprodução nativa (quando o app foi fechado) ----
    private volatile boolean nativeMode = false;
    private volatile Track curTrack = null;
    private MediaPlayer mp;
    private volatile boolean mpReady = false;
    private List<Track> nq = new ArrayList<>();
    private int ni = 0;
    private boolean nrep = false;
    private int errs = 0;
    private AudioManager am;
    private boolean resumeOnFocus = false;
    private boolean noisyReg = false;

    private final AudioManager.OnAudioFocusChangeListener focusL = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int c) {
            if (!nativeMode || mp == null) return;
            if (c == AudioManager.AUDIOFOCUS_LOSS) {
                resumeOnFocus = false;
                nPause();
            } else if (c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                resumeOnFocus = playing;
                nPause();
            } else if (c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                try { mp.setVolume(0.3f, 0.3f); } catch (Exception e) { }
            } else if (c == AudioManager.AUDIOFOCUS_GAIN) {
                try { mp.setVolume(1f, 1f); } catch (Exception e) { }
                if (resumeOnFocus) {
                    resumeOnFocus = false;
                    nPlay();
                }
            }
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (nativeMode) nPause();
        }
    };

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CH, "Reprodução", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
        session = new MediaSession(this, "MeuReprodutor");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (nativeMode) nPlay(); else PlaybackPlugin.emit("play", 0); }
            @Override public void onPause() { if (nativeMode) nPause(); else PlaybackPlugin.emit("pause", 0); }
            @Override public void onStop() { if (nativeMode) nPause(); else PlaybackPlugin.emit("pause", 0); }
            @Override public void onSkipToNext() { if (nativeMode) nNext(); else PlaybackPlugin.emit("next", 0); }
            @Override public void onSkipToPrevious() { if (nativeMode) nPrev(); else PlaybackPlugin.emit("prev", 0); }
            @Override public void onSeekTo(long p) { if (nativeMode) nSeek(p); else PlaybackPlugin.emit("seek", p); }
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
        else if (A_PLAY.equals(a)) { if (nativeMode) nPlay(); else PlaybackPlugin.emit("play", 0); }
        else if (A_PAUSE.equals(a)) { if (nativeMode) nPause(); else PlaybackPlugin.emit("pause", 0); }
        else if (A_NEXT.equals(a)) { if (nativeMode) nNext(); else PlaybackPlugin.emit("next", 0); }
        else if (A_PREV.equals(a)) { if (nativeMode) nPrev(); else PlaybackPlugin.emit("prev", 0); }
        return START_NOT_STICKY;
    }

    void handle(Intent i) {
        // Enquanto o serviço toca sozinho, o app (WebView) não manda no estado.
        if (nativeMode) return;
        title = i.getStringExtra("title");
        if (title == null) title = "";
        artist = i.getStringExtra("artist");
        if (artist == null) artist = "";
        playing = i.getBooleanExtra("playing", false);
        pos = i.getLongExtra("pos", 0L);
        dur = i.getLongExtra("dur", 0L);
        speed = i.getFloatExtra("speed", 1f);
        updAt = SystemClock.elapsedRealtime();
        refresh();
    }

    // =====================================================================
    //  Reprodução nativa
    // =====================================================================

    /** Chamado quando o app é fechado: o serviço continua a música de onde parou. */
    void startNative() {
        if (nativeMode || uiAlive || !playing) return;
        List<Track> q = queue;
        if (q == null || q.isEmpty()) return;
        long p = pos + (long) ((SystemClock.elapsedRealtime() - updAt) * speed);
        if (p < 0) p = 0;
        nq = new ArrayList<>(q);
        nrep = queueRep;
        errs = 0;
        nativeMode = true;
        registerNoisy();
        playIndex(0, p);
    }

    /** O app foi reaberto e vai assumir de novo: para o player nativo. */
    void takeBack() {
        nativeMode = false;
        main.post(new Runnable() {
            @Override public void run() {
                releasePlayer();
                abandonFocus();
                unregisterNoisy();
            }
        });
    }

    /** Estado para o app saber de onde continuar. */
    JSObject nativeState() {
        JSObject o = new JSObject();
        boolean a = nativeMode;
        o.put("active", a);
        if (a) {
            Track t = curTrack;
            o.put("key", t == null ? "" : t.key);
            o.put("playing", playing);
            long p = pos;
            MediaPlayer m = mp;
            try {
                if (m != null && mpReady) p = m.getCurrentPosition();
            } catch (Exception e) { }
            o.put("pos", p);
        }
        return o;
    }

    private void playIndex(int i, final long seekMs) {
        releasePlayer();
        if (i < 0 || i >= nq.size()) {
            stopFg();
            return;
        }
        ni = i;
        Track t = nq.get(i);
        curTrack = t;
        title = t.title == null ? "" : t.title;
        artist = t.artist == null ? "" : t.artist;
        pos = seekMs;
        dur = 0;
        playing = true;
        mpReady = false;
        if (i > 0) art = loadArt(t.path);
        requestFocus();
        try {
            final MediaPlayer m = new MediaPlayer();
            mp = m;
            m.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            m.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            m.setDataSource(t.path);
            m.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer x) {
                    if (!nativeMode || mp != x) return;
                    mpReady = true;
                    errs = 0;
                    try {
                        if (seekMs > 0) x.seekTo((int) seekMs);
                        if (playing) {
                            x.start();
                            applySpeed(x);
                        }
                        dur = x.getDuration();
                    } catch (Exception e) { }
                    refresh();
                }
            });
            m.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer x) {
                    if (!nativeMode || mp != x) return;
                    onNativeComplete();
                }
            });
            m.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer x, int what, int extra) {
                    if (!nativeMode || mp != x) return true;
                    onNativeError();
                    return true;
                }
            });
            m.prepareAsync();
        } catch (Exception e) {
            onNativeError();
            return;
        }
        refresh();
    }

    private void onNativeComplete() {
        if (nrep) playIndex(ni, 0);
        else playIndex((ni + 1) % nq.size(), 0);
    }

    private void onNativeError() {
        errs++;
        if (errs >= nq.size()) {
            stopFg();
            return;
        }
        playIndex((ni + 1) % nq.size(), 0);
    }

    private void nPlay() {
        if (!nativeMode) return;
        requestFocus();
        playing = true;
        try {
            if (mp != null && mpReady && !mp.isPlaying()) {
                mp.start();
                applySpeed(mp);
            }
        } catch (Exception e) { }
        registerNoisy();
        refresh();
    }

    private void nPause() {
        if (!nativeMode) return;
        playing = false;
        try {
            if (mp != null && mpReady && mp.isPlaying()) mp.pause();
        } catch (Exception e) { }
        refresh();
    }

    private void nNext() {
        if (!nativeMode || nq.isEmpty()) return;
        playing = true;
        playIndex((ni + 1) % nq.size(), 0);
    }

    private void nPrev() {
        if (!nativeMode || nq.isEmpty()) return;
        long p = 0;
        try {
            if (mp != null && mpReady) p = mp.getCurrentPosition();
        } catch (Exception e) { }
        playing = true;
        if (p > 3000) playIndex(ni, 0);
        else playIndex((ni - 1 + nq.size()) % nq.size(), 0);
    }

    private void nSeek(long p) {
        if (!nativeMode) return;
        try {
            if (mp != null && mpReady) mp.seekTo((int) p);
        } catch (Exception e) { }
        pos = p;
        refresh();
    }

    private void applySpeed(MediaPlayer m) {
        if (Build.VERSION.SDK_INT >= 23 && speed != 1f) {
            try {
                PlaybackParams pp = new PlaybackParams();
                pp.setSpeed(speed);
                m.setPlaybackParams(pp);
            } catch (Exception e) { }
        }
    }

    private void releasePlayer() {
        MediaPlayer m = mp;
        mp = null;
        mpReady = false;
        if (m != null) {
            try { m.release(); } catch (Exception e) { }
        }
    }

    @SuppressWarnings("deprecation")
    private void requestFocus() {
        try {
            am.requestAudioFocus(focusL, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        } catch (Exception e) { }
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        try {
            am.abandonAudioFocus(focusL);
        } catch (Exception e) { }
    }

    private void registerNoisy() {
        if (noisyReg) return;
        try {
            registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            noisyReg = true;
        } catch (Exception e) { }
    }

    private void unregisterNoisy() {
        if (!noisyReg) return;
        try {
            unregisterReceiver(noisy);
        } catch (Exception e) { }
        noisyReg = false;
    }

    private Bitmap loadArt(String path) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(path);
            byte[] b = m.getEmbeddedPicture();
            if (b == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(b, 0, b.length, o);
            int s = 1;
            while (o.outWidth / s > 1024) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            return BitmapFactory.decodeByteArray(b, 0, b.length, o);
        } catch (Exception e) {
            return null;
        } finally {
            try { m.release(); } catch (Exception e) { }
        }
    }

    // =====================================================================
    //  Notificação / MediaSession
    // =====================================================================

    private void refresh() {
        if (nativeMode && mp != null && mpReady) {
            try {
                pos = mp.getCurrentPosition();
                int d = mp.getDuration();
                if (d > 0) dur = d;
            } catch (Exception e) { }
        }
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
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(new Runnable() {
                @Override public void run() { stopFg(); }
            });
            return;
        }
        nativeMode = false;
        releasePlayer();
        abandonFocus();
        unregisterNoisy();
        queue = new ArrayList<>();
        playing = false;
        fg = false;
        art = null;
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (nativeMode) {
            // já está tocando sozinho: não faz nada
        } else if (playing && queue != null && !queue.isEmpty()) {
            // Reserva: se a tela não passou a vez ao serviço, passa agora.
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!nativeMode && inst == PlaybackService.this) startNative();
                }
            }, 1200);
        } else {
            stopFg();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        inst = null;
        nativeMode = false;
        releasePlayer();
        abandonFocus();
        unregisterNoisy();
        try {
            session.setActive(false);
            
