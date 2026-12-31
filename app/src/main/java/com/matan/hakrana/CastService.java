package com.matan.hakrana;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Keeps the movie available to the TV while the phone is locked, and follows the playback. */
public class CastService extends Service {
    // Read by the screen
    static volatile CastService me;
    static volatile Tv nextTv;
    static volatile String title = "", tvName = "", state = "", error = "";
    static volatile long pos, dur, sent;
    static final Deque<String> LOG = new ConcurrentLinkedDeque<>();

    private static final long GIVE_UP = 600_000;

    private final ScheduledExecutorService work = Executors.newSingleThreadScheduledExecutor();
    private Tv tv;
    private MediaServer server;
    private ParcelFileDescriptor fd;
    private FileInputStream stream;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private String key, mime;
    private long size, pendingSeek, idleSince;
    private boolean played;

    static void log(String s) {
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
        work.scheduleWithFixedDelay(this::poll, 1, 1, TimeUnit.SECONDS);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, new Notification.Builder(this, "cast").setSmallIcon(R.drawable.ic_note)
                .setContentTitle("מקרין לטלוויזיה").setContentText("הטלפון שולח את הסרט").setContentIntent(open).setOngoing(true).build());
        Tv target = nextTv;
        if (i == null || i.getData() == null || target == null) { stopSelf(); return START_NOT_STICKY; }
        Uri uri = i.getData();
        long from = i.getLongExtra("from", 0);
        state = "LOADING"; error = ""; pos = from; dur = 0; sent = 0; tvName = target.name;
        ParcelFileDescriptor f = null;
        // Opened here, while the permission that came with the shared file is certainly valid
        try { f = getContentResolver().openFileDescriptor(uri, "r"); } catch (Exception e) { log("open " + e); }
        ParcelFileDescriptor file = f;
        work.execute(() -> begin(target, uri, file, from));
        return START_NOT_STICKY;
    }

    private void begin(Tv target, Uri uri, ParcelFileDescriptor file, long from) {
        release();
        played = false; idleSince = 0; pendingSeek = 0;
        tv = target;
        try {
            if (file == null) throw new IOException("אי אפשר לפתוח את הקובץ");
            fd = file;
            size = file.getStatSize();
            if (size <= 0) throw new IOException("הקובץ לא שמור על הטלפון. צריך להוריד אותו קודם");
            title = name(this, uri);
            key = title + "|" + size;
            String ext = title.contains(".") ? title.substring(title.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
            if (!ext.matches("[a-z0-9]{2,4}")) ext = "mp4";
            mime = mime(ext, getContentResolver().getType(uri));
            stream = new FileInputStream(file.getFileDescriptor());
            server = new MediaServer(stream.getChannel(), size, mime, ext, CastService::log);
            log("cast " + ext + " " + mime + " " + size + " -> " + tv.name);
            start(from);
        } catch (Exception e) { fail(e); }
    }

    private void start(long from) throws IOException {
        state = "LOADING"; error = "";
        played = false; idleSince = 0;
        tv.load(server.url(tv.myAddress()), title, mime, size);
        tv.play();
        pendingSeek = from;
    }

    private void fail(Exception e) {
        log("error " + e);
        String m = String.valueOf(e.getMessage());
        error = m.matches(".*[א-ת].*") ? m : e instanceof Tv.SoapError ? "הטלוויזיה סירבה: " + m : "אין תשובה מהטלוויזיה";
        state = "ERROR";
    }

    private long idle() {
        if (idleSince == 0) idleSince = SystemClock.elapsedRealtime();
        return SystemClock.elapsedRealtime() - idleSince;
    }

    private void poll() {
        try {
            if (server == null) { if (idle() > GIVE_UP) finish(); return; }
            sent = server.sent.get();
            String s = tv.state();
            if (!s.equals(state)) log("tv " + s);
            if (s.equals("PLAYING") || s.equals("PAUSED_PLAYBACK")) {
                played = true; idleSince = 0; error = "";
                if (pendingSeek > 0 && s.equals("PLAYING")) {
                    long to = pendingSeek;
                    pendingSeek = 0;
                    try { tv.seek(to); } catch (Tv.SoapError e) { log("seek " + e.getMessage()); }
                } else if (pendingSeek == 0) {
                    long[] p = tv.position();
                    if (p[1] > 0) dur = p[1];
                    if (p[0] > 0) { pos = p[0]; save(); }
                }
                state = s;
            } else if (s.equals("STOPPED") || s.equals("NO_MEDIA_PRESENT")) {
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
    }

    private void save() {
        SharedPreferences.Editor e = getSharedPreferences("positions", 0).edit();
        if (pos < 60 || (dur > 0 && pos > dur - 180)) e.remove(key); else e.putLong(key, pos);
        e.apply();
    }

    interface Action { void run() throws IOException; }

    private void command(Action a) {
        try {
            work.execute(() -> {
                try { if (server != null) a.run(); } catch (Exception e) {
                    log("command " + e);
                    new Handler(Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(this, "הטלוויזיה לא ביצעה את הפקודה", android.widget.Toast.LENGTH_SHORT).show());
                }
            });
        } catch (RejectedExecutionException e) { /* already stopping */ }
    }

    void toggle() {
        command(() -> {
            if (state.equals("PLAYING")) { tv.pause(); state = "PAUSED_PLAYBACK"; }
            else if (state.equals("PAUSED_PLAYBACK")) { tv.play(); state = "PLAYING"; }
            else try { start(pos); } catch (IOException e) { fail(e); }
        });
    }
    void seek(long to) { long t = Math.max(0, dur > 0 ? Math.min(to, dur - 5) : to); command(() -> { tv.seek(t); pos = t; }); }
    void volume(int by) { command(() -> tv.changeVolume(by)); }
    void end() {
        try { work.execute(() -> { try { if (server != null) tv.stop(); } catch (IOException e) { log("stop " + e); } finish(); }); }
        catch (RejectedExecutionException e) { /* already stopping */ }
    }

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
        work.execute(this::release);
        work.shutdown();
        cpu.release();
        wifi.release();
    }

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
