package com.matan.hakrana;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.text.TextUtils;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    static final int TEXT = 0xFFF1EFE9, DIM = 0xFF9AA1B0, CARD = 0xFF1D222D, ACCENT = 0xFFF2B544, DARK = 0xFF11141B;
    static final int PICK_MOVIE = 1, PICK_SUBS = 2, RENAME = 4, DELETE = 5;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> pictures = new LruCache<>(80);
    private final List<Tv> tvs = new ArrayList<>();
    private final List<Library.Movie> movies = new ArrayList<>();
    /** Movies, and folder names as plain strings. */
    private final List<Object> shown = new ArrayList<>();
    private final Rows rows = new Rows();
    private Tv tv;
    private Library.Movie subsFor, last, changing;
    private String folder, newName;
    private LinearLayout homeOnly, folderOnly;
    private TextView folderTitle;
    private boolean searching, dragging, browsing, everything;
    private ListView home;
    private ScrollView remote;
    private Button tvButton, continueButton, nowButton, longFilter, allFilter, accessButton, playButton, nextButton;
    private TextView empty, status, clock, playingTitle, note;
    private CheckBox autoNext;
    private SeekBar bar;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.addView(home = buildHome());
        root.addView(remote = buildRemote());
        setContentView(root);

        List<String> ask = new ArrayList<>();
        if (!canRead()) ask.add(readPermission());
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            ask.add("android.permission.POST_NOTIFICATIONS");
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 3);
        connectLast();
        search();
        if (b == null) take(getIntent());
    }

    // ---- the library screen ----

    private ListView buildHome() {
        LinearLayout h = column();
        h.setPadding(dp(16), dp(20), dp(16), dp(8));
        TextView name = text("הקרנה", 30, TEXT);
        name.setTypeface(null, Typeface.BOLD);
        h.addView(name);
        nowButton = button("", true, () -> { browsing = false; refresh(); });
        h.addView(space(nowButton, 14));
        tvButton = button("מחפש טלוויזיה…", false, this::chooseTv);
        h.addView(space(tvButton, 10));
        homeOnly = column();
        continueButton = button("", true, () -> { if (last != null) cast(last, Library.position(this, last.key())); });
        homeOnly.addView(space(continueButton, 10));
        longFilter = button("סרטים ופרקים", false, () -> { everything = false; filter(); });
        allFilter = button("כל הסרטונים", false, () -> { everything = true; filter(); });
        homeOnly.addView(space(row(longFilter, allFilter), 22));
        homeOnly.addView(space(button("תיקייה חדשה", false, () -> ask("שם התיקייה או הסדרה", "", s -> { newFolder(s); open(s); })), 10));
        h.addView(homeOnly);
        folderOnly = column();
        folderTitle = text("", 24, TEXT);
        folderTitle.setTypeface(null, Typeface.BOLD);
        folderOnly.addView(space(folderTitle, 22));
        folderOnly.addView(space(row(button("הוסף סרטונים", true, this::fill), button("ערוך תיקייה", false, this::editFolder)), 12));
        folderOnly.addView(space(button("חזרה לספרייה", false, () -> open(null)), 10));
        h.addView(folderOnly);
        accessButton = button("אפשר גישה לסרטים בטלפון", true, () -> requestPermissions(new String[]{readPermission()}, 3));
        h.addView(space(accessButton, 10));
        empty = text("", 15, DIM);
        h.addView(space(empty, 12));

        LinearLayout f = column();
        f.setPadding(dp(16), dp(8), dp(16), dp(24));
        f.addView(space(button("בחר קובץ אחר", false, () -> pick(PICK_MOVIE)), 4));
        f.addView(space(quiet("העתק דוח תקלה", this::copyReport), 8));

        ListView l = new ListView(this);
        l.setDivider(null);
        l.addHeaderView(h, null, false);
        l.addFooterView(f, null, false);
        l.setAdapter(rows);
        l.setOnItemClickListener((p, v, i, id) -> { if (id < 0 || id >= shown.size()) return;
            Object o = shown.get((int) id);
            if (o instanceof String) open((String) o); else options((Library.Movie) o);
        });
        return l;
    }

    private class Rows extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View v, ViewGroup g) {
            if (v == null) {
                LinearLayout r = new LinearLayout(MainActivity.this);
                r.setPadding(dp(16), dp(7), dp(16), dp(7));
                r.setGravity(Gravity.CENTER_VERTICAL);
                ImageView p = new ImageView(MainActivity.this);
                p.setScaleType(ImageView.ScaleType.CENTER_CROP);
                p.setBackground(shape(CARD));
                p.setClipToOutline(true);
                r.addView(p, new LinearLayout.LayoutParams(dp(112), dp(64)));
                LinearLayout c = column();
                TextView t = text("", 16, TEXT);
                t.setMaxLines(2);
                t.setEllipsize(TextUtils.TruncateAt.END);
                c.addView(t);
                c.addView(space(text("", 14, DIM), 2));
                ProgressBar b = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(4));
                bp.topMargin = dp(5);
                c.addView(b, bp);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
                cp.setMarginStart(dp(12));
                r.addView(c, cp);
                v = r;
            }
            if (shown.get(i) instanceof String) { folderRow((String) shown.get(i), (LinearLayout) v); return v; }
            Library.Movie m = (Library.Movie) shown.get(i);
            LinearLayout r = (LinearLayout) v, c = (LinearLayout) r.getChildAt(1);
            ((TextView) c.getChildAt(0)).setText(CastService.pretty(m.name));
            long at = Library.position(MainActivity.this, m.key());
            ((TextView) c.getChildAt(1)).setText(length(m.seconds) + (at > 0 ? ", נשארו " + length(m.seconds - at)
                    : Library.seen(MainActivity.this, m.key()) ? ", נצפה" : ""));
            ProgressBar b = (ProgressBar) c.getChildAt(2);
            b.setVisibility(at > 0 ? View.VISIBLE : View.GONE);
            b.setMax((int) Math.max(1, m.seconds));
            b.setProgress((int) at);
            picture(m, (ImageView) r.getChildAt(0));
            return v;
        }
    }

    private void folderRow(String name, LinearLayout r) {
        LinearLayout c = (LinearLayout) r.getChildAt(1);
        List<Library.Movie> l = Library.in(this, movies, name);
        int seen = 0;
        for (Library.Movie m : l) if (Library.seen(this, m.key())) seen++;
        ((TextView) c.getChildAt(0)).setText(name);
        ((TextView) c.getChildAt(1)).setText(l.isEmpty() ? "תיקייה ריקה" : (l.size() == 1 ? "תיקייה, סרטון אחד" : "תיקייה, " + l.size() + " סרטונים") + (seen > 0 ? ", נצפו " + seen : ""));
        c.getChildAt(2).setVisibility(View.GONE);
        ImageView p = (ImageView) r.getChildAt(0);
        if (!l.isEmpty()) { picture(l.get(0), p); return; }
        p.setTag(null);
        p.setImageBitmap(null);
    }

    // ---- folders ----

    private void open(String f) { folder = f; filter(); home.setSelection(0); }

    private void newFolder(String s) {
        List<String> l = Library.folders(this);
        if (!l.contains(s)) { l.add(s); Library.saveFolders(this, l); }
    }

    private void fill() {
        List<Library.Movie> l = new ArrayList<>();
        for (Library.Movie m : movies) if (!folder.equals(Library.folder(this, m.key()))) l.add(m);
        if (l.isEmpty()) { toast("אין עוד סרטונים להוסיף"); return; }
        // Films and episodes first, clips after them
        l.sort((a, b) -> isLong(a) != isLong(b) ? (isLong(a) ? -1 : 1) : Names.compare(a.name, b.name));
        String[] names = new String[l.size()];
        for (int i = 0; i < names.length; i++) names[i] = CastService.pretty(l.get(i).name);
        boolean[] on = new boolean[names.length];
        String to = folder;
        new AlertDialog.Builder(this).setTitle("מה להוסיף?").setMultiChoiceItems(names, on, (d, i, c) -> on[i] = c)
                .setPositiveButton("הוסף", (d, w) -> {
                    for (int i = 0; i < on.length; i++) if (on[i]) Library.setFolder(this, l.get(i).key(), to);
                    changed();
                }).setNegativeButton("ביטול", null).show();
    }

    private void editFolder() {
        String f = folder;
        new AlertDialog.Builder(this).setTitle(f).setItems(new String[]{"שנה שם לתיקייה", "פרק את התיקייה"}, (d, i) -> {
            if (i == 0) ask("שם התיקייה", f, s -> { Library.renameFolder(this, f, s); open(s); });
            else new AlertDialog.Builder(this).setMessage("התיקייה תוסר, והסרטונים יחזרו לספרייה. שום קובץ לא יימחק.")
                    .setPositiveButton("פרק", (x, w) -> { Library.renameFolder(this, f, null); open(null); changed(); }).setNegativeButton("ביטול", null).show();
        }).show();
    }

    private void moveTo(Library.Movie m) {
        List<String> l = Library.folders(this);
        l.add("תיקייה חדשה");
        new AlertDialog.Builder(this).setTitle("לאיזו תיקייה?").setItems(l.toArray(new String[0]), (d, i) -> {
            if (i < l.size() - 1) { Library.setFolder(this, m.key(), l.get(i)); changed(); }
            else ask("שם התיקייה או הסדרה", "", s -> { newFolder(s); Library.setFolder(this, m.key(), s); changed(); });
        }).show();
    }

    /** The next episode may be another one now. */
    private void changed() { filter(); with(CastService::queueChanged); }

    private void ask(String title, String now, java.util.function.Consumer<String> done) {
        EditText e = new EditText(this);
        e.setText(now);
        e.setSingleLine(true);
        e.setSelectAllOnFocus(true);
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(e);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(title).setView(f)
                .setPositiveButton("שמור", (x, w) -> { String s = e.getText().toString().trim(); if (s.isEmpty()) toast("צריך לכתוב שם"); else done.accept(s); })
                .setNegativeButton("ביטול", null).create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        e.requestFocus();
    }

    // ---- the real file ----

    private boolean canChange(Library.Movie m) {
        if (Build.VERSION.SDK_INT < 30) { toast("צריך אנדרואיד 11 ומעלה"); return false; }
        if (!CastService.state.isEmpty() && m.key().equals(CastService.movieKey)) { toast("הסרטון מוקרן עכשיו. סיים קודם את ההקרנה"); return false; }
        return true;
    }

    private void rename(Library.Movie m) {
        if (!canChange(m)) return;
        String base = m.name.substring(0, m.name.length() - Names.ending(m.name).length());
        ask("שם הקובץ", base, s -> {
            newName = Names.fileName(s, m.name);
            if (newName == null) { toast("השם הזה לא מתאים לקובץ"); return; }
            if (!newName.equals(m.name)) request(m, RENAME);
        });
    }

    /** Android itself asks the person to approve a change to a file that another app made. */
    private void request(Library.Movie m, int what) {
        changing = m;
        List<Uri> one = Collections.singletonList(m.uri);
        try {
            PendingIntent p = what == RENAME ? android.provider.MediaStore.createWriteRequest(getContentResolver(), one)
                    : android.provider.MediaStore.createDeleteRequest(getContentResolver(), one);
            startIntentSenderForResult(p.getIntentSender(), what, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException | RuntimeException e) { CastService.log("request " + e); toast("אי אפשר לשנות את הקובץ הזה"); }
    }

    private void approved(int what) {
        Library.Movie m = changing;
        String to = newName;
        changing = null;
        if (m == null) return;
        if (what == DELETE) {
            Library.rekey(this, m.key(), null);
            CastService.QUEUE.removeIf(q -> q.uri.equals(m.uri));
            toast("הקובץ נמחק");
            with(CastService::queueChanged);
            load();
            return;
        }
        background.execute(() -> {
            String said;
            try {
                ContentValues v = new ContentValues();
                v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, to);
                if (getContentResolver().update(m.uri, v, null, null) == 0) throw new IllegalStateException("not updated");
                // The phone may have settled on a slightly different name, if this one was taken
                String real = CastService.name(this, m.uri), old = m.key();
                for (Library.Movie q : CastService.QUEUE) if (q.uri.equals(m.uri)) q.name = real;
                m.name = real;
                Library.rekey(this, old, m.key());
                said = "השם שונה";
            } catch (RuntimeException e) { CastService.log("rename " + e); said = "שינוי השם נכשל. אולי כבר יש קובץ בשם הזה"; }
            String t = said;
            ui.post(() -> { toast(t); with(CastService::queueChanged); load(); });
        });
    }

    private void picture(Library.Movie m, ImageView v) {
        String k = m.uri.toString();
        v.setTag(k);
        Bitmap b = pictures.get(k);
        v.setImageBitmap(b);
        if (b != null) return;
        background.execute(() -> {
            if (!k.equals(v.getTag())) return;
            try {
                Bitmap n = getContentResolver().loadThumbnail(m.uri, new Size(320, 180), null);
                ui.post(() -> { pictures.put(k, n); if (k.equals(v.getTag())) v.setImageBitmap(n); });
            } catch (Exception e) { /* some formats have no picture; the empty frame stays */ }
        });
    }

    private String readPermission() { return Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_VIDEO" : "android.permission.READ_EXTERNAL_STORAGE"; }
    private boolean canRead() { return checkSelfPermission(readPermission()) == PackageManager.PERMISSION_GRANTED; }

    @Override public void onRequestPermissionsResult(int rq, String[] p, int[] r) { load(); }

    private void load() {
        background.execute(() -> {
            List<Library.Movie> l = canRead() ? Library.all(this) : new ArrayList<>();
            String u = Library.prefs(this).getString("lastMovie", null);
            Library.Movie m = u == null ? null : Library.of(this, Uri.parse(u));
            ui.post(() -> {
                movies.clear();
                movies.addAll(l);
                last = m != null && m.size > 0 && Library.position(this, m.key()) > 0 ? m : null;
                filter();
                refresh();
            });
        });
    }

    private void filter() {
        shown.clear();
        if (folder != null) shown.addAll(Library.in(this, movies, folder));
        else {
            if (!everything) shown.addAll(Library.folders(this));
            for (Library.Movie m : movies) if (everything || (isLong(m) && Library.folder(this, m.key()) == null)) shown.add(m);
        }
        homeOnly.setVisibility(folder == null ? View.VISIBLE : View.GONE);
        folderOnly.setVisibility(folder == null ? View.GONE : View.VISIBLE);
        if (folder != null) folderTitle.setText(folder);
        longFilter.setTextColor(everything ? DIM : ACCENT);
        allFilter.setTextColor(everything ? ACCENT : DIM);
        accessButton.setVisibility(canRead() ? View.GONE : View.VISIBLE);
        empty.setText(folder != null ? "התיקייה ריקה. לחץ על \"הוסף סרטונים\"" : everything ? "אין סרטונים בטלפון" : "אין סרטונים של 15 דקות ומעלה בטלפון");
        empty.setVisibility(canRead() && shown.isEmpty() ? View.VISIBLE : View.GONE);
        rows.notifyDataSetChanged();
    }

    private static boolean isLong(Library.Movie m) { return m.seconds >= 15 * 60; }

    /** What can be done with one movie. */
    private void options(Library.Movie m) {
        long at = Library.position(this, m.key());
        boolean subs = Library.prefs(this).contains("subs|" + m.key());
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (at > 0) { names.add("המשך מ-" + Tv.time(at)); acts.add(() -> cast(m, at)); }
        names.add(at > 0 ? "הקרן מההתחלה" : "הקרן לטלוויזיה"); acts.add(() -> cast(m, 0));
        names.add(subs ? "החלף כתוביות" : "הוסף כתוביות"); acts.add(() -> { subsFor = m; pick(PICK_SUBS); });
        if (subs) { names.add("הסר כתוביות"); acts.add(() -> { Library.prefs(this).edit().remove("subs|" + m.key()).apply(); options(m); }); }
        if (!CastService.state.isEmpty()) { names.add("הוסף לתור"); acts.add(() -> {
            CastService.QUEUE.add(m);
            CastService c = CastService.me;
            if (c != null) c.queueChanged();
            toast("נוסף לתור");
        }); }
        // Only files of the phone's own library can be arranged and changed
        if ("media".equals(m.uri.getAuthority())) {
            boolean inside = Library.folder(this, m.key()) != null;
            names.add(inside ? "העבר לתיקייה אחרת" : "העבר לתיקייה"); acts.add(() -> moveTo(m));
            if (inside) { names.add("הוצא מהתיקייה"); acts.add(() -> { Library.setFolder(this, m.key(), null); changed(); }); }
            names.add("שנה את שם הקובץ"); acts.add(() -> rename(m));
            names.add("מחק מהטלפון"); acts.add(() -> { if (canChange(m)) request(m, DELETE); });
        }
        new AlertDialog.Builder(this).setTitle(CastService.pretty(m.name))
                .setItems(names.toArray(new String[0]), (d, i) -> acts.get(i).run()).show();
    }

    private void take(Intent i) {
        Uri u = Intent.ACTION_SEND.equals(i.getAction()) ? (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM)
                : Intent.ACTION_VIEW.equals(i.getAction()) ? i.getData() : null;
        // Other apps may only hand over content they share, never a path inside this app
        if (u != null && "content".equals(u.getScheme())) options(Library.of(this, u));
    }

    private void pick(int what) {
        // Phones do not agree on a type for SRT files, so every file is offered
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(what == PICK_MOVIE ? "video/*" : "*/*");
        try { startActivityForResult(i, what); } catch (ActivityNotFoundException e) { toast("לא נמצא בורר קבצים"); }
    }

    @Override protected void onActivityResult(int rq, int rs, Intent d) {
        if (rq == RENAME || rq == DELETE) { if (rs == RESULT_OK) approved(rq); return; }
        if (rs != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (SecurityException e) { CastService.log("persist " + e); }
        if (rq == PICK_MOVIE) { options(Library.of(this, u)); return; }
        Library.Movie m = subsFor;
        if (m == null) return;
        if (!CastService.name(this, u).toLowerCase(Locale.ROOT).endsWith(".srt")) { toast("צריך לבחור קובץ כתוביות מסוג SRT"); return; }
        Library.prefs(this).edit().putString("subs|" + m.key(), u.toString()).apply();
        CastService c = CastService.me;
        if (c != null && m.key().equals(CastService.movieKey)) { c.subtitlesChanged(); toast("הסרט נטען מחדש עם הכתוביות"); }
        else options(m);
    }

    // ---- the TV ----

    /** The TV of last time is asked directly, without waiting for the search. */
    private void connectLast() {
        String loc = Library.prefs(this).getString("lastTv", null);
        if (loc == null) return;
        background.execute(() -> {
            try { Tv t = Tv.describe(loc); if (t != null) ui.post(() -> add(t)); }
            catch (Exception e) { CastService.log("last TV " + e); }
        });
    }

    private void search() {
        if (searching) return;
        searching = true;
        WifiManager.MulticastLock lock = getSystemService(WifiManager.class).createMulticastLock("hakrana:search");
        lock.acquire();
        showTv();
        new Thread(() -> {
            try { Tv.discover(7000, t -> ui.post(() -> add(t)), CastService::log); }
            finally { lock.release(); ui.post(() -> { searching = false; showTv(); }); }
        }).start();
    }

    private void add(Tv t) {
        tvs.removeIf(o -> o.id.equals(t.id));
        tvs.add(t);
        String lastId = Library.prefs(this).getString("lastTvId", "");
        if (tv == null || tv.id.equals(t.id) || (t.id.equals(lastId) && !tv.id.equals(lastId))) tv = t;
        showTv();
    }

    private void showTv() { tvButton.setText(tv != null ? "טלוויזיה: " + tv.name : searching ? "מחפש טלוויזיה…" : "לא נמצאה טלוויזיה. חפש שוב"); }

    private void chooseTv() {
        if (tvs.isEmpty()) {
            if (!searching) { search(); toast("ודא שהטלוויזיה דלוקה, ששניכם באותו Wi-Fi ושאין VPN"); }
            return;
        }
        List<Tv> l = new ArrayList<>(tvs);
        String[] names = new String[l.size() + 1];
        for (int i = 0; i < l.size(); i++) names[i] = l.get(i).name;
        names[l.size()] = "חפש שוב";
        new AlertDialog.Builder(this).setTitle("לאיזו טלוויזיה?").setItems(names, (d, i) -> {
            if (i == l.size()) search(); else { tv = l.get(i); showTv(); }
        }).show();
    }

    private void cast(Library.Movie m, long from) {
        if (tv == null) { chooseTv(); toast("עוד לא נמצאה טלוויזיה"); return; }
        CastService.nextTv = tv;
        Intent i = new Intent(this, CastService.class).setData(m.uri).putExtra("from", from);
        if (!"media".equals(m.uri.getAuthority())) i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startForegroundService(i); CastService.title = m.name; CastService.tvName = tv.name; CastService.state = "LOADING"; }
        catch (SecurityException e) { CastService.log("cast " + e); toast("אין הרשאה לקובץ. בחר את הסרט שוב"); }
        browsing = false;
        refresh();
    }

    // ---- the remote ----

    private ScrollView buildRemote() {
        LinearLayout r = column();
        r.setPadding(dp(20), dp(20), dp(20), dp(24));
        r.addView(button("לספריית הסרטים", false, () -> { browsing = true; load(); refresh(); }));
        playingTitle = text("", 22, TEXT);
        playingTitle.setMaxLines(3);
        playingTitle.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(space(playingTitle, 28));
        status = text("", 16, ACCENT);
        r.addView(space(status, 6));
        note = text("", 15, DIM);
        r.addView(space(note, 4));
        bar = new SeekBar(this);
        bar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { if (user) clock.setText(times(p)); }
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onStopTrackingTouch(SeekBar s) { dragging = false; with(c -> c.seek(s.getProgress())); }
        });
        r.addView(space(bar, 22));
        clock = text("", 15, DIM);
        clock.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        clock.setTextDirection(View.TEXT_DIRECTION_LTR);
        r.addView(space(clock, 4));
        playButton = button("השהה", true, () -> with(CastService::toggle));
        r.addView(space(playButton, 18));
        // Left to right like the bar above it: back on the left, forward on the right
        LinearLayout jumps = row(button("30 שניות אחורה", false, () -> with(c -> c.seek(CastService.pos - 30))),
                button("30 שניות קדימה", false, () -> with(c -> c.seek(CastService.pos + 30))));
        jumps.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        r.addView(space(jumps, 10));
        r.addView(space(row(button("החלש", false, () -> with(c -> c.volume(-3))), button("הגבר", false, () -> with(c -> c.volume(3)))), 10));
        r.addView(space(button("כתוביות", false, () -> {
            Library.Movie m = new Library.Movie();
            String k = CastService.movieKey;
            int cut = k.lastIndexOf('|');
            if (cut < 0) return;
            m.name = k.substring(0, cut);
            m.size = Long.parseLong(k.substring(cut + 1));
            subsFor = m;
            pick(PICK_SUBS);
        }), 10));
        nextButton = button("", false, () -> with(CastService::skip));
        nextButton.setMaxLines(2);
        r.addView(space(nextButton, 22));
        autoNext = new CheckBox(this);
        autoNext.setText("המשך לבד לפרק הבא");
        autoNext.setTextColor(TEXT);
        autoNext.setTextSize(16);
        autoNext.setChecked(Library.prefs(this).getBoolean("autoNext", true));
        autoNext.setOnCheckedChangeListener((v, on) -> { Library.prefs(this).edit().putBoolean("autoNext", on).apply(); with(CastService::queueChanged); });
        r.addView(space(autoNext, 8));
        r.addView(space(button("סיים הקרנה", false, () -> with(CastService::end)), 22));
        r.addView(space(quiet("העתק דוח תקלה", this::copyReport), 14));
        ScrollView s = new ScrollView(this);
        s.addView(r);
        return s;
    }

    private void with(java.util.function.Consumer<CastService> a) { CastService c = CastService.me; if (c != null) a.accept(c); }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }
    @Override protected void onStart() { super.onStart(); load(); tick.run(); }
    @Override protected void onStop() { super.onStop(); ui.removeCallbacks(tick); }
    @Override protected void onDestroy() { super.onDestroy(); background.shutdown(); }

    @Override public void onBackPressed() {
        boolean on = !CastService.state.isEmpty();
        if (folder != null && (!on || browsing)) open(null);
        else if (on && browsing) { browsing = false; refresh(); }
        else super.onBackPressed();
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        if (!CastService.state.isEmpty() && (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            with(c -> c.volume(k == KeyEvent.KEYCODE_VOLUME_UP ? 2 : -2));
            return true;
        }
        return super.onKeyDown(k, e);
    }

    private final Runnable tick = new Runnable() { public void run() { refresh(); ui.removeCallbacks(this); ui.postDelayed(this, 500); } };
    private boolean wasOn;

    private void refresh() {
        String s = CastService.state;
        boolean on = !s.isEmpty();
        if (wasOn && !on) { browsing = false; wasOn = false; load(); }
        wasOn = on;
        home.setVisibility(on && !browsing ? View.GONE : View.VISIBLE);
        remote.setVisibility(on && !browsing ? View.VISIBLE : View.GONE);
        nowButton.setVisibility(on ? View.VISIBLE : View.GONE);
        continueButton.setVisibility(!on && last != null ? View.VISIBLE : View.GONE);
        if (last != null) label(continueButton, "המשך: " + CastService.pretty(last.name));
        if (!on) return;
        label(nowButton, "לשלט: " + CastService.pretty(CastService.title));
        label(playingTitle, CastService.pretty(CastService.title));
        String t;
        switch (s) {
            case "PLAYING": t = "מתנגן ב-" + CastService.tvName; break;
            case "PAUSED_PLAYBACK": t = "מושהה"; break;
            case "STOPPED": t = "הטלוויזיה עצרה. אפשר להמשיך מאותה נקודה"; break;
            case "ENDED": t = "הסרט נגמר"; break;
            case "ERROR": t = CastService.error; break;
            default: t = "הטלוויזיה טוענת את הסרט…";
        }
        label(status, CastService.seeking ? "מדלג…" : t);
        label(note, CastService.note);
        note.setVisibility(CastService.note.isEmpty() ? View.GONE : View.VISIBLE);
        label(playButton, s.equals("PLAYING") ? "השהה" : s.equals("ERROR") ? "נסה שוב" : s.equals("ENDED") ? "הקרן מההתחלה" : "המשך");
        playButton.setEnabled(!s.equals("LOADING"));
        playButton.setAlpha(s.equals("LOADING") ? 0.5f : 1f);
        label(nextButton, "הבא: " + CastService.nextTitle);
        nextButton.setVisibility(CastService.nextTitle.isEmpty() ? View.GONE : View.VISIBLE);
        if (!dragging) {
            bar.setMax((int) Math.max(1, CastService.dur));
            bar.setProgress((int) CastService.pos);
            label(clock, times(CastService.pos));
        }
    }

    /** Setting the same text again would ask for a new layout twice a second. */
    private void label(TextView v, String s) { if (!s.contentEquals(v.getText())) v.setText(s); }

    private String times(long p) { return Tv.time(p) + " / " + Tv.time(CastService.dur); }

    private static String length(long s) {
        long m = Math.max(0, s) / 60;
        return m >= 60 ? m / 60 + ":" + String.format(Locale.ROOT, "%02d", m % 60) + " שעות" : m > 0 ? m + " דק׳" : Math.max(0, s) + " שנ׳";
    }

    private void copyReport() {
        String r = Build.MODEL + " Android " + Build.VERSION.RELEASE + "\n" + CastService.state + " " + CastService.error
                + " sent=" + CastService.sent + "\n" + TextUtils.join("\n", CastService.LOG);
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("report", r));
        toast("הדוח הועתק");
    }

    // ---- small view helpers ----

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private GradientDrawable shape(int color) { GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(12)); return g; }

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
        // Latin file names line up with the Hebrew around them
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        return t;
    }

    private Button button(String s, boolean main, Runnable r) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setMaxLines(2);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextColor(main ? DARK : TEXT);
        b.setMinHeight(dp(54));
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), shape(main ? ACCENT : CARD), null));
        b.setOnClickListener(v -> r.run());
        return b;
    }

    private Button quiet(String s, Runnable r) {
        Button b = button(s, false, r);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setTextColor(DIM);
        b.setTextSize(14);
        return b;
    }
}
