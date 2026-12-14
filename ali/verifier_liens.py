"""Vérifie chaque jour les liens de ali/config.json.

- Met les liens qui marchent en premier (l'application essaie les liens dans l'ordre).
- Si aucun lien d'une chaîne ne marche, cherche la même chaîne dans les listes publiques
  iptv-org et ajoute les liens trouvés en secours, à la fin (maximum 4 liens par chaîne).
- Ne supprime et ne désactive jamais rien : le serveur de GitHub est aux États-Unis,
  certaines chaînes peuvent y être bloquées alors qu'elles marchent en France.
- Écrit un résumé dans ali/rapport.md.
"""
import json
import re
import sys
import concurrent.futures as cf
import urllib.request

CONFIG = "ali/config.json"
RAPPORT = "ali/rapport.md"
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
SOURCES = {
    "TR": "https://iptv-org.github.io/iptv/countries/tr.m3u",
    "FR": "https://iptv-org.github.io/iptv/countries/fr.m3u",
}
MAX_URLS = 4


def url_of(u):
    return u["url"] if isinstance(u, dict) else u


def works(url, ua=None, referer=None):
    headers = {"User-Agent": ua or UA}
    if referer:
        headers["Referer"] = referer
    try:
        req = urllib.request.Request(url, headers=headers)
        with urllib.request.urlopen(req, timeout=12) as r:
            return r.status == 200 and b"#EXTM3U" in r.read(4096)
    except Exception:
        return False


def norm(name):
    name = name.lower()
    name = re.sub(r"\b(hd|fhd|uhd|4k|tv)\b", "", name)
    return re.sub(r"[^a-z0-9çğıöşü]", "", name)


def load_sources():
    found = {}
    for country, src in SOURCES.items():
        try:
            text = urllib.request.urlopen(urllib.request.Request(src, headers={"User-Agent": UA}), timeout=30).read().decode("utf-8", "ignore")
        except Exception as e:
            print("source indisponible", src, e)
            continue
        name = None
        for line in text.splitlines():
            line = line.strip()
            if line.startswith("#EXTINF"):
                name = line.rsplit(",", 1)[-1]
                name = re.sub(r"\s*\(.*?\)|\s*\[.*?\]", "", name).strip()
            elif line and not line.startswith("#") and name:
                found.setdefault((country, norm(name)), []).append(line)
                name = None
    return found


def main():
    cfg = json.load(open(CONFIG, encoding="utf-8"))
    chans = cfg["channels"]
    tasks = {}
    with cf.ThreadPoolExecutor(32) as ex:
        for i, ch in enumerate(chans):
            for j, u in enumerate(ch.get("urls", [])):
                ua = (u.get("userAgent") if isinstance(u, dict) else None) or ch.get("userAgent")
                ref = (u.get("referer") if isinstance(u, dict) else None) or ch.get("referer")
                tasks[(i, j)] = ex.submit(works, url_of(u), ua, ref)
        ok = {k: f.result() for k, f in tasks.items()}

    sources = None
    dead, fixed, reordered = [], [], 0
    with cf.ThreadPoolExecutor(16) as ex:
        for i, ch in enumerate(chans):
            urls = ch.get("urls", [])
            good = [u for j, u in enumerate(urls) if ok.get((i, j))]
            bad = [u for j, u in enumerate(urls) if not ok.get((i, j))]
            new = good + bad
            if new != urls:
                reordered += 1
            if not good:
                if sources is None:
                    sources = load_sources()
                country = "FR" if ch.get("group", "").startswith("FR") else "TR"
                known = {url_of(u) for u in new}
                cands = [c for c in sources.get((country, norm(ch["name"])), []) if c not in known]
                results = list(ex.map(works, cands))
                added = [c for c, r in zip(cands, results) if r][: max(0, MAX_URLS - len(new))]
                new += added
                (fixed if added else dead).append(ch["name"] + (f" (+{len(added)} lien)" if added else ""))
            ch["urls"] = new

    json.dump(cfg, open(CONFIG, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    total = len(chans)
    with open(RAPPORT, "w", encoding="utf-8") as f:
        f.write("# Rapport des liens\n\n")
        f.write(f"{total - len(dead) - len(fixed)} chaînes sur {total} ont au moins un lien qui marche depuis GitHub.\n\n")
        f.write(f"Liens remis en ordre : {reordered} chaînes.\n\n")
        f.write("## Réparées avec un nouveau lien\n\n" + ("".join(f"- {n}\n" for n in fixed) or "aucune\n") + "\n")
        f.write("## Sans lien qui marche (peut-être bloquées hors de France ou de Turquie)\n\n" + ("".join(f"- {n}\n" for n in dead) or "aucune\n"))
    print(open(RAPPORT, encoding="utf-8").read())


if __name__ == "__main__":
    sys.exit(main())
