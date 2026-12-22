package com.basa.bashframe;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import java.util.*;

/** Galerija mobitela. Čita samo albume koje je vlasnik označio. */
final class Media {
    static final class Item {
        long id; int rot; boolean heic; long taken; String album = "";
    }
    static final class Album { String id, name; int count; }

    /** Postavke + spisak slika, isto na mobitelu, DeX-u i TV-u. */
    static final class Show {
        int seconds = 8, songs = 0;
        boolean fill, clock = true, shuffle = true;
        List<Item> items = new ArrayList<>();

        String text() {
            StringBuilder s = new StringBuilder();
            s.append(seconds).append('|').append(fill ? 1 : 0).append('|').append(clock ? 1 : 0).append('|')
                    .append(shuffle ? 1 : 0).append('|').append(songs);
            for (Item i : items) s.append('\n').append(i.id).append('\t').append(i.rot).append('\t')
                    .append(i.heic ? 1 : 0).append('\t').append(i.taken).append('\t').append(i.album);
            return s.toString();
        }

        static Show parse(String t) {
            Show r = new Show();
            String[] l = t.split("\n"), h = l[0].split("\\|");
            r.seconds = Math.max(3, Integer.parseInt(h[0]));
            r.fill = h[1].equals("1"); r.clock = h[2].equals("1"); r.shuffle = h[3].equals("1");
            r.songs = Integer.parseInt(h[4]);
            for (int i = 1; i < l.length; i++) {
                String[] p = l[i].split("\t", -1);
                Item it = new Item();
                it.id = Long.parseLong(p[0]); it.rot = Integer.parseInt(p[1]); it.heic = p[2].equals("1");
                it.taken = Long.parseLong(p[3]); it.album = p[4];
                r.items.add(it);
            }
            return r;
        }
    }

    static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;

    static Uri uri(long id) { return ContentUris.withAppendedId(IMAGES, id); }

    static List<Album> albums(Context c) {
        Map<String, Album> m = new LinkedHashMap<>();
        String[] cols = {MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME};
        try (Cursor q = c.getContentResolver().query(IMAGES, cols, null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            while (q != null && q.moveToNext()) {
                String id = q.getString(0);
                if (id == null) continue;
                Album a = m.get(id);
                if (a == null) {
                    a = new Album();
                    a.id = id;
                    a.name = q.getString(1) == null ? "Bez imena" : q.getString(1);
                    m.put(id, a);
                }
                a.count++;
            }
        } catch (SecurityException ignored) {}
        return new ArrayList<>(m.values());
    }

    static Show show(Context c) {
        SharedPreferences p = Prefs.sp(c);
        Show s = new Show();
        s.seconds = p.getInt("seconds", 8);
        s.fill = p.getBoolean("fill", false);
        s.clock = p.getBoolean("clock", true);
        s.shuffle = p.getBoolean("shuffle", true);
        s.songs = Prefs.music(c).size();
        Set<String> want = Prefs.set(c, "albums");
        if (want.isEmpty()) return s;
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.ORIENTATION,
                MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.BUCKET_ID,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME};
        try (Cursor q = c.getContentResolver().query(IMAGES, cols, null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            while (q != null && q.moveToNext()) {
                if (!want.contains(q.getString(5))) continue;
                Item i = new Item();
                i.id = q.getLong(0);
                i.rot = q.getInt(1);
                String mime = q.getString(2);
                i.heic = mime != null && (mime.contains("hei") || mime.contains("avif"));
                i.taken = q.getLong(3) > 0 ? q.getLong(3) : q.getLong(4) * 1000;
                i.album = q.getString(6) == null ? "" : q.getString(6).replaceAll("\\s", " ");
                s.items.add(i);
            }
        } catch (SecurityException ignored) {}
        return s;
    }

    static String[] permissions() {
        if (Build.VERSION.SDK_INT >= 33)
            return new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.POST_NOTIFICATIONS"};
        return new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
    }

    private Media() {}
}
