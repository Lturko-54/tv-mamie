package com.mamie.tvturk;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** Liste des chaînes et commande à distance, lues depuis le fichier config.json. */
public class Config {

    /** Adresse du fichier de réglages modifiable à distance. */
    public static final String REMOTE_URL = BuildInfo.REMOTE_URL;

    public static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static class Stream {
        public String url;
        public String userAgent;
        public String referer;
    }

    public static class Channel {
        public String name;
        public List<Stream> streams = new ArrayList<Stream>();
    }

    public List<Channel> channels = new ArrayList<Channel>();
    public String startChannel;
    public long commandId;
    public String commandAction;
    public String commandChannel;
    public int checkMinutes = 2;
    /** Qualité maximale (hauteur d'image) ; 0 = laisser le lecteur choisir. */
    public int maxHeight = 1080;
    public String raw;

    public static Config parse(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        Config c = new Config();
        c.raw = json;
        c.startChannel = o.optString("startChannel", null);
        c.checkMinutes = Math.max(1, Math.min(60, o.optInt("checkMinutes", 2)));
        c.maxHeight = Math.max(0, o.optInt("maxHeight", 1080));
        JSONArray arr = o.getJSONArray("channels");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject ch = arr.getJSONObject(i);
            if (!ch.optBoolean("enabled", true)) continue;
            Channel channel = new Channel();
            channel.name = ch.getString("name");
            JSONArray urls = ch.optJSONArray("urls");
            String ua = ch.optString("userAgent", null);
            String ref = ch.optString("referer", null);
            if (urls != null) {
                for (int j = 0; j < urls.length(); j++) {
                    Object u = urls.get(j);
                    Stream s = new Stream();
                    if (u instanceof JSONObject) {
                        JSONObject uo = (JSONObject) u;
                        s.url = uo.getString("url");
                        s.userAgent = uo.optString("userAgent", ua);
                        s.referer = uo.optString("referer", ref);
                    } else {
                        s.url = String.valueOf(u);
                        s.userAgent = ua;
                        s.referer = ref;
                    }
                    if (s.url != null && s.url.length() > 8) channel.streams.add(s);
                }
            }
            String single = ch.optString("url", null);
            if (single != null && single.length() > 8) {
                Stream s = new Stream();
                s.url = single;
                s.userAgent = ua;
                s.referer = ref;
                channel.streams.add(s);
            }
            if (!channel.streams.isEmpty()) c.channels.add(channel);
        }
        if (c.channels.isEmpty()) throw new Exception("aucune chaîne");
        JSONObject cmd = o.optJSONObject("command");
        if (cmd != null) {
            c.commandId = cmd.optLong("id", 0);
            c.commandAction = cmd.optString("action", "none");
            c.commandChannel = cmd.optString("channel", null);
        }
        return c;
    }

    private static File cacheFile(Context ctx) {
        return new File(ctx.getFilesDir(), "config_cache.json");
    }

    /** Dernière liste valide reçue, sinon la liste intégrée à l'application. */
    public static Config loadLocal(Context ctx) {
        try {
            File f = cacheFile(ctx);
            if (f.exists()) return parse(readAll(new FileInputStream(f)));
        } catch (Exception ignored) {
        }
        try {
            return parse(readAll(ctx.getAssets().open("config.json")));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void saveLocal(Context ctx, Config c) {
        try {
            File tmp = new File(ctx.getFilesDir(), "config_cache.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(c.raw.getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            tmp.renameTo(cacheFile(ctx));
        } catch (Exception ignored) {
        }
    }

    public static void clearLocal(Context ctx) {
        cacheFile(ctx).delete();
    }

    /** Télécharge le fichier de réglages en ligne (appel bloquant, hors thread principal). */
    public static Config fetchRemote() throws Exception {
        HttpURLConnection con = null;
        try {
            URL url = new URL(REMOTE_URL + (REMOTE_URL.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis());
            con = (HttpURLConnection) url.openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(15000);
            con.setUseCaches(false);
            con.setRequestProperty("Cache-Control", "no-cache");
            con.setRequestProperty("User-Agent", "TurkTV/1.0");
            int code = con.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            return parse(readAll(con.getInputStream()));
        } finally {
            if (con != null) con.disconnect();
        }
    }

    /**
     * Si le lien est une liste multi-qualités (HLS), renvoie la meilleure qualité
     * dont la hauteur ne dépasse pas maxHeight. En cas de doute, renvoie le lien d'origine.
     */
    public static String pickVariant(String url, java.util.Map<String, String> headers, int maxHeight) {
        if (maxHeight <= 0) return url;
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(8000);
            con.setReadTimeout(8000);
            for (java.util.Map.Entry<String, String> e : headers.entrySet()) con.setRequestProperty(e.getKey(), e.getValue());
            if (con.getResponseCode() != 200) return url;
            InputStream in = con.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bos.size() < 256 * 1024) bos.write(buf, 0, n);
            in.close();
            String text = new String(bos.toByteArray(), "UTF-8");
            if (!text.contains("#EXT-X-STREAM-INF")) return url;
            // son séparé de l'image : on ne touche à rien
            if (text.contains("TYPE=AUDIO") && text.contains("URI=")) return url;
            URL base = con.getURL();
            String[] lines = text.split("\\r?\\n");
            String best = null, lowest = null;
            long bestBw = -1;
            int lowestH = Integer.MAX_VALUE;
            for (int i = 0; i < lines.length; i++) {
                String l = lines[i].trim();
                if (!l.startsWith("#EXT-X-STREAM-INF")) continue;
                int h = attrHeight(l);
                long bw = attrLong(l, "BANDWIDTH=");
                String uri = null;
                for (int j = i + 1; j < lines.length; j++) {
                    String u = lines[j].trim();
                    if (u.length() == 0 || u.startsWith("#")) continue;
                    uri = u;
                    break;
                }
                if (uri == null || h <= 0) return url; // qualité inconnue : on laisse faire le lecteur
                String abs = new URL(base, uri).toString();
                if (h <= maxHeight && bw > bestBw) {
                    bestBw = bw;
                    best = abs;
                }
                if (h < lowestH) {
                    lowestH = h;
                    lowest = abs;
                }
            }
            if (best != null) return best;
            return lowest != null ? lowest : url;
        } catch (Exception e) {
            return url;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static int attrHeight(String l) {
        int i = l.indexOf("RESOLUTION=");
        if (i < 0) return -1;
        String r = l.substring(i + 11).split(",")[0];
        int x = r.indexOf('x');
        try {
            return x < 0 ? -1 : Integer.parseInt(r.substring(x + 1).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static long attrLong(String l, String key) {
        int i = l.indexOf(key);
        if (i < 0) return 0;
        try {
            return Long.parseLong(l.substring(i + key.length()).split(",")[0].trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static String readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    /** Même liste de chaînes (noms et liens) ? */
    public boolean sameChannels(Config other) {
        if (other == null || other.channels.size() != channels.size()) return false;
        for (int i = 0; i < channels.size(); i++) {
            Channel a = channels.get(i), b = other.channels.get(i);
            if (!a.name.equals(b.name) || a.streams.size() != b.streams.size()) return false;
            for (int j = 0; j < a.streams.size(); j++) {
                Stream x = a.streams.get(j), y = b.streams.get(j);
                if (!x.url.equals(y.url)) return false;
                if (!eq(x.userAgent, y.userAgent) || !eq(x.referer, y.referer)) return false;
            }
        }
        return true;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    public int indexOf(String name) {
        if (name == null) return -1;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).name.equalsIgnoreCase(name.trim())) return i;
        }
        return -1;
    }
}
