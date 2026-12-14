package com.ali.tvturk;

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
        public String id;
        public String name;
        public String logo;
        public String epgId;
        /** Groupe protégé par le code PIN parental. */
        public boolean locked;
        public String group = "Autres";

        /** Clé stable pour favoris et récents. */
        public String key() {
            return id != null && id.length() > 0 ? id : name;
        }
        public List<Stream> streams = new ArrayList<Stream>();
    }

    /** Catégories autorisées pour l'abonné (null = toutes). Rempli depuis le code de connexion. */
    public static volatile java.util.Set<String> allowedGroups = null;

    public List<Channel> channels = new ArrayList<Channel>();
    public String startChannel;
    /** Adresses des guides des programmes (XMLTV, .xml ou .xml.gz). */
    public List<String> guides = new ArrayList<String>();
    /** Profil enfant : les groupes protégés par PIN sont retirés. */
    public static volatile boolean kidsMode = false;
    public long commandId;
    public String commandAction;
    public String commandChannel;
    public int checkMinutes = 2;
    public String raw;

    /** Réglages propres à l'abonné : chaînes déplacées (id -> "Groupe/Sous") et masquées. */
    public static volatile java.util.Map<String, String> moves = new java.util.HashMap<String, String>();
    public static volatile java.util.Set<String> hidden = new java.util.HashSet<String>();

    private static boolean groupAllowed(java.util.Set<String> set, String g, String sub) {
        return set.contains(g) || (sub.length() > 0 && set.contains(g + "/" + sub));
    }

    /** Catalogue géré depuis la page de gestion (groupes, sous-catégories, chaînes). */
    private static Config parseCatalogue(JSONObject o, String raw) throws Exception {
        Config c = new Config();
        c.raw = raw;
        c.startChannel = o.optString("startChannel", null);
        c.checkMinutes = Math.max(1, Math.min(60, o.optInt("checkMinutes", 10)));
        final List<String> order = new ArrayList<String>();
        JSONArray gs = o.optJSONArray("groupes");
        if (gs != null) for (int i = 0; i < gs.length(); i++) {
            JSONObject g = gs.getJSONObject(i);
            String gn = g.getString("nom");
            order.add(gn);
            JSONArray sous = g.optJSONArray("sous");
            if (sous != null) for (int k = 0; k < sous.length(); k++) order.add(gn + "/" + sous.getString(k));
        }
        java.util.Set<String> off = new java.util.HashSet<String>();
        JSONArray gc = o.optJSONArray("groupesCoupes");
        if (gc != null) for (int i = 0; i < gc.length(); i++) off.add(gc.optString(i));
        java.util.Set<String> pinSet = new java.util.HashSet<String>();
        JSONArray gp = o.optJSONArray("groupesPin");
        if (gp != null) for (int i = 0; i < gp.length(); i++) pinSet.add(gp.optString(i));
        JSONArray gu = o.optJSONArray("guides");
        if (gu != null) for (int i = 0; i < gu.length(); i++) {
            String u = gu.optString(i, "").trim();
            if (u.startsWith("http")) c.guides.add(u);
        }
        boolean kids = kidsMode;
        java.util.Set<String> allowed = allowedGroups;
        java.util.Map<String, String> mv = moves;
        java.util.Set<String> hid = hidden;
        final java.util.Map<Channel, Integer> rank = new java.util.HashMap<Channel, Integer>();
        JSONArray arr = o.getJSONArray("chaines");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject ch = arr.getJSONObject(i);
            if (!ch.optBoolean("actif", true)) continue;
            String id = ch.optString("id", "c" + i);
            if (hid.contains(id)) continue;
            String g = ch.optString("groupe", "Autres"), sub = ch.optString("sous", "");
            String m = mv.get(id);
            if (m != null && m.length() > 0) {
                int slash = m.indexOf('/');
                g = slash < 0 ? m : m.substring(0, slash);
                sub = slash < 0 ? "" : m.substring(slash + 1);
            }
            if (groupAllowed(off, g, sub)) continue;
            if (allowed != null && !groupAllowed(allowed, g, sub)) continue;
            boolean lockedCh = groupAllowed(pinSet, g, sub);
            if (lockedCh && kids) continue;
            Channel channel = new Channel();
            channel.id = id;
            channel.locked = lockedCh;
            String ep = ch.optString("epg", "").trim();
            if (ep.length() > 0) channel.epgId = ep;
            channel.name = ch.getString("nom");
            String lg = ch.optString("logo", "");
            if (lg.startsWith("http")) channel.logo = lg;
            channel.group = sub.length() > 0 ? g + " › " + sub : g;
            String ua = ch.optString("ua", null), ref = ch.optString("referer", null);
            JSONArray urls = ch.optJSONArray("urls");
            if (urls != null) for (int j = 0; j < urls.length(); j++) {
                Stream st = new Stream();
                st.url = urls.getString(j);
                st.userAgent = ua;
                st.referer = ref;
                if (st.url.length() > 8) channel.streams.add(st);
            }
            if (channel.streams.isEmpty()) continue;
            int r = order.indexOf(sub.length() > 0 ? g + "/" + sub : g);
            if (r < 0) r = order.indexOf(g);
            rank.put(channel, r < 0 ? 9999 : r);
            c.channels.add(channel);
        }
        java.util.Collections.sort(c.channels, new java.util.Comparator<Channel>() {
            @Override
            public int compare(Channel a, Channel b) {
                return rank.get(a) - rank.get(b);
            }
        });
        if (c.channels.isEmpty()) throw new Exception("aucune chaîne");
        JSONObject cmd = o.optJSONObject("command");
        if (cmd != null) {
            c.commandId = cmd.optLong("id", 0);
            c.commandAction = cmd.optString("action", "none");
            c.commandChannel = cmd.optString("channel", null);
        }
        return c;
    }

    public static Config parse(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        JSONObject fields = o.optJSONObject("fields");
        if (fields != null) {
            // document Firestore : le catalogue est dans le champ texte "json"
            return parse(fields.getJSONObject("json").getString("stringValue"));
        }
        if (o.has("chaines")) return parseCatalogue(o, json);
        Config c = new Config();
        c.raw = json;
        c.startChannel = o.optString("startChannel", null);
        c.checkMinutes = Math.max(1, Math.min(60, o.optInt("checkMinutes", 2)));
        java.util.Set<String> off = new java.util.HashSet<String>();
        JSONArray dg = o.optJSONArray("disabledGroups");
        if (dg != null) for (int i = 0; i < dg.length(); i++) off.add(dg.optString(i));
        java.util.Set<String> allowed = allowedGroups;
        JSONArray arr = o.getJSONArray("channels");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject ch = arr.getJSONObject(i);
            if (!ch.optBoolean("enabled", true)) continue;
            Channel channel = new Channel();
            channel.name = ch.getString("name");
            channel.group = ch.optString("group", "TR Autres");
            if (off.contains(channel.group)) continue;
            if (allowed != null && !allowed.contains(channel.group)) continue;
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
            // catégories de l'abonné introuvables : on montre la liste complète plutôt que de planter
            java.util.Set<String> keep = allowedGroups;
            allowedGroups = null;
            try {
                return parse(readAll(ctx.getAssets().open("config.json")));
            } catch (Exception e2) {
                throw new RuntimeException(e2);
            } finally {
                allowedGroups = keep;
            }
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
            if (a.locked != b.locked || !eq(a.epgId, b.epgId) || !eq(a.logo, b.logo)) return false;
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
