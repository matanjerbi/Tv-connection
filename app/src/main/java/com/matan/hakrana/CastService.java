package com.matan.hakrana;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.drawable.Icon;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Keeps the movie available to the TV while the phone is locked, follows the playback, and is the remote on the lock screen. */
public class CastService extends Service {
    // Read by the screen
    static volatile CastService me;
    static volatile Tv nextTv;
    static volatile String title = "", tvName = "", state = "", error = "", nextTitle = "", note = "", movieKey = "";
    static volatile boolean seeking;
    static volatile long pos, dur, sent;
    static final List<Library.Movie> QUEUE = new CopyOnWriteArrayList<>();
    static final Deque<String> LOG = new ConcurrentLinkedDeque<>();

    private static final long GIVE_UP = 600_000;

    private final ScheduledExecutorService work = Executors.newSingleThreadScheduledExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicLong wanted = new AtomicLong(-1);
    private Tv tv;
    private MediaServer server;
    private ParcelFileDescriptor fd;
    private FileInputStream stream;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private MediaSession session;
    private VolumeProvider volume;
    private String mime;
    private long size, pendingSeek, idleSince, lastRel, lastMove, lastPoll, countedMs, playingMs;
    private boolean played, described, indexed = true;
    private String shownState = "";
    private long shownPos, shownAt;

    static void log(String s) {
        android.util.Log.i("hakrana", s);
        LOG.add(new java.text.SimpleDateFormat("HH:mm:ss ", Locale.ROOT).format(new Date()) + s);
        while (LOG.size() > 300) LOG.poll();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        me = this;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("cast", "הקרנה לטלוויזיה", NotificationManager.IMPORTANCE_LOW));
        cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hakrana:cast");
        wifi = getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hakrana:cast");
        cpu.acquire();
        wifi.acquire();
        session = new MediaSession(this, "hakrana");
        volume = new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 100, 20) {
            @Override public void onAdjustVolume(int d) { if (d != 0) CastService.this.volume(d * 2); }
            @Override public void onSetVolumeTo(int v) { command(() -> setCurrentVolume(tv.setVolume(v))); }
        };
        session.setPlaybackToRemote(volume);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (!state.equals("PLAYING")) toggle(); }
            @Override public void onPause() { if (state.equals("PLAYING")) toggle(); }
            @Override public void onStop() { end(); }
            @Override public void onSeekTo(long ms) { seek(ms / 1000); }
            @Override public void onRewind() { seek(pos - 30); }
            @Override public void onFastForward() { seek(pos + 30); }
            @Override public void onSkipToNext() { skip(); }
            @Override public void onCustomAction(String a, Bundle b) { act(a); }
        });
        session.setActive(true);
        work.scheduleWithFixedDelay(this::poll, 1, 1, TimeUnit.SECONDS);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && i.getAction() != null) {
            if (state.isEmpty()) stopSelf(); else act(i.getAction());
            return START_NOT_STICKY;
        }
        startForeground(1, notification());
        Tv target = nextTv;
        if (i == null || i.getData() == null || target == null) { stopSelf(); return START_NOT_STICKY; }
        Uri uri = i.getData();
        long from = i.getLongExtra("from", 0);
        reset(from);
        // Opened here, while the permission that came with the shared file is certainly valid
        ParcelFileDescriptor file = open(uri);
        work.execute(() -> begin(target, uri, file, from));
        return START_NOT_STICKY;
    }

    private void act(String a) {
        switch (a) {
            case "toggle": toggle(); break;
            case "back": seek(pos - 30); break;
            case "forward": seek(pos + 30); break;
            case "end": end(); break;
        }
    }

    private static void reset(long from) {
        state = "LOADING"; error = ""; note = ""; pos = from; dur = 0; sent = 0; seeking = false;
    }

    private ParcelFileDescriptor open(Uri uri) {
        try { return getContentResolver().openFileDescriptor(uri, "r"); } catch (Exception e) { log("open " + e); return null; }
    }

    private void begin(Tv target, Uri uri, ParcelFileDescriptor file, long from) {
        release();
        played = false; idleSince = 0; pendingSeek = 0; countedMs = 0;
        wanted.set(-1);
        tv = target;
        tvName = target.name;
        try {
            title = name(this, uri);
            if (file == null) throw new IOException("אי אפשר לפתוח את הקובץ");
            fd = file;
            size = file.getStatSize();
            if (size <= 0) throw new IOException("הקובץ לא שמור על הטלפון. צריך להוריד אותו קודם");
            movieKey = title + "|" + size;
            Library.prefs(this).edit().putString("lastMovie", uri.toString()).putString("lastTv", tv.location).putString("lastTvId", tv.id).apply();
            String ext = title.contains(".") ? title.substring(title.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
            if (!ext.matches("[a-z0-9]{2,4}")) ext = "mp4";
            mime = mime(ext, getContentResolver().getType(uri));
            stream = new FileInputStream(file.getFileDescriptor());
            server = new MediaServer(stream.getChannel(), size, mime, ext, CastService::log);
            dur = duration(file);
            indexed = indexed(file, dur);
            log("cast " + ext + " " + mime + " " + size + " " + dur + "s -> " + tv.name);
            session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, pretty(title))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, tv.name).putLong(MediaMetadata.METADATA_KEY_DURATION, dur * 1000).build());
            findNext();
            start(from);
            try { volume.setCurrentVolume(tv.volume()); } catch (IOException e) { log("volume " + e); }
        } catch (Exception e) { fail(e); }
        show();
    }

    private void start(long from) throws IOException {
        state = "LOADING"; error = ""; note = "";
        show();
        played = false; idleSince = 0; described = false; lastRel = 0; playingMs = 0;
        lastMove = lastPoll = SystemClock.elapsedRealtime();
        server.subs = Library.subtitles(this, movieKey);
        server.subsAsked = false;
        String host = tv.myAddress();
        tv.load(server.url(host), title, mime, size, dur, server.subs == null ? null : server.subsUrl(host));
        tv.play();
        pendingSeek = from;
        pos = from;
    }

    private void fail(Exception e) {
        log("error " + e + (e instanceof RuntimeException && e.getStackTrace().length > 0 ? " at " + e.getStackTrace()[0] : ""));
        String m = String.valueOf(e.getMessage());
        error = hebrew(m) ? m : e instanceof Tv.SoapError ? "הטלוויזיה סירבה: " + m : "אין תשובה מהטלוויזיה";
        state = "ERROR";
    }

    private static boolean hebrew(String s) { return s.matches("(?s).*[א-ת].*"); }

    private long idle() {
        if (idleSince == 0) idleSince = SystemClock.elapsedRealtime();
        return SystemClock.elapsedRealtime() - idleSince;
    }

    private void poll() {
        try {
            if (server == null || state.equals("ENDED")) { if (idle() > GIVE_UP) finish(); return; }
            sent = server.sent.get();
            String s = tv.state();
            if (!s.equals(state)) log("tv " + s);
            if (s.equals("PLAYING") || s.equals("PAUSED_PLAYBACK")) {
                played = true; idleSince = 0; error = "";
                if (pendingSeek > 0 && s.equals("PLAYING")) {
                    long to = pendingSeek;
                    pendingSeek = 0;
                    jump(to);
                } else if (pendingSeek == 0) {
                    follow(s.equals("PLAYING"));
                    if (!described) { described = true; log(tv.playbackInfo()); }
                }
                state = s;
                note = server.subs != null && !server.subsAsked && playingMs > 15_000 ? "הטלוויזיה לא ביקשה את הכתוביות" : "";
            } else if (s.equals("STOPPED") || s.equals("NO_MEDIA_PRESENT")) {
                if (played && dur > 0 && pos >= dur - 20) { ended(); return; }
                long idle = idle();
                if (played) state = "STOPPED";
                else if (idle > 20_000 && !state.equals("ERROR")) {
                    error = sent > 0 ? "הטלוויזיה קיבלה את הקובץ אבל לא מנגנת אותו. כנראה היא לא תומכת בפורמט"
                            : "הטלוויזיה לא הצליחה למשוך את הקובץ. בדוק ששניכם באותו Wi-Fi ושאין VPN";
                    state = "ERROR";
                }
                if (idle > GIVE_UP) finish();
            }
        } catch (Exception e) {
            // One lost answer is not a stop: the TV keeps pulling the movie by itself
            log("poll " + e);
            if (idle() > GIVE_UP) finish();
        }
        show();
    }

    // ---- what comes next ----

    private void ended() {
        log("ended");
        Library.prefs(this).edit().remove("pos|" + movieKey).putBoolean("seen|" + movieKey, true).apply();
        if (!playNext()) { idleSince = 0; state = "ENDED"; show(); }
    }

    private Library.Movie next() {
        return !QUEUE.isEmpty() ? QUEUE.get(0) : Library.prefs(this).getBoolean("autoNext", true) ? Library.nextEpisode(this, title, movieKey) : null;
    }

    private void findNext() { Library.Movie n = next(); nextTitle = n == null ? "" : pretty(n.name); }

    private boolean playNext() {
        Library.Movie n = next();
        if (n == null) return false;
        QUEUE.remove(n);
        reset(0);
        begin(tv, n.uri, open(n.uri), 0);
        return true;
    }

    // ---- position ----

    /** Takes the position from the TV, or keeps count here when the TV does not report one that moves. */
    private void follow(boolean playing) throws IOException {
        long[] p = tv.position();
        long now = SystemClock.elapsedRealtime();
        if (p[1] > 0) dur = p[1];
        if (playing) playingMs += now - lastPoll;
        // A jump that was asked for meanwhile already shows its own position
        if (wanted.get() < 0) {
            if (p[0] > 0 && p[0] != lastRel) { pos = p[0]; lastMove = now; }
            else if (playing && now - lastMove > 4000) countedMs += now - lastPoll;
            if (countedMs >= 1000) { pos += countedMs / 1000; countedMs %= 1000; }
        }
        lastRel = p[0];
        lastPoll = now;
        SharedPreferences.Editor e = Library.prefs(this).edit();
        if (pos < 60) e.remove("pos|" + movieKey);
        else if (dur > 0 && pos > dur - 180) e.remove("pos|" + movieKey).putBoolean("seen|" + movieKey, true);
        else e.putLong("pos|" + movieKey, pos).remove("seen|" + movieKey);
        e.apply();
    }

    private void jump(long to) throws IOException {
        long old = pos;
        seeking = true;
        pos = to;
        try {
            if (!tv.seek(to, server.requests::get, CastService::log)) {
                if (wanted.get() < 0) pos = old;
                throw new IOException(indexed ? "הטלוויזיה לא הסכימה לדלג. העתק את דוח התקלה" : "לקובץ הזה אין אינדקס, ולכן אי אפשר לדלג בו");
            }
        } finally { seeking = false; lastPoll = SystemClock.elapsedRealtime(); }
    }

    // ---- commands ----

    interface Action { void run() throws IOException; }

    private void command(Action a) {
        try {
            work.execute(() -> {
                try { if (server != null) a.run(); } catch (Exception e) {
                    log("command " + e);
                    String m = String.valueOf(e.getMessage());
                    ui.post(() -> android.widget.Toast.makeText(this, hebrew(m) ? m : "הטלוויזיה לא ביצעה את הפקודה", android.widget.Toast.LENGTH_LONG).show());
                }
                show();
            });
        } catch (RejectedExecutionException e) { /* already stopping */ }
    }

    void toggle() {
        command(() -> {
            if (state.equals("PLAYING")) { tv.pause(); state = "PAUSED_PLAYBACK"; }
            else if (state.equals("PAUSED_PLAYBACK")) { tv.play(); state = "PLAYING"; }
            else restart(state.equals("ENDED") ? 0 : pos);
        });
    }
    private void restart(long from) { try { start(from); } catch (IOException e) { fail(e); } }
    void seek(long to) {
        if (!state.equals("PLAYING") && !state.equals("PAUSED_PLAYBACK")) return;
        long t = Math.max(0, dur > 0 ? Math.min(to, dur - 5) : to);
        pos = t;
        // Several quick taps become one jump to the last place
        wanted.set(t);
        command(() -> { long w = wanted.getAndSet(-1); if (w >= 0) jump(w); });
    }
    void volume(int by) { command(() -> volume.setCurrentVolume(tv.changeVolume(by))); }
    void skip() { command(this::playNext); }
    void queueChanged() { command(this::findNext); }
    /** The TV reads subtitles only when a movie is opened, so it is opened again at the same place. */
    void subtitlesChanged() { command(() -> restart(pos)); }
    void end() {
        try { work.execute(() -> { try { if (server != null) tv.stop(); } catch (IOException e) { log("stop " + e); } finish(); }); }
        catch (RejectedExecutionException e) { /* already stopping */ }
    }

    // ---- lock screen ----

    private void show() {
        long now = SystemClock.elapsedRealtime();
        String s = state + "|" + title + "|" + nextTitle;
        long expected = shownPos + (state.equals("PLAYING") ? (now - shownAt) / 1000 : 0);
        if (state.isEmpty() || (s.equals(shownState) && Math.abs(expected - pos) <= 3)) return;
        boolean changed = !s.equals(shownState);
        shownState = s; shownPos = pos; shownAt = now;
        boolean playing = state.equals("PLAYING");
        PlaybackState.Builder b = new PlaybackState.Builder()
                .setState(playing ? PlaybackState.STATE_PLAYING : state.equals("LOADING") ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PAUSED, pos * 1000, playing ? 1 : 0)
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_STOP | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD
                        | (nextTitle.isEmpty() ? 0 : PlaybackState.ACTION_SKIP_TO_NEXT))
                .addCustomAction("back", "30 שניות אחורה", R.drawable.ic_back)
                .addCustomAction("forward", "30 שניות קדימה", R.drawable.ic_forward);
        session.setPlaybackState(b.build());
        if (changed) getSystemService(NotificationManager.class).notify(1, notification());
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        boolean playing = state.equals("PLAYING");
        return new Notification.Builder(this, "cast").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title.isEmpty() ? "מקרין לטלוויזיה" : pretty(title)).setContentText(tvName).setContentIntent(open).setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(button("back", "30 שניות אחורה", R.drawable.ic_back))
                .addAction(button("toggle", playing ? "השהה" : "המשך", playing ? R.drawable.ic_pause : R.drawable.ic_play))
                .addAction(button("forward", "30 שניות קדימה", R.drawable.ic_forward))
                .addAction(button("end", "סיים", R.drawable.ic_stop))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2)).build();
    }

    private Notification.Action button(String action, String label, int icon) {
        PendingIntent p = PendingIntent.getService(this, 0, new Intent(this, CastService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, p).build();
    }

    // ---- ending ----

    private void finish() { state = ""; stopSelf(); }

    private void release() {
        if (server != null) server.close();
        server = null;
        try { if (stream != null) stream.close(); if (fd != null) fd.close(); } catch (IOException e) { log("close " + e); }
        stream = null; fd = null;
    }

    @Override public void onDestroy() {
        me = null;
        state = "";
        QUEUE.clear();
        work.execute(this::release);
        work.shutdown();
        session.release();
        cpu.release();
        wifi.release();
    }

    // ---- the file ----

    private static long duration(ParcelFileDescriptor f) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getFileDescriptor());
            return Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) / 1000;
        } catch (RuntimeException e) { log("duration " + e); return 0; }
        finally { try { r.release(); } catch (Exception e) { log("release " + e); } }
    }

    /** Whether the file itself lets a player jump: a movie without an index can only be played from the start. */
    private static boolean indexed(ParcelFileDescriptor f, long dur) {
        if (dur < 60) return true;
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(f.getFileDescriptor());
            for (int i = 0; i < x.getTrackCount(); i++) {
                String m = x.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                log("track " + m);
                if (m != null && m.startsWith("video/")) x.selectTrack(i);
            }
            x.seekTo(dur * 500_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long at = x.getSampleTime() / 1_000_000;
            log("index: asked " + dur / 2 + "s, got " + at + "s");
            return Math.abs(at - dur / 2) < 60;
        } catch (IOException | RuntimeException e) { log("index " + e); return true; }
        finally { x.release(); }
    }

    static String pretty(String name) { return name.replaceAll("\\.[A-Za-z0-9]{2,4}$", "").replaceAll("[._]+", " ").trim(); }

    static String name(Context c, Uri u) {
        try (Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        } catch (RuntimeException e) { log("name " + e); }
        String s = u.getLastPathSegment();
        return s == null ? "סרט" : s;
    }

    static String mime(String ext, String given) {
        switch (ext) {
            case "mkv": return "video/x-matroska";
            case "avi": return "video/x-msvideo";
            case "mp4": case "m4v": return "video/mp4";
            case "mov": return "video/quicktime";
            case "ts": case "m2ts": case "mts": return "video/mp2t";
            case "webm": return "video/webm";
            default: return given != null && given.startsWith("video/") ? given : "video/mp4";
        }
    }
}
