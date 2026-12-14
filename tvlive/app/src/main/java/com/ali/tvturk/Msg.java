package com.ali.tvturk;

/** Messages affichés sur la box (turc puis français). */
final class Msg {
    private Msg() {}

    static final String LOADING = "Yükleniyor…\nChargement…";
    static final String NO_INTERNET = "İnternet bağlantısı yok. Bekleniyor…\nPas de connexion Internet. Nouvelle tentative…";
    static final String WAITING = "Yayın bekleniyor…\nAucune chaîne ne répond, nouvel essai dans 30 s…";
    static final String UNAVAILABLE = "Bu kanal şu an yayında değil.\nChaîne indisponible pour le moment.";
    static final String GEO = "Bu kanal bölgenizde engelli.\nChaîne bloquée dans votre pays (géo-blocage).";
    static final String NOT_FOUND = "Yayın adresi bulunamadı.\nLien de la chaîne introuvable.";
    static final String NEXT = "\n→ Sonraki kanal / Chaîne suivante…";
    static final String EXPIRED = "Aboneliğiniz sona erdi.\nAbonnement expiré. Contactez votre fournisseur.";

    /** kind : 0 = indisponible, 1 = bloqué (403/451), 2 = introuvable (404/410). */
    static String failText(int kind) {
        String base = kind == 1 ? GEO : kind == 2 ? NOT_FOUND : UNAVAILABLE;
        return base + NEXT;
    }
}
