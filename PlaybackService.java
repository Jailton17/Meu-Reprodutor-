package com.meureprodutor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.FileInputStream;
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

    static final class Track {
        final String path, title, artist, key;
        Track(String p, String t, String a, String k) {
            path = p;
            title = t;
            artist = a;
            key = k;
        }
    }

    static PlaybackService inst;
    static volatile Bitmap art;
    static volatile List<Track> queue = new ArrayList<Track>();
    static volatile boolean repeat = false;

    private MediaSession session;
    private boolean fg = false;
    private String title = "";
    private String artist = "";
    private boolean playing = false;
    private long pos = 0;
    private long dur = 0;
    private float speed = 1f;
    private long updAt = 0;

    volatile boolean nativeMode = false;
    private MediaPlayer mp;
    private int qi = 0;
    private int errs = 0;
    private AudioManager am;

    /* Player "pré-aquecido": preparado em silêncio enquanto a janela está oculta,
       para assumir o som sem pausa quando a janela for fechada. */
    private MediaPlayer pre;
    private String prePath;
    private boolean preReady = false;
    private boolean armed = false;

    private final AudioManager.OnAudioFocusChangeListener focusL = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int c) {
            if (!nativeMode || mp == null) return;
            if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                nativeAct("pause", 0);
            }
        }
    };

    static void diag(android.content.Context c, String m) {
        try {
            android.content.SharedPreferences sp = c.getSharedPreferences("diag", android.content.Context.MODE_PRIVATE);
            String line = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + " " + m + "\n";
            String all = sp.getString("log", "") + line;
            if (all.length() > 3000) all = all.substring(all.length() - 3000);
            sp.edit().putString("log", all).commit();
        } catch (Exception e) {
        }
    }

    private void d(String m) {
        diag(this, m);
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        d("serviço criado");
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CH, "Reprodução", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
        session = new MediaSession(this, "MeuReprodutor");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { act("play", 0); }
            @Override public void onPause() { act("pause", 0); }
            @Override public void onStop() { act("pause", 0); }
            @Override public void onSkipToNext() { act("next", 0); }
            @Override public void onSkipToPrevious() { act("prev", 0); }
            @Override public void onSeekTo(long p) { act("seek", p); }
        });
        session.setActive(true);
    }

    private void act(String a, long p) {
        if (nativeMode) nativeAct(a, p);
        else PlaybackPlugin.emit(a, p);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i == null || i.getAction() == null) {
            return START_NOT_STICKY;
        }
        String a = i.getAction();
        if (A_UPDATE.equals(a)) handle(i);
        else if (A_STOP.equals(a)) stopFg();
        else if (A_PLAY.equals(a)) act("play", 0);
        else if (A_PAUSE.equals(a)) act("pause", 0);
        else if (A_NEXT.equals(a)) act("next", 0);
        else if (A_PREV.equals(a)) act("prev", 0);
        return START_NOT_STICKY;
    }

    synchronized void handle(Intent i) {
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
        ensurePre();
    }

    synchronized void prewarm(boolean on) {
        armed = on;
        if (on) ensurePre();
        else releasePre();
    }

    synchronized void ensurePre() {
        if (!armed || nativeMode || !playing) return;
        List<Track> q = queue;
        if (q == null || q.isEmpty()) return;
        final String path = q.get(0).path;
        if (path == null || path.isEmpty()) return;
        if (pre != null && path.equals(prePath)) return;
        releasePre();
        try {
            final MediaPlayer m = new MediaPlayer();
            pre = m;
            prePath = path;
            preReady = false;
            m.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            m.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            FileInputStream fis = new FileInputStream(path);
            try {
                m.setDataSource(fis.getFD());
            } finally {
                fis.close();
            }
            m.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer x) {
                    synchronized (PlaybackService.this) {
                        if (x == pre) preReady = true;
                    }
                }
            });
            m.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer x, int what, int extra) {
                    synchronized (PlaybackService.this) {
                        if (x == pre) releasePre();
                    }
                    return true;
                }
            });
            m.prepareAsync();
            d("player nativo pré-aquecido");
        } catch (Exception e) {
            d("erro ao pré-aquecer: " + e);
            releasePre();
        }
    }

    private synchronized void releasePre() {
        if (pre != null) {
            try {
                pre.setOnPreparedListener(null);
                pre.setOnErrorListener(null);
            } catch (Exception e) {
            }
            try {
                pre.release();
            } catch (Exception e) {
            }
            pre = null;
        }
        prePath = null;
        preReady = false;
    }

    /* Assume o som com o player já preparado. Retorna false se não houver um pronto. */
    private synchronized boolean adoptPre(long est) {
        List<Track> q = queue;
        if (pre == null || !preReady || q == null || q.isEmpty()
                || q.get(0).path == null || !q.get(0).path.equals(prePath)) {
            return false;
        }
        MediaPlayer m = pre;
        pre = null;
        prePath = null;
        preReady = false;
        try {
            Track t = q.get(0);
            releasePlayer();
            qi = 0;
            title = t.title;
            artist = t.artist;
            mp = m;
            m.setOnPreparedListener(null);
            m.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer x) {
                    onDone(x);
                }
            });
            m.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer x, int what, int extra) {
                    onErr(x);
                    return true;
                }
            });
            dur = m.getDuration();
            if (est > 0 && est < dur) m.seekTo((int) est);
            requestFocus();
            m.start();
            playing = true;
            speed = 1f;
            d("assumido sem pausa (player pré-aquecido)");
            refresh();
            if (art == null) art = loadArt(t.path);
            return true;
        } catch (Exception e) {
            d("erro ao usar player pré-aquecido: " + e);
            releasePlayer();
            return false;
        }
    }

    private synchronized void refresh() {
        if (nativeMode && mp != null) {
            try {
                pos = mp.getCurrentPosition();
                int d = mp.getDuration();
                if (d > 0) dur = d;
            } catch (Exception e) {
            }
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

    /* ===== Player nativo: assume quando a janela do app é fechada ===== */

    private Bitmap loadArt(String path) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(path);
            byte[] d = r.getEmbeddedPicture();
            if (d == null) return null;
            Bitmap b = BitmapFactory.decodeByteArray(d, 0, d.length);
            if (b != null && b.getWidth() > 600) {
                int h = b.getHeight() * 600 / b.getWidth();
                b = Bitmap.createScaledBitmap(b, 600, Math.max(h, 1), true);
            }
            return b;
        } catch (Exception e) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Exception e) {
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void requestFocus() {
        try {
            if (am == null) am = (AudioManager) getSystemService(AUDIO_SERVICE);
            am.requestAudioFocus(focusL, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        } catch (Exception e) {
        }
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        try {
            if (am != null) am.abandonAudioFocus(focusL);
        } catch (Exception e) {
        }
    }

    private void releasePlayer() {
        if (mp != null) {
            try {
                mp.setOnCompletionListener(null);
                mp.setOnErrorListener(null);
                mp.setOnPreparedListener(null);
                mp.stop();
            } catch (Exception e) {
            }
            try {
                mp.release();
            } catch (Exception e) {
            }
            mp = null;
        }
        abandonFocus();
    }

    private synchronized void startNative() {
        List<Track> q = queue;
        if (q == null || q.isEmpty() || q.get(0).path == null || q.get(0).path.isEmpty()) {
            d("fila vazia ou sem caminho: parando");
            stopFg();
            return;
        }
        long est = pos;
        if (playing) est = pos + (long) ((SystemClock.elapsedRealtime() - updAt) * speed);
        if (dur > 0 && est > dur - 500) est = 0;
        if (est < 0) est = 0;
        nativeMode = true;
        errs = 0;
        d("assumindo o som: posição=" + est + " ms");
        if (adoptPre(est)) return;
        playIndex(0, est);
    }

    private synchronized void playIndex(final int i, final long startMs) {
        List<Track> q = queue;
        if (q == null || i < 0 || i >= q.size()) {
            stopFg();
            return;
        }
        qi = i;
        Track t = q.get(i);
        releasePlayer();
        title = t.title;
        artist = t.artist;
        pos = startMs;
        dur = 0;
        art = loadArt(t.path);
        try {
            MediaPlayer m = new MediaPlayer();
            mp = m;
            m.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            m.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            FileInputStream fis = new FileInputStream(t.path);
            try {
                m.setDataSource(fis.getFD());
            } finally {
                fis.close();
            }
            m.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer x) {
                    onPrep(x, startMs);
                }
            });
            m.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer x) {
                    onDone(x);
                }
            });
            m.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer x, int what, int extra) {
                    onErr(x);
                    return true;
                }
            });
            m.prepareAsync();
            playing = false;
            refresh();
        } catch (Exception e) {
            d("erro ao abrir " + t.path + ": " + e);
            onErr(mp);
        }
    }

    private synchronized void onPrep(MediaPlayer x, long startMs) {
        if (x != mp || !nativeMode) return;
        try {
            errs = 0;
            dur = x.getDuration();
            if (startMs > 0 && startMs < dur) x.seekTo((int) startMs);
            requestFocus();
            x.start();
            playing = true;
            speed = 1f;
            d("tocando no player nativo: " + title);
            refresh();
        } catch (Exception e) {
            d("erro ao iniciar: " + e);
        }
    }

    private synchronized void onDone(MediaPlayer x) {
        if (x != mp || !nativeMode) return;
        List<Track> q = queue;
        if (q == null || q.isEmpty()) {
            stopFg();
            return;
        }
        if (repeat) playIndex(qi, 0);
        else playIndex((qi + 1) % q.size(), 0);
    }

    private synchronized void onErr(MediaPlayer x) {
        if (!nativeMode) return;
        if (x != null && x != mp) return;
        List<Track> q = queue;
        d("erro do player, tentativa " + errs);
        if (++errs > 5 || q == null || q.isEmpty()) {
            stopFg();
            return;
        }
        playIndex((qi + 1) % q.size(), 0);
    }

    private synchronized void nativeAct(String a, long p) {
        if (mp == null) return;
        try {
            if (a.equals("play")) {
                requestFocus();
                mp.start();
                playing = true;
            } else if (a.equals("pause")) {
                mp.pause();
                playing = false;
            } else if (a.equals("next")) {
                List<Track> q = queue;
                if (q != null && !q.isEmpty()) playIndex((qi + 1) % q.size(), 0);
                return;
            } else if (a.equals("prev")) {
                mp.seekTo(0);
            } else if (a.equals("seek")) {
                mp.seekTo((int) p);
            }
            refresh();
        } catch (Exception e) {
        }
    }

    synchronized String nativeKey() {
        List<Track> q = queue;
        return (q != null && qi >= 0 && qi < q.size()) ? q.get(qi).key : "";
    }

    synchronized long nativePos() {
        try {
            return mp != null ? mp.getCurrentPosition() : pos;
        } catch (Exception e) {
            return pos;
        }
    }

    synchronized boolean nativePlaying() {
        try {
            return mp != null && mp.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    synchronized void releaseNative() {
        releasePlayer();
        nativeMode = false;
        playing = false;
    }

    @SuppressWarnings("deprecation")
    synchronized void stopFg() {
        d("stopFg chamado");
        releasePre();
        armed = false;
        releasePlayer();
        nativeMode = false;
        fg = false;
        art = null;
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        List<Track> q = queue;
        d("janela fechada: tocando=" + playing + " fg=" + fg + " nativo=" + nativeMode
                + " fila=" + (q == null ? -1 : q.size())
                + (q != null && !q.isEmpty() ? " primeira=" + q.get(0).path : ""));
        if (!nativeMode) {
            if (playing && fg) {
                startNative();
            } else {
                d("não assumi: não estava tocando");
                stopFg();
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        d("serviço destruído");
        inst = null;
        releasePre();
        releasePlayer();
        try {
            session.setActive(false);
            session.release();
        } catch (Exception e) {
        }
        super.onDestroy();
    }
}
