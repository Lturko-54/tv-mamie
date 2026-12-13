# Türk TV

Application Android TV très simple pour la Mi Box S : chaînes turques en plein écran, changement de chaîne avec Haut et Bas, volume normal, pas de sortie possible par erreur.

## Installer sur la box

1. Sur la box : Paramètres > Préférences de l'appareil > Sécurité et restrictions > Sources inconnues > autoriser « Send Files to TV ».
2. Envoyer `TurkTV.apk` depuis le téléphone avec Send Files to TV, puis l'installer.
3. Lancer « Türk TV » une première fois.
4. Désactiver l'économiseur d'écran et la mise en veille automatique (Paramètres > Préférences de l'appareil > Économiseur d'écran).

## Télécommande

- Haut / Bas (ou CH+ / CH-) : chaîne suivante / précédente.
- Volume : normal.
- OK : affiche le nom de la chaîne.
- Retour, Menu et les autres touches : sans effet.
- Si l'application est quittée par erreur, elle revient toute seule au bout de 10 secondes.
- Menu caché : 5 appuis sur Retour puis OK.

## Tester sur un téléphone Android

Installer `TurkTV.apk` sur le téléphone (autoriser l'installation depuis l'application qui l'ouvre), de préférence en Wi-Fi : un flux consomme 1 à 3 Go par heure.

- Glisser vers le haut : chaîne suivante ; vers le bas : précédente.
- Toucher l'écran : nom de la chaîne.
- Appui de 3 secondes : menu caché (Infos montre les chaînes en panne).
- Bouton ou geste Accueil pour sortir : sur téléphone, l'application ne revient pas toute seule et ne devient jamais l'écran d'accueil.

## Régler à distance : `config.json`

La box relit `config.json` toutes les 2 minutes (GitHub peut ajouter jusqu'à 5 minutes de délai). Pour le modifier depuis le téléphone : ouvrir `config.json` sur GitHub, appuyer sur le crayon, modifier, puis « Commit changes ».

Chaînes : la liste `channels`, dans l'ordre d'affichage. Chaque chaîne a un nom et un ou plusieurs liens (le deuxième sert de secours). Pour cacher une chaîne sans l'effacer, ajouter `"enabled": false`.

```json
{ "name": "Kanal D", "urls": ["https://lien-principal.m3u8", "https://lien-secours.m3u8"] }
```

Ordre ponctuel à la box : augmenter `command.id` de 1 (par exemple de 3 à 4) et choisir l'action.

| action | effet |
|---|---|
| `reload` | recharge la liste et relance la chaîne en cours |
| `restart` | redémarre l'application |
| `play` | lance la chaîne indiquée dans `channel`, par exemple `"channel": "TRT 1"` |
| `unlock` | ouvre le menu caché et coupe le retour automatique pendant 1 heure |

```json
"command": { "id": 4, "action": "play", "channel": "TRT 1" }
```

Le fichier doit rester du JSON valide (guillemets, virgules). S'il est invalide, la box garde simplement l'ancienne liste.

## Recompiler l'APK

GitHub compile l'application tout seul à chaque modification du code (onglet Actions) et publie une APK non signée dans les Releases (`TurkTV-unsigned.apk`). Pour qu'elle s'installe par-dessus la version de la box, il faut la signer avec `keystore.jks` (jamais publié ici) :

```bash
zipalign -f 4 TurkTV-unsigned.apk aligned.apk
apksigner sign --ks keystore.jks --ks-key-alias tv --out TurkTV.apk aligned.apk
```

L'application utilise le lecteur ExoPlayer (Media3) : qualité adaptée automatiquement entre 720p et `maxHeight`, retour au direct en cas de retard, redémarrage automatique chaque nuit vers 4 h.
