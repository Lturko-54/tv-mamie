package com.ali.tvturk;

import android.content.Context;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** Guide des programmes (XMLTV) : on ne garde que les chaînes de la liste et les prochaines 24 h. */
final class Epg {
    static final class Prog {
        long start, stop;
        String title;
    }

    private static final long REFRESH_MS = 6L * 3600 * 1000;
    private static volatile Map<String, List<Prog>> data = new HashMap<String, List<Prog>>();
    private static volatile boolean loading = false;
    private static String lastKey = "";

    private Epg() {}

    private static File cache(Context c) {
        return new File(c.getFilesDir(), "epg.json");
    }

    /** Charge le guide si besoin (en arrière-plan). */
    static void refresh(final Context ctx, final Config cfg) {
        if (cfg.guides.isEmpty() || loading) return;
        final Set<String> ids = new HashSet<String>();
        for (Config.Channel ch : cfg.channels) if (ch.epgId != null) ids.add(ch.epgId);
        if (ids.isEmpty()) return;
        final String key = cfg.guides.toString();
        final File f = cache(ctx);
        boolean fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < REFRESH_MS
                && key.equals(ctx.getSharedPreferences("epg", 0).getString("key", ""));
        if (fresh && key.equals(lastKey) && !data.isEmpty()) return;
        loading = true;
        final boolean useCache = fresh;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (useCache && readCache(f)) {
                        lastKey = key;
                        return;
                    }
                    Map<String, List<Prog>> m = new HashMap<String, List<Prog>>();
                    for (String u : cfg.guides) {
                        try {
                            download(u, ids, m);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!m.isEmpty()) {
                        data = m;
                        lastKey = key;
                        writeCache(f, m);
                        ctx.getSharedPreferences("epg", 0).edit().putString("key", key).apply();
                    }
                } finally {
                    loading = false;
                }
            }
        }, "epg").start();
    }

    private static void download(String url, Set<String> ids, Map<String, List<Prog>> out) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        con.setInstanceFollowRedirects(true);
        try {
            InputStream in = new BufferedInputStream(con.getInputStream(), 65536);
            in.mark(4);
            int b1 = in.read(), b2 = in.read();
            in.reset();
            if (b1 == 0x1f && b2 == 0x8b) in = new GZIPInputStream(in, 65536);
            XmlPullParser p = Xml.newPullParser();
            p.setInput(in, null);
            long now = System.currentTimeMillis(), until = now + 24L * 3600 * 1000;
            Prog cur = null;
            String chan = null;
            boolean inTitle = false;
            for (int ev = p.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = p.next()) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = p.getName();
                    if ("programme".equals(n)) {
                        chan = p.getAttributeValue(null, "channel");
                        cur = null;
                        if (chan != null && ids.contains(chan)) {
                            long st = time(p.getAttributeValue(null, "start"));
                            long sp = time(p.getAttributeValue(null, "stop"));
                            if (st > 0 && sp > now && st < until) {
                                cur = new Prog();
                                cur.start = st;
                                cur.stop = sp;
                            }
                        }
                    } else if ("title".equals(n) && cur != null && cur.title == null) {
                        inTitle = true;
                    }
                } else if (ev == XmlPullParser.TEXT && inTitle && cur != null) {
                    cur.title = p.getText().trim();
                } else if (ev == XmlPullParser.END_TAG) {
                    String n = p.getName();
                    if ("title".equals(n)) inTitle = false;
                    else if ("programme".equals(n) && cur != null && cur.title != null) {
                        List<Prog> l = out.get(chan);
                        if (l == null) out.put(chan, l = new ArrayList<Prog>());
                        l.add(cur);
                        cur = null;
                    }
                }
            }
        } finally {
            con.disconnect();
        }
    }

    /** "20261214200000 +0100" -> millisecondes. */
    static long time(String v) {
        if (v == null || v.length() < 14) return 0;
        try {
            String tz = v.length() >= 20 ? v.substring(15, 20) : "+0000";
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmssZ", Locale.ROOT);
            return f.parse(v.substring(0, 14) + tz).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    private static void writeCache(File f, Map<String, List<Prog>> m) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, List<Prog>> e : m.entrySet()) {
                JSONArray a = new JSONArray();
                for (Prog p : e.getValue()) a.put(new JSONArray().put(p.start).put(p.stop).put(p.title));
                o.put(e.getKey(), a);
            }
            FileOutputStream out = new FileOutputStream(f);
            out.write(o.toString().getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {
        }
    }

    private static boolean readCache(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            in.close();
            JSONObject o = new JSONObject(new String(b, "UTF-8"));
            Map<String, List<Prog>> m = new HashMap<String, List<Prog>>();
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONArray a = o.getJSONArray(k);
                List<Prog> l = new ArrayList<Prog>();
                for (int i = 0; i < a.length(); i++) {
                    JSONArray x = a.getJSONArray(i);
                    Prog p = new Prog();
                    p.start = x.getLong(0);
                    p.stop = x.getLong(1);
                    p.title = x.getString(2);
                    l.add(p);
                }
                m.put(k, l);
            }
            data = m;
            return !m.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** "20:00 Titre" pour le programme en cours et le suivant ; null si inconnu. */
    static String nowNext(String id) {
        if (id == null) return null;
        List<Prog> l = data.get(id);
        if (l == null) return null;
        long now = System.currentTimeMillis();
        Prog cur = null, next = null;
        for (Prog p : l) {
            if (p.start <= now && p.stop > now) cur = p;
            else if (p.start > now && (next == null || p.start < next.start)) next = p;
        }
        if (cur == null && next == null) return null;
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.FRANCE);
        StringBuilder sb = new StringBuilder();
        if (cur != null) sb.append("▶ ").append(hm.format(new Date(cur.start))).append("  ").append(cur.title);
        if (next != null) {
            if (sb.length() > 0) sb.append('\n');
            sb.append("   ").append(hm.format(new Date(next.start))).append("  ").append(next.title);
        }
        return sb.toString();
    }
}
