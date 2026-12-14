package com.ali.tvturk;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import org.json.JSONArray;
import org.json.JSONObject;

import android.os.Build;
import android.provider.Settings;
import java.io.OutputStream;

/** Codes de connexion : un code par personne, vérifié dans Firestore (collection "codes"). */
public final class Licence {
    private static final String BASE =
            "https://firestore.googleapis.com/v1/projects/tv-source-4ee6b/databases/(default)/documents/codes/";
    private static final long RECHECK_MS = 9L * 60 * 1000;

    /** Vrai si la dernière revérification a changé les catégories autorisées. */
    public static volatile boolean groupsChanged = false;

    public static final int OK = 0, REFUSED = 1, NETWORK = 2, FULL = 3, EXPIRED = 4;

    private Licence() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("licence", Context.MODE_PRIVATE);
    }

    public static boolean isActive(Context c) {
        return prefs(c).getString("code", null) != null;
    }

    public static String owner(Context c) {
        return prefs(c).getString("owner", "");
    }

    /** Identifiant de cette box, tel qu'il apparaît dans la liste "box" du code. */
    public static String boxId(Context c) {
        String id = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        return (id == null ? "inconnu" : id) + " " + Build.MANUFACTURER + " " + Build.MODEL;
    }

    private static String read(HttpURLConnection con) throws Exception {
        InputStream in = con.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    /**
     * Vérifie le code dans Firestore et inscrit cette box si register est vrai et qu'il reste de la place.
     * Résultat : OK, REFUSED (inconnu, désactivé ou box retirée), FULL (plus de place) ou NETWORK.
     */
    public static int check(Context c, String code, boolean register, String[] ownerOut) {
        if (code == null || !code.matches("[0-9A-Za-z]{4,20}")) return REFUSED;
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(BASE + code).openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(10000);
            int status = con.getResponseCode();
            if (status == 404 || status == 403) return REFUSED;
            if (status != 200) return NETWORK;
            JSONObject f = new JSONObject(read(con)).optJSONObject("fields");
            con.disconnect();
            con = null;
            if (f == null) return REFUSED;
            JSONObject actif = f.optJSONObject("actif");
            if (actif == null || !actif.optBoolean("booleanValue", false)) return REFUSED;
            JSONObject exp = f.optJSONObject("expire");
            if (exp != null && exp.has("timestampValue")) {
                Long t = parseTime(exp.optString("timestampValue"));
                if (t != null && t < System.currentTimeMillis()) return EXPIRED;
            }
            if (ownerOut != null) ownerOut[0] = (str(f, "prenom") + " " + str(f, "nom")).trim();
            if (ownerOut != null && ownerOut.length > 1) ownerOut[1] = perso(f);

            int max = 1;
            JSONObject m = f.optJSONObject("max");
            if (m != null) max = (int) m.optLong("integerValue", 1);
            JSONArray boxes = new JSONArray();
            JSONObject b = f.optJSONObject("box");
            if (b != null && b.optJSONObject("arrayValue") != null) {
                JSONArray vals = b.optJSONObject("arrayValue").optJSONArray("values");
                if (vals != null) for (int k = 0; k < vals.length(); k++) {
                    boxes.put(vals.getJSONObject(k).optString("stringValue", ""));
                }
            }
            String me = boxId(c);
            for (int k = 0; k < boxes.length(); k++) if (me.equals(boxes.getString(k))) return OK;
            if (!register) return REFUSED;
            if (boxes.length() >= max) return FULL;
            return addBox(code, boxes, me) ? OK : NETWORK;
        } catch (Exception e) {
            return NETWORK;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static boolean addBox(String code, JSONArray boxes, String me) throws Exception {
        JSONArray vals = new JSONArray();
        for (int k = 0; k < boxes.length(); k++) vals.put(new JSONObject().put("stringValue", boxes.getString(k)));
        vals.put(new JSONObject().put("stringValue", me));
        JSONObject body = new JSONObject().put("fields", new JSONObject()
                .put("box", new JSONObject().put("arrayValue", new JSONObject().put("values", vals))));
        HttpURLConnection con = (HttpURLConnection) new URL(BASE + code
                + "?updateMask.fieldPaths=box&currentDocument.exists=true").openConnection();
        try {
            con.setConnectTimeout(10000);
            con.setReadTimeout(10000);
            con.setRequestMethod("POST");
            con.setRequestProperty("X-HTTP-Method-Override", "PATCH");
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            con.setDoOutput(true);
            OutputStream os = con.getOutputStream();
            os.write(body.toString().getBytes("UTF-8"));
            os.close();
            return con.getResponseCode() == 200;
        } finally {
            con.disconnect();
        }
    }

    /** Liste Firestore de textes, jointe par des retours à la ligne ; null si le champ est absent. */
    private static String list(JSONObject f, String k) {
        JSONObject o = f.optJSONObject(k);
        if (o == null || o.optJSONObject("arrayValue") == null) return null;
        JSONArray vals = o.optJSONObject("arrayValue").optJSONArray("values");
        StringBuilder sb = new StringBuilder();
        if (vals != null) for (int i = 0; i < vals.length(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(vals.optJSONObject(i).optString("stringValue", ""));
        }
        return sb.toString();
    }

    /** Réglages propres à la personne (groupes visibles, chaînes déplacées et masquées), en JSON. */
    private static String perso(JSONObject f) throws Exception {
        JSONObject p = new JSONObject();
        String g = list(f, "groupes");
        if (g != null) p.put("groupes", g);
        String h = list(f, "masquees");
        if (h != null) p.put("masquees", h);
        JSONObject mv = new JSONObject();
        JSONObject d = f.optJSONObject("deplacements");
        if (d != null && d.optJSONObject("mapValue") != null) {
            JSONObject mf = d.optJSONObject("mapValue").optJSONObject("fields");
            if (mf != null) {
                java.util.Iterator<String> it = mf.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    mv.put(k, mf.getJSONObject(k).optString("stringValue", ""));
                }
            }
        }
        p.put("deplacements", mv);
        String pin = str(f, "pin");
        if (pin.length() > 0) p.put("pin", pin);
        JSONArray profs = new JSONArray();
        JSONObject pr = f.optJSONObject("profils");
        if (pr != null && pr.optJSONObject("arrayValue") != null) {
            JSONArray vals = pr.optJSONObject("arrayValue").optJSONArray("values");
            if (vals != null) for (int i = 0; i < vals.length(); i++) {
                JSONObject mvf = vals.getJSONObject(i).optJSONObject("mapValue");
                JSONObject ff = mvf == null ? null : mvf.optJSONObject("fields");
                if (ff == null) continue;
                String nom = str(ff, "nom");
                if (nom.length() == 0) continue;
                JSONObject en = ff.optJSONObject("enfant");
                profs.put(new JSONObject().put("nom", nom).put("enfant", en != null && en.optBoolean("booleanValue", false)));
            }
        }
        p.put("profils", profs);
        return p.toString();
    }

    private static java.util.Set<String> lines(String s) {
        java.util.Set<String> set = new java.util.HashSet<String>();
        if (s != null) for (String x : s.split("\n")) if (x.trim().length() > 0) set.add(x.trim());
        return set;
    }

    /** Applique à Config les réglages de la personne enregistrés. */
    public static void applyGroups(Context c) {
        String raw = prefs(c).getString("groupes", null);
        java.util.Set<String> allowed = null;
        java.util.Set<String> hidden = new java.util.HashSet<String>();
        java.util.Map<String, String> moves = new java.util.HashMap<String, String>();
        if (raw != null) {
            try {
                JSONObject p = new JSONObject(raw);
                if (p.has("groupes")) allowed = lines(p.getString("groupes"));
                hidden = lines(p.optString("masquees", null));
                JSONObject mv = p.optJSONObject("deplacements");
                if (mv != null) {
                    java.util.Iterator<String> it = mv.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        moves.put(k, mv.getString(k));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        Config.allowedGroups = allowed;
        Config.hidden = hidden;
        Config.moves = moves;
    }

    /** Signale une chaîne en panne (au plus une fois toutes les 6 h par chaîne). */
    public static void report(final Context c, final String chaine, final String url) {
        final SharedPreferences p = c.getSharedPreferences("signal", Context.MODE_PRIVATE);
        long last = p.getLong(chaine, 0);
        if (System.currentTimeMillis() - last < 6L * 3600 * 1000) return;
        p.edit().putLong(chaine, System.currentTimeMillis()).apply();
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection con = null;
                try {
                    java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT);
                    iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                    String code = prefs(c).getString("code", "");
                    JSONObject f = new JSONObject()
                            .put("chaine", new JSONObject().put("stringValue", cut(chaine, 99)))
                            .put("url", new JSONObject().put("stringValue", cut(url, 599)))
                            .put("code", new JSONObject().put("stringValue", cut(code, 29)))
                            .put("quand", new JSONObject().put("timestampValue", iso.format(new java.util.Date())));
                    con = (HttpURLConnection) new URL(BASE.replace("/codes/", "/signalements")).openConnection();
                    con.setConnectTimeout(10000);
                    con.setReadTimeout(10000);
                    con.setRequestMethod("POST");
                    con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    con.setDoOutput(true);
                    OutputStream os = con.getOutputStream();
                    os.write(new JSONObject().put("fields", f).toString().getBytes("UTF-8"));
                    os.close();
                    con.getResponseCode();
                } catch (Exception ignored) {
                } finally {
                    if (con != null) con.disconnect();
                }
            }
        }).start();
    }

    /** "2026-12-31T23:00:00Z" (fractions éventuelles) -> millisecondes, null si illisible. */
    static Long parseTime(String v) {
        try {
            String x = v.replaceAll("\\.[0-9]+", "");
            java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT);
            iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return iso.parse(x).getTime();
        } catch (Exception e) {
            return null;
        }
    }

    /** Vrai (une seule fois) si le dernier contrôle a trouvé l'abonnement expiré. */
    public static boolean takeExpired(Context c) {
        SharedPreferences p = prefs(c);
        boolean e = p.getBoolean("expired", false);
        if (e) p.edit().remove("expired").apply();
        return e;
    }

    private static final long BEAT_MS = 10L * 60 * 1000;

    /** Dernière connexion : écrit connexions/{code_androidId} au plus toutes les 10 min. */
    public static void heartbeat(final Context c, final String chaine, final String version) {
        final SharedPreferences p = prefs(c);
        final String code = p.getString("code", null);
        if (code == null) return;
        if (System.currentTimeMillis() - p.getLong("beatAt", 0) < BEAT_MS) return;
        p.edit().putLong("beatAt", System.currentTimeMillis()).apply();
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection con = null;
                try {
                    String aid = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
                    if (aid == null) aid = "inconnu";
                    aid = aid.replaceAll("[^0-9A-Za-z]", "");
                    java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT);
                    iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                    JSONObject f = new JSONObject()
                            .put("code", new JSONObject().put("stringValue", code))
                            .put("box", new JSONObject().put("stringValue", cut(boxId(c), 199)))
                            .put("chaine", new JSONObject().put("stringValue", cut(chaine, 99)))
                            .put("version", new JSONObject().put("stringValue", cut(version, 19)))
                            .put("quand", new JSONObject().put("timestampValue", iso.format(new java.util.Date())));
                    con = (HttpURLConnection) new URL(BASE.replace("/codes/", "/connexions/") + code + "_" + cut(aid, 40)).openConnection();
                    con.setConnectTimeout(10000);
                    con.setReadTimeout(10000);
                    con.setRequestMethod("POST");
                    con.setRequestProperty("X-HTTP-Method-Override", "PATCH");
                    con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    con.setDoOutput(true);
                    OutputStream os = con.getOutputStream();
                    os.write(new JSONObject().put("fields", f).toString().getBytes("UTF-8"));
                    os.close();
                    con.getResponseCode();
                } catch (Exception ignored) {
                } finally {
                    if (con != null) con.disconnect();
                }
            }
        }).start();
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    /** Code PIN parental de la personne ("0000" si non défini). */
    public static String pin(Context c) {
        try {
            String v = new JSONObject(prefs(c).getString("groupes", "{}")).optString("pin", "");
            return v.length() > 0 ? v : "0000";
        } catch (Exception e) {
            return "0000";
        }
    }

    /** Profils famille définis dans la page : [{nom, enfant}]. */
    public static JSONArray profiles(Context c) {
        try {
            JSONArray a = new JSONObject(prefs(c).getString("groupes", "{}")).optJSONArray("profils");
            return a == null ? new JSONArray() : a;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public static String groups(Context c) {
        return prefs(c).getString("groupes", null);
    }

    private static String str(JSONObject f, String k) {
        JSONObject o = f.optJSONObject(k);
        return o == null ? "" : o.optString("stringValue", "");
    }

    public static void save(Context c, String code, String owner, String groupes) {
        prefs(c).edit().putString("code", code).putString("owner", owner).putString("groupes", groupes)
                .putLong("checkedAt", System.currentTimeMillis()).apply();
        applyGroups(c);
    }

    public static void clear(Context c) {
        prefs(c).edit().clear().apply();
    }

    /** Revérifie le code enregistré (au plus toutes les 6 h). Vrai si le code a été retiré. */
    public static boolean recheckRevoked(Context c) {
        SharedPreferences p = prefs(c);
        String code = p.getString("code", null);
        if (code == null) return true;
        if (System.currentTimeMillis() - p.getLong("checkedAt", 0) < RECHECK_MS) return false;
        String[] owner = new String[2];
        int r = check(c, code, false, owner);
        if (r == REFUSED || r == EXPIRED) {
            clear(c);
            if (r == EXPIRED) p.edit().putBoolean("expired", true).apply();
            return true;
        }
        if (r == OK) {
            String before = groups(c);
            save(c, code, owner[0], owner[1]);
            String after = groups(c);
            groupsChanged = before == null ? after != null : !before.equals(after);
        }
        return false;
    }
}
