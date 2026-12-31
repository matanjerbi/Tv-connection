package com.matan.hakrana;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import java.io.*;
import java.util.*;

/** The movies on the phone, and what is remembered about them. */
class Library {
    static class Movie {
        Uri uri; String name; long size, seconds;
        String key() { return name + "|" + size; }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("hakrana", 0); }

    static List<Movie> all(Context c) {
        List<Movie> out = new ArrayList<>();
        Uri base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        try (Cursor q = c.getContentResolver().query(base, new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DURATION}, null, null, MediaStore.Video.Media.DATE_ADDED + " DESC")) {
            while (q != null && q.moveToNext()) {
                Movie m = new Movie();
                m.uri = ContentUris.withAppendedId(base, q.getLong(0));
                m.name = q.getString(1) == null ? "סרט" : q.getString(1);
                m.size = q.getLong(2);
                m.seconds = q.getLong(3) / 1000;
                if (m.size > 0) out.add(m);
            }
        } catch (RuntimeException e) { CastService.log("library " + e); }
        return out;
    }

    static Movie of(Context c, Uri u) {
        Movie m = new Movie();
        m.uri = u;
        m.name = CastService.name(c, u);
        try (ParcelFileDescriptor f = c.getContentResolver().openFileDescriptor(u, "r")) { if (f != null) m.size = f.getStatSize(); }
        catch (Exception e) { CastService.log("size " + e); }
        return m;
    }

    // ---- folders: a grouping inside the app; the files stay where they are ----

    static List<String> folders(Context c) {
        List<String> l = new ArrayList<>(prefs(c).getStringSet("folders", new HashSet<>()));
        l.sort(Names::compare);
        return l;
    }
    static void saveFolders(Context c, Collection<String> l) { prefs(c).edit().putStringSet("folders", new HashSet<>(l)).apply(); }
    static String folder(Context c, String key) { return prefs(c).getString("folder|" + key, null); }
    static void setFolder(Context c, String key, String folder) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (folder == null) e.remove("folder|" + key); else e.putString("folder|" + key, folder);
        e.apply();
    }
    /** Renames a folder, or with null takes it apart and leaves its files in the library. */
    static void renameFolder(Context c, String from, String to) {
        List<String> l = folders(c);
        l.remove(from);
        if (to != null && !l.contains(to)) l.add(to);
        saveFolders(c, l);
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet())
            if (e.getKey().startsWith("folder|") && from.equals(e.getValue())) setFolder(c, e.getKey().substring(7), to);
    }
    static List<Movie> in(Context c, List<Movie> from, String folder) {
        List<Movie> l = new ArrayList<>();
        for (Movie m : from) if (folder.equals(folder(c, m.key()))) l.add(m);
        l.sort((a, b) -> Names.compare(a.name, b.name));
        return l;
    }

    /** Everything remembered about a file moves with its new name, or is forgotten with the file (to == null). */
    static void rekey(Context c, String from, String to) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        for (String k : new String[]{"pos|", "seen|", "subs|", "folder|"}) {
            Object v = p.getAll().get(k + from);
            e.remove(k + from);
            if (v == null || to == null) continue;
            if (v instanceof Long) e.putLong(k + to, (Long) v);
            else if (v instanceof Boolean) e.putBoolean(k + to, (Boolean) v);
            else e.putString(k + to, (String) v);
        }
        e.apply();
    }

    static Movie nextEpisode(Context c, String name, String key) {
        List<Movie> l = all(c);
        String folder = folder(c, key);
        if (folder != null) {
            l = in(c, l, folder);
            for (int i = 0; i + 1 < l.size(); i++) if (l.get(i).key().equals(key)) return l.get(i + 1);
            return null;
        }
        List<String> names = new ArrayList<>();
        for (Movie m : l) names.add(m.name);
        int i = Names.next(name, names);
        return i < 0 ? null : l.get(i);
    }

    static long position(Context c, String key) { return prefs(c).getLong("pos|" + key, 0); }
    static boolean seen(Context c, String key) { return prefs(c).getBoolean("seen|" + key, false); }

    static byte[] subtitles(Context c, String key) {
        String u = prefs(c).getString("subs|" + key, null);
        if (u == null) return null;
        try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(u))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            for (int n; (n = in.read(b)) > 0 && out.size() < 5_000_000; ) out.write(b, 0, n);
            return Names.utf8(out.toByteArray());
        } catch (Exception e) { CastService.log("subtitles " + e); return null; }
    }
}
