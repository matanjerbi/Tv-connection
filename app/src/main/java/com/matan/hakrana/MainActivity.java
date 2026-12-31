package com.matan.hakrana;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

public class MainActivity extends Activity {
    static final int TEXT = 0xFFF1EFE9, DIM = 0xFF9AA1B0, CARD = 0xFF1D222D, ACCENT = 0xFFF2B544, DARK = 0xFF11141B;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Tv> tvs = new ArrayList<>();
    private Uri movie;
    private boolean searching, dragging;
    private LinearLayout setup, tvList, remote;
    private TextView movieName, searchText, status, clock, playingTitle;
    private Button playButton;
    private SeekBar bar;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = column();
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);

        TextView h = text("הקרנה", 30, TEXT);
        h.setTypeface(null, Typeface.BOLD);
        root.addView(h);

        setup = column();
        setup.addView(space(text("1. הסרט", 15, DIM), 20));
        movieName = text("עוד לא נבחר סרט", 18, TEXT);
        setup.addView(space(movieName, 4));
        setup.addView(space(button("בחר סרט מהטלפון", true, this::pick), 10));
        setup.addView(space(text("2. הטלוויזיה", 15, DIM), 28));
        tvList = column();
        setup.addView(tvList);
        searchText = text("", 15, DIM);
        setup.addView(space(searchText, 8));
        setup.addView(space(button("חפש שוב", false, this::search), 10));
        root.addView(setup);

        remote = column();
        playingTitle = text("", 20, TEXT);
        playingTitle.setMaxLines(2);
        playingTitle.setEllipsize(TextUtils.TruncateAt.END);
        remote.addView(space(playingTitle, 20));
        status = text("", 16, ACCENT);
        remote.addView(space(status, 6));
        bar = new SeekBar(this);
        bar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) clock.setText(times(p)); }
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onStopTrackingTouch(SeekBar s) { dragging = false; CastService c = CastService.me; if (c != null) c.seek(s.getProgress()); }
        });
        remote.addView(space(bar, 24));
        clock = text("", 15, DIM);
        clock.setGravity(Gravity.CENTER);
        clock.setTextDirection(View.TEXT_DIRECTION_LTR);
        remote.addView(space(clock, 4));
        playButton = button("השהה", true, () -> { CastService c = CastService.me; if (c != null) c.toggle(); });
        remote.addView(space(playButton, 20));
        remote.addView(space(row(button("30 שניות אחורה", false, () -> jump(-30)), button("30 שניות קדימה", false, () -> jump(30))), 10));
        remote.addView(space(row(button("החלש", false, () -> vol(-3)), button("הגבר", false, () -> vol(3))), 10));
        remote.addView(space(button("סיים הקרנה", false, () -> { CastService c = CastService.me; if (c != null) c.end(); }), 28));
        root.addView(remote);

        Button report = button("העתק דוח תקלה", false, this::copyReport);
        report.setBackgroundColor(Color.TRANSPARENT);
        report.setTextColor(DIM);
        report.setTextSize(14);
        root.addView(space(report, 28));

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        if (b != null && b.getString("movie") != null) setMovie(Uri.parse(b.getString("movie")));
        else take(getIntent());
        search();
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); if (movie != null) b.putString("movie", movie.toString()); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }
    @Override protected void onStart() { super.onStart(); tick.run(); }
    @Override protected void onStop() { super.onStop(); ui.removeCallbacks(tick); }

    private void take(Intent i) {
        Uri u = Intent.ACTION_SEND.equals(i.getAction()) ? (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM)
                : Intent.ACTION_VIEW.equals(i.getAction()) ? i.getData() : null;
        // Other apps may only hand over content they share, never a path inside this app
        if (u != null && "content".equals(u.getScheme())) setMovie(u);
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*");
        try { startActivityForResult(i, 1); } catch (ActivityNotFoundException e) { toast("לא נמצא בורר קבצים"); }
    }

    @Override protected void onActivityResult(int rq, int rs, Intent d) {
        if (rq == 1 && rs == RESULT_OK && d != null && d.getData() != null) setMovie(d.getData());
    }

    private void setMovie(Uri u) { movie = u; movieName.setText(CastService.name(this, u)); }

    private void search() {
        if (searching) return;
        searching = true;
        tvs.clear();
        tvList.removeAllViews();
        searchText.setText("מחפש טלוויזיות ברשת…");
        WifiManager.MulticastLock lock = getSystemService(WifiManager.class).createMulticastLock("hakrana:search");
        lock.acquire();
        new Thread(() -> {
            try { Tv.discover(7000, tv -> ui.post(() -> add(tv)), CastService::log); }
            finally {
                lock.release();
                ui.post(() -> {
                    searching = false;
                    searchText.setText(tvs.isEmpty() ? "לא נמצאה טלוויזיה. ודא שהיא דלוקה, ששניכם באותו Wi-Fi ושאין VPN פעיל, ואז חפש שוב."
                            : "לחיצה על הטלוויזיה מתחילה את ההקרנה");
                });
            }
        }).start();
    }

    private void add(Tv tv) {
        for (Tv t : tvs) if (t.avUrl.equals(tv.avUrl)) return;
        tvs.add(tv);
        tvList.addView(space(button(tv.name, false, () -> choose(tv)), 8));
    }

    private void choose(Tv tv) {
        if (movie == null) { toast("קודם בחר סרט"); pick(); return; }
        long size = -1;
        try (ParcelFileDescriptor f = getContentResolver().openFileDescriptor(movie, "r")) { if (f != null) size = f.getStatSize(); }
        catch (Exception e) { CastService.log("size " + e); }
        long at = getSharedPreferences("positions", 0).getLong(CastService.name(this, movie) + "|" + size, 0);
        if (at == 0) { cast(tv, 0); return; }
        new AlertDialog.Builder(this).setMessage("הפסקת ב-" + Tv.time(at))
                .setPositiveButton("המשך משם", (d, w) -> cast(tv, at))
                .setNegativeButton("מההתחלה", (d, w) -> cast(tv, 0)).show();
    }

    private void cast(Tv tv, long from) {
        CastService.nextTv = tv;
        Intent i = new Intent(this, CastService.class).setData(movie).putExtra("from", from).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startForegroundService(i); CastService.title = CastService.name(this, movie); CastService.state = "LOADING"; }
        catch (SecurityException e) { CastService.log("cast " + e); toast("אין הרשאה לקובץ. בחר את הסרט שוב"); }
        refresh();
    }

    private final Runnable tick = new Runnable() { public void run() { refresh(); ui.removeCallbacks(this); ui.postDelayed(this, 500); } };

    private void refresh() {
        String s = CastService.state;
        boolean on = !s.isEmpty();
        setup.setVisibility(on ? View.GONE : View.VISIBLE);
        remote.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) return;
        playingTitle.setText(CastService.title);
        String t;
        switch (s) {
            case "PLAYING": t = "מתנגן ב-" + CastService.tvName; break;
            case "PAUSED_PLAYBACK": t = "מושהה"; break;
            case "STOPPED": t = "הטלוויזיה עצרה. אפשר להמשיך מאותה נקודה"; break;
            case "ERROR": t = CastService.error; break;
            default: t = "הטלוויזיה טוענת את הסרט…";
        }
        status.setText(CastService.seeking ? "מדלג…" : t);
        playButton.setText(s.equals("PLAYING") ? "השהה" : s.equals("ERROR") ? "נסה שוב" : "המשך");
        playButton.setEnabled(!s.equals("LOADING"));
        playButton.setAlpha(s.equals("LOADING") ? 0.5f : 1f);
        if (!dragging) {
            bar.setMax((int) Math.max(1, CastService.dur));
            bar.setProgress((int) CastService.pos);
            clock.setText(times(CastService.pos));
        }
    }

    private String times(long p) { return Tv.time(p) + " / " + Tv.time(CastService.dur); }
    private void jump(int by) { CastService c = CastService.me; if (c != null) c.seek(CastService.pos + by); }
    private void vol(int by) { CastService c = CastService.me; if (c != null) c.volume(by); }

    private void copyReport() {
        String r = Build.MODEL + " Android " + Build.VERSION.RELEASE + "\n" + CastService.state + " " + CastService.error
                + " sent=" + CastService.sent + "\n" + TextUtils.join("\n", CastService.LOG);
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("report", r));
        toast("הדוח הועתק");
    }

    // ---- small view helpers ----

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }

    private LinearLayout row(View a, View b) {
        LinearLayout l = new LinearLayout(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1), q = new LinearLayout.LayoutParams(0, -2, 1);
        q.setMarginStart(dp(10));
        l.addView(a, p);
        l.addView(b, q);
        return l;
    }

    private <T extends View> T space(T v, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        v.setLayoutParams(p);
        return v;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String s, boolean main, Runnable r) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTextColor(main ? DARK : TEXT);
        b.setMinHeight(dp(54));
        b.setStateListAnimator(null);
        GradientDrawable g = new GradientDrawable();
        g.setColor(main ? ACCENT : CARD);
        g.setCornerRadius(dp(12));
        b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), g, null));
        b.setOnClickListener(v -> r.run());
        return b;
    }
}
