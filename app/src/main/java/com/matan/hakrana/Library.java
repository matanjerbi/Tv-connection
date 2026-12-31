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

    static Movie nextEpisode(Context c, String name) {
        List<Movie> l = all(c);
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
