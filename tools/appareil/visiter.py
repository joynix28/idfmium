#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Passe par chaque écran sur un téléphone simulé, prend une photo de chacun, et vérifie l'essentiel en chemin.

    visiter.py <apk> <dossier> [guidage|carte|gares|widgets|reglages|maj|demenager]     sans visite nommée : toutes, sauf les deux dernières

Sans clé d'accès, comme une version publique qui vient d'être installée : les horaires viennent de Transitous.
Échoue si l'application s'arrête. Le reste de ce qui manque est écrit dans problemes.txt.
"""
import datetime, re, subprocess, sys, time
from zoneinfo import ZoneInfo
import telephone as t
from telephone import *

HOUILLES = (48.9197, 2.1856); LILLE = (50.6365, 3.0700); BRUXELLES = (50.8455, 4.3570); LISBONNE = (38.7139, -9.1394); ETOILE = (48.8738, 2.2950); CONCORDE = (48.8656, 2.3212)

# --- Les gestes de tous les jours

def fermer():
    """Revient à l'accueil de l'application, d'où que l'on soit."""
    go("TRAFFIC"); tap("Aller", exact=True, low=True, wait=2)
def onglet(nom, attente=2): go("TRAFFIC"); tap(nom, exact=True, low=True, wait=attente)
def aller(lieu, attente):
    """Se déplace, et laisse l'accueil trouver ce qui passe là."""
    ici(*lieu); fermer(); time.sleep(attente)
def chercher(mots, lieu, photo=None, attente=45):
    """Un trajet vers un lieu : écrire, toucher la bonne réponse, attendre les résultats. @param lieu un mot de sa ligne que la question n'a pas."""
    go("NEW"); text(mots); time.sleep(4); tap(lieu, exact=True, must=False, wait=3) or tap(lieu, wait=3); expect(f"trajets vers {mots}", "Partez", seconds=attente); time.sleep(2)
    if photo: shot(photo)
def premier(attente=8):
    """Ouvre le premier trajet proposé."""
    p = find("Partez dans") or find("Partez à") or find("Partez")
    if p: sh(f"input tap {p[0]} {p[1]}"); time.sleep(attente)
    return bool(p)
def demarrer(photo=None): tap("Démarrer", wait=5, must=False); photo and shot(photo); tap("Plus tard", must=False, wait=4)
def arreter(photo=None): tap("Quitter", must=False, wait=2); photo and shot(photo); tap("Arrêter", exact=True, must=False, low=True)
def cartes(nom, must=True):
    """Prend une carte dans la rangée des vignettes, qui défile et s'ouvre sur la carte choisie."""
    for sens in ((900, 300),) * 2 + ((300, 900),) * 5:
        if tap(nom, exact=True, must=False, tries=1): return True
        sh(f"input swipe {sens[0]} 1320 {sens[1]} 1320 250"); time.sleep(1)
    return tap(nom, exact=True, must=must, tries=1)

# --- Les visites

def matin():
    """La nuit, presque rien ne roule : l'horloge du téléphone passe alors au prochain matin, et les vrais horaires de ce matin-là s'affichent."""
    sh("settings put global auto_time 0"); h = datetime.datetime.now(ZoneInfo("Europe/Paris"))
    if 7 <= h.hour < 20: return
    d = h.replace(hour=8, minute=31, second=0) + datetime.timedelta(days=h.hour >= 20); adb("root"); time.sleep(4); adb("wait-for-device"); print("horloge :", sh(f"date -u @{int(d.timestamp())}").strip()); adb("unroot"); time.sleep(4); adb("wait-for-device")
def bienvenue():
    print(adb("install", "-r", APK))
    for c in ("settings put system screen_off_timeout 1800000", "svc power stayon true", "settings put system time_12_24 24", "cmd alarm set-timezone Europe/Paris", "service call alarm 3 s16 Europe/Paris"): sh(c)
    matin(); sh(f"cmd locale set-app-locales {t.PKG} --locales fr-FR"); ici(*HOUILLES); launch(); time.sleep(3); shot("bienvenue"); tap("Commencer"); time.sleep(1); shot("bienvenue-cle"); tap("Plus tard"); shot("bienvenue-permissions")
    for p in ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS"): sh(f"pm grant {t.PKG} android.permission.{p}")
    tap("Continuer"); shot("bienvenue-adresses"); tap("C'est parti", wait=14); shot("accueil")
def ouverture():
    """L'animation d'ouverture, filmée : elle ne se joue qu'en touchant l'icône."""
    sh("input keyevent 3; am force-stop " + t.PKG); time.sleep(2); film = subprocess.Popen(["adb", "shell", "screenrecord --time-limit 8 --size 540x1200 /sdcard/ouverture.mp4"]); time.sleep(1.5)
    sh(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {t.MAIN}"); film.wait(60); time.sleep(1); adb("pull", "/sdcard/ouverture.mp4", f"{t.OUT}/ouverture.mp4"); time.sleep(4); shot("ouverte")
def trajet():
    go("NEW"); shot("recherche-vide"); text("nation"); time.sleep(4); shot("recherche"); tap("Paris 11e", exact=True, wait=3); expect("trajets vers Nation", "Partez", seconds=45); time.sleep(3); shot("resultats"); swipe(); shot("resultats-2"); swipe(700, 1800); swipe(700, 1800)
    tap("Garder", exact=True); time.sleep(1); tap("Partir maintenant"); tap("Partir à", exact=True); time.sleep(1); shot("quand"); back(); tap("Options"); time.sleep(1); shot("options"); back()
    premier(12); shot("trajet"); swipe(1900, 700); time.sleep(1); shot("trajet-etapes"); demarrer("guidage-autoriser"); shot("guidage"); sh("cmd statusbar expand-notifications"); time.sleep(3); shot("notification"); sh("cmd statusbar collapse"); time.sleep(1)
    tap("Étapes", must=False); time.sleep(1); shot("guidage-etapes"); back(); tap("J'y suis", wait=4); shot("guidage-attente"); petite(); tap("Je suis dedans", wait=5); shot("guidage-bord"); arreter("arreter"); fermer(); time.sleep(3); shot("accueil-trajet")
def petite():
    """On quitte l'application en plein guidage : la consigne et la carte restent par-dessus les autres, et sur l'écran verrouillé."""
    sh("input keyevent 3"); time.sleep(6); shot("petite-accueil")
    if "pinned" not in sh("dumpsys activity activities"): problems.append("la petite fenêtre ne s'est pas ouverte")
    sh("am start -a android.settings.SETTINGS"); time.sleep(6); shot("petite-reglages"); sh("am force-stop com.android.settings"); launch(); time.sleep(4); shot("petite-retour")
    sh("input keyevent 223"); time.sleep(3); sh("input keyevent 224"); time.sleep(4); shot("guidage-verrou"); sh("wm dismiss-keyguard"); time.sleep(2); launch()
def avancer(a, b, pas, attente, photos, nom):
    """Le téléphone va de [a] à [b], tout droit."""
    for i in range(1, pas + 1):
        ici(a[0] + (b[0] - a[0]) * i / pas, a[1] + (b[1] - a[1]) * i / pas); time.sleep(attente)
        if i in photos: shot(f"{nom}-{i:02d}")
def marcher():
    """À pied, en temps réel : on descend les Champs-Élysées jusqu'à George V, et la consigne suit chaque pas."""
    a, b = (48.87330, 2.29660), (48.87200, 2.30080); aller(a, 8); chercher("george v", "Paris 8e", "marche-resultats"); p = regard(r"^marche \d+ min$")
    if not p: problems.append("aucun trajet entièrement à pied pour cinq minutes de marche"); return
    sh(f"input tap {p[0]} {p[1]}"); time.sleep(6); demarrer(); shot("marche-depart"); avancer(a, b, 28, 2.4, (7, 14, 21), "marche"); expect("arrivée à pied", "Vous êtes arrivé", "Terminer", seconds=25); shot("marche-arrivee"); tap("Terminer", must=False, wait=2); arreter()
def suivre():
    """Dans le métro : au-dessus de la ligne 1, de l'Étoile à la Concorde, les stations défilent sans toucher l'écran."""
    aller(ETOILE, 10); chercher("concorde", "Paris 8e", "suivre-resultats"); premier(); demarrer(); shot("suivre-depart"); tap("J'y suis", must=False, wait=4); tap("Je suis dedans", must=False, wait=3); shot("suivre-dedans")
    avancer(ETOILE, CONCORDE, 25, 3.5, (6, 13, 20), "suivre"); expect("descente au bon arrêt", "Descendez", "Vous êtes arrivé", "Sortie", "Terminer", seconds=15); shot("suivre-arrivee"); arreter(); ici(*HOUILLES); time.sleep(3); fermer()
def carte():
    swipe(1150, 1950); time.sleep(6); shot("carte"); tap("Choisir la carte"); shot("carte-choix")
    for nom, photo in (("Carto", "carto"), ("Plan IGN", "ign"), ("Vue du ciel", "ciel"), ("En 1950", "1950")): cartes(nom); time.sleep(1); back(); time.sleep(9); shot("carte-" + photo); tap("Choisir la carte")
    cartes("Around"); back(); time.sleep(3)
    for _ in range(2): sh("input swipe 700 700 380 900 250"); time.sleep(.6)
    time.sleep(6); shot("carte-ailleurs"); swipe(1950, 900); time.sleep(1); swipe(1950, 700); shot("accueil-ouvert"); swipe(700, 1900); swipe(300, 1300)
def horaires():
    onglet("Horaires", 5); shot("horaires"); tap("Houilles - Carrières-sur-Seine", exact=True, wait=10); shot("arret"); tap("Ajouter à mes arrêts"); swipe(); shot("arret-2"); swipe(700, 1800); tap("Écran de gare", wait=9); shot("ecran-de-gare")
def fiche():
    """Toutes les lignes d'un arrêt, puis la journée entière d'une ligne."""
    onglet("Horaires", 5); tap("Houilles - Carrières-sur-Seine", exact=True, wait=9); shot("arret-lignes"); tap("Fiche horaire", wait=5); shot("fiche-lignes"); tap("RER A", exact=True, low=True, wait=9); shot("fiche"); swipe(); shot("fiche-2"); back(); back(); back()
def direct():
    """Les véhicules en direct : ceux d'ici, un que l'on suit, une ligne, la France entière, un train par son numéro ; et à l'étranger, aucun."""
    go("FLEET"); time.sleep(12); expect("des véhicules en circulation", "en circulation", seconds=40); shot("direct"); tap("La liste", wait=3); shot("direct-liste"); sh("input tap 540 1500"); time.sleep(9); expect("un véhicule suivi", "Ses arrêts", seconds=15); shot("direct-suivi"); tap("Vue à bord", must=False, wait=6); shot("direct-bord"); time.sleep(8); shot("direct-bord-2"); back(); time.sleep(2)
    go("FLEET", "C01742"); time.sleep(14); expect("les trains d'une ligne", "en circulation", seconds=40); shot("direct-ligne"); go("FLEET", "C01371"); time.sleep(14); shot("direct-metro"); time.sleep(6); shot("direct-metro-2"); back()
    go("NEW"); text("rer a"); time.sleep(4); shot("direct-recherche"); tap("En direct", exact=True, wait=10); shot("direct-de-la-recherche"); back(); back()
    aller(BRUXELLES, 10); go("FLEET"); expect("la France seulement", "métropolitaine", seconds=25); shot("direct-etranger"); tap("Revenir en France", wait=14); expect("les véhicules, de retour en France", "en circulation", seconds=40); shot("direct-retour"); ici(*HOUILLES); fermer()
def trafic():
    go("TRAFFIC"); time.sleep(16); shot("trafic"); swipe(); shot("trafic-2"); go("LINE", "C01742"); time.sleep(6); shot("ligne"); tap("En direct", must=False, wait=9); shot("ligne-direct"); tap("Voir sur la carte", must=False, wait=11); shot("ligne-carte"); back(); back()
    onglet("Plus"); tap("Plans officiels", wait=8); shot("plans"); tap("Plan Métro", wait=9, must=False); shot("plan-metro"); sh("input tap 540 1100; input tap 540 1100"); time.sleep(3); shot("plan-metro-gros")
def recherche():
    """Une ville lointaine et ses gares, un magasin et sa rue, puis un trajet où le seul bus permis est celui de la gare."""
    go("NEW"); text("lisbonne"); expect("une ville et ses gares", "Lisboa Oriente", "Entrecampos", seconds=20); time.sleep(3); shot("cherche-ville")
    go("NEW"); text("lidl tarbes"); expect("un magasin et sa ville", "65000 Tarbes", seconds=20); time.sleep(4); shot("cherche-magasin")
    go("NEW"); shot("cherche-autour"); tap("Pharmacie", exact=True, wait=6); expect("les pharmacies d'autour", "78800 Houilles", "78420", seconds=20); time.sleep(2); shot("cherche-pharmacie")
    # N'importe quelle page peut écrire un lien « geo: » : mal formé, il ne doit rien arrêter.
    sh(f"am start -n {t.MAIN} -a android.intent.action.VIEW -d 'geo:0,0?q=100%'"); time.sleep(5); shot("lien-casse"); sh(f"am start -n {t.MAIN} -a android.intent.action.VIEW -d 'geo:0,0?q=48.8584,2.2945(Tour%20Eiffel)'"); expect("un lieu partagé", "Tour Eiffel", seconds=20); shot("lien-partage")
    chercher("nation", "Paris 11e"); p = find("Options"); p and sh(f"input swipe 900 {p[1]} 100 {p[1]} 300"); time.sleep(1); tap("Bus de quartier", exact=True, must=False, wait=3); expect("trajets avec le bus de quartier seulement", "Partez", seconds=45); time.sleep(2); shot("bus-de-quartier")
def partout():
    """Où ça marche : la mappemonde, que l'on tourne et que l'on grossit, un pays lointain, la France et une région, un pays voisin."""
    onglet("Plus"); tap("Où ça marche", wait=7); shot("partout-monde"); sh("input swipe 300 1000 800 1000 500"); time.sleep(3); shot("partout-tournee"); tap("Zoomer", wait=2); tap("Zoomer", wait=3); shot("partout-zoom"); tap("Voir la Terre entière", wait=4)
    defiler("États-Unis", 12); tap("États-Unis", exact=True, wait=6); shot("partout-usa"); tap("France", exact=True, wait=5); shot("partout-france"); defiler("Occitanie"); tap("Occitanie", wait=5); shot("partout-region"); tap("Belgique", exact=True, must=False, wait=5); shot("partout-belgique"); back(); time.sleep(3); shot("partout-retour")
def version(): return (re.search(r"versionName=(\S+)", sh(f"dumpsys package {t.PKG}")) or [0, "?"])[1]
def prendre(nom, fait):
    """Prend la version que propose la page des mises à jour, et laisse Android l'installer. @param fait dit si elle est en place."""
    swipe(700, 1900); tap("Mettre à jour", exact=True, wait=2); shot(nom + "-en-route"); expect("le fichier vérifié", "Autoriser", "Installer", "Do you want to", seconds=300); shot(nom + "-accord")
    if tap("Autoriser", exact=True, must=False, tries=1, wait=5): shot(nom + "-android"); tap("Allow from this source", wait=3); back(); time.sleep(5)
    if not regard(r"^(?i:update|install)$"): tap("Installer", exact=True, must=False, wait=5)
    shot(nom + "-installateur"); tap("Update", exact=True, must=False, tries=1, wait=20) or tap("Install", exact=True, wait=20); fin = time.time() + 90
    while not fait() and time.time() < fin: time.sleep(4)
def maj():
    """Une version qui se croit ancienne propose la dernière, la prend, la vérifie et l'installe, sans quitter l'application."""
    avant = version(); fermer(); expect("la nouvelle version sur l'accueil", "est disponible", seconds=30); shot("maj-accueil"); go("UPDATE"); expect("ce qui change", "Ce qui change", seconds=30); shot("maj-page"); swipe(); shot("maj-page-2"); prendre("maj", lambda: version() != avant)
    print("version :", avant, "→", version()); launch(); time.sleep(5); go("UPDATE"); time.sleep(6); shot("maj-faite")
    if version() == avant: problems.append(f"la mise à jour n'a pas abouti : toujours {avant}, fermeture(s) ou refus")
def demenager():
    """D'une version d'avant la 1.8 au nouvel Around, qui a un autre nom de paquet : ce que l'on y avait mis doit suivre, puis l'ancienne s'en aller."""
    ancien, nouveau = t.PKG, "io.github.joynix28.around"; la = lambda p: f"package:{p}\n" in sh("pm list packages joynix28").replace("\r", "") + "\n"
    # De quoi emporter : une adresse, une clé qui n'ouvre rien, un widget.
    go("PLACE_HOME"); text("Houilles"); time.sleep(6); tap("Houilles - Carrières", wait=4); go("KEYS"); defiler("Coller la clé ici"); tap("Coller la clé ici"); text("essai-demenagement-4321"); swipe(1300, 700); tap("Enregistrer", exact=True, wait=4); cle = expect("la clé rangée", "4321"); shot("avant-cles")
    go("WIDGETS", "SEARCH"); defiler("Blanc", 4, 1900, 900); tap("Blanc", exact=True, must=False, wait=5); tap("Poser sur l'écran", must=False, wait=5); any(tap(x, must=False, tries=1, wait=4) for x in ("Add to home screen", "Add automatically", "Ajouter à l'écran"))
    avant = version(); go("UPDATE"); expect("ce qui change", "Ce qui change", seconds=30); shot("avant-page"); prendre("passage", lambda: version() != avant); print("version :", avant, "→", version()); launch(); time.sleep(6); shot("passage-accueil")
    # Personne d'autre que le nouvel Around ne lit ce qu'elle garde.
    if "tout" in sh(f"content call --uri content://{ancien}.demenagement --method prendre 2>&1"): problems.append("l'ancienne application confie tout à n'importe qui")
    go("UPDATE"); expect("le nouvel Around proposé", "Pour Android", seconds=40); shot("nouvel-page"); prendre("nouvel", lambda: la(nouveau)); shot("nouvel-installe")
    if not la(nouveau): problems.append("le nouvel Around ne s'est pas installé"); return
    conduire(nouveau); sh(f"cmd locale set-app-locales {nouveau} --locales fr-FR"); tap("Open", exact=True, must=False, tries=2, wait=6) or launch()
    if not wait("Tout est là", 60): problems.append("reprise ratée : rien ne dit « Tout est là »")
    shot("reprise")
    # Ce que la 1.7.2 avait bien rangé doit être là.
    for mot in ("1 lieu", "Vos réglages", *["1 clé d'accès"][:cle]):
        if not wait(mot, 8): problems.append(f"reprise ratée : « {mot} » n'a pas suivi")
    swipe(); shot("reprise-widgets"); swipe(700, 1900); tap("Enlever l'ancienne application", wait=5); shot("reprise-enlever"); tap("OK", exact=True, wait=8); fin = time.time() + 60
    while la(ancien) and time.time() < fin: time.sleep(3)
    if la(ancien): problems.append("l'ancienne application est toujours là")
    expect("l'ancienne partie", "plus qu'un Around"); shot("reprise-finie"); defiler("Poser", 3); tap("Poser", exact=True, must=False, wait=5); any(tap(x, must=False, tries=1, wait=6) for x in ("Add to home screen", "Add automatically", "Ajouter à l'écran")); shot("reprise-pose")
    swipe(700, 1900); tap("Continuer", exact=True, wait=5); shot("reprise-accord")
    for x in ("While using the app", "Allow"): tap(x, exact=True, must=False, wait=3)
    time.sleep(8); shot("reprise-accueil"); go("KEYS"); cle and expect("la clé reprise", "4321"); shot("reprise-cles"); go("HOME"); expect("la maison reprise", "Houilles", seconds=40); shot("reprise-maison")
def france():
    """Ailleurs en France, sans aucune clé : ce qui passe, la carte, un trajet écrit d'un trait."""
    aller(LILLE, 14); shot("lille-accueil"); swipe(1150, 1950); tap("Me retrouver", must=False, wait=12); shot("lille-carte")
    go("NEW"); text("tarbes verdun vers gare"); time.sleep(7); shot("a-vers-b"); tap("Verdun, Tarbes", exact=True, wait=3); expect("trajet écrit d'un trait", "Partez", "Partir", seconds=45); time.sleep(2); shot("a-vers-b-trajets"); go("ASK"); time.sleep(2); shot("assistant"); ici(*HOUILLES); fermer()
def ailleurs():
    """Un pays voisin : ce qui passe, la carte officielle, les lignes d'ici, un trajet qui passe la frontière."""
    aller(BRUXELLES, 15); shot("bruxelles-accueil"); swipe(1150, 1950); tap("Me retrouver", must=False, wait=10); shot("bruxelles-carte"); tap("Choisir la carte"); cartes("Plan IGN", must=False) or cartes("IGN Belgique", must=False); back(); time.sleep(8); shot("bruxelles-carte-officielle"); tap("Choisir la carte"); cartes("Around", must=False); back()
    swipe(1950, 900); tap("Les lignes", must=False, wait=9); shot("bruxelles-lignes"); back(); chercher("lille flandres", "Lille", "bruxelles-lille")
    aller(LISBONNE, 15); shot("lisbonne-accueil"); chercher("belem", "Belém, Portugal", "lisbonne-belem"); ici(*HOUILLES); time.sleep(3)
FAMILLES = (("TRIP", "trajet"), ("COUNT", "compte"), ("STOP", "passages"), ("BOARD", "gare"), ("LINE", "ligne"), ("TRAFFIC", "trafic"), ("SEARCH", "recherche"), ("PLACES", "lieux"))
def galerie(prefixe):
    for f, nom in FAMILLES: go("WIDGETS", f); time.sleep(1.5); shot(prefixe + nom)
def widgets():
    galerie("widgets-")
    # Les poser pour de vrai sur l'écran d'accueil, puis les regarder vivre.
    for famille, habit in (("TRIP", "Bleu émaillé"), ("STOP", "Nuit"), ("BOARD", "Comme le téléphone"), ("SEARCH", "Blanc")):
        go("WIDGETS", famille); time.sleep(1); defiler(habit, 4, 1900, 900); tap(habit, exact=True, must=False, wait=9)
        # L'arrêt d'à côté est proposé, il suffit de le toucher.
        if famille in ("STOP", "BOARD"): swipe(1700, 1000); tap("Houilles - Carrières", must=False, wait=8, low=True)
        shot("widget-reglage"); tap("Poser sur l'écran", must=False, wait=5); shot("widget-poser"); any(tap(x, must=False, wait=4) for x in ("Add to home screen", "Add automatically", "Ajouter à l'écran"))
    sh("input keyevent 3"); time.sleep(25); shot("widget-pose"); sh("input swipe 900 1200 150 1200 200"); time.sleep(2); shot("widget-pose-2")
def defiler(mot, fois=6, a=1700, b=700):
    """Descend jusqu'à voir ce mot."""
    for _ in range(fois):
        if find(mot): return
        swipe(a, b)
def reglages():
    launch(); onglet("Plus"); shot("plus")
    for x in ("Clés d'accès", "Guidage", "Notifications", "Affichage", "Données et vie privée", "Diagnostic", "À propos"): defiler(x); tap(x, must=False, wait=14 if x == "Diagnostic" else 2); shot("reglages-" + re.sub(r"\W+", "-", x).lower()); back()
    onglet("Plus"); tap("Guidage", must=False, wait=2); defiler("La voix"); tap("La voix", wait=4); shot("reglages-voix"); back(); back()
    go("PLANS"); shot("surveiller"); tap("Surveiller un trajet", wait=2); text("nation"); time.sleep(4); shot("surveiller-choix"); tap("Paris 11e", exact=True, wait=3); tap("Ma position", exact=True, wait=3); expect("réglage d'un trajet surveillé", "Enregistrer", seconds=10); shot("surveiller-reglage"); swipe(); shot("surveiller-reglage-2")
def nuit():
    dark(True); fermer(); time.sleep(7); shot("nuit-accueil"); chercher("chatelet", "Paris 4e", "nuit-resultats")
    if premier(10): shot("nuit-trajet")
    dark(False)
def grand():
    sh("settings put system font_scale 1.6"); time.sleep(2); fermer(); time.sleep(3); shot("grand-accueil"); go("NEW"); text("bastille"); time.sleep(3); shot("grand-recherche"); tap("Paris 4e", exact=True, wait=3); expect("trajets en grand texte", "Partez", seconds=45); time.sleep(2); shot("grand-resultats")
    if premier(): shot("grand-trajet"); demarrer(); shot("grand-guidage"); tap("J'y suis", must=False, wait=4); shot("grand-guidage-attente"); arreter()
    onglet("Horaires", 5); tap("Houilles - Carrières-sur-Seine", exact=True, must=False, wait=9); shot("grand-arret"); back(); sh("settings put system font_scale 1.0")
def langues():
    for c in ("de-DE", "es-ES", "it-IT", "nl-NL", "pt-PT", "en-GB"):
        sh(f"cmd locale set-app-locales {t.PKG} --locales {c}"); time.sleep(2); launch(); time.sleep(6); shot("langue-" + c[:2])
        if c == "en-GB": galerie("en-widgets-")
        else: go("WIDGETS"); time.sleep(2); shot("langue-widgets-" + c[:2])
    sh(f"cmd locale set-app-locales {t.PKG} --locales fr-FR"); time.sleep(2); launch()

# Chacune tient en une dizaine de minutes : sur GitHub, elles se font en même temps, chacune sur son téléphone.
VISITES = {"guidage": (ouverture, trajet, marcher, suivre), "carte": (carte, france, ailleurs), "gares": (recherche, horaires, fiche, trafic, partout, direct), "widgets": (widgets,), "reglages": (reglages, nuit, grand, langues), "maj": (maj,), "demenager": (demenager,)}
for f in (bienvenue, *(f for k, l in VISITES.items() if (k in sys.argv[3:] if len(sys.argv) > 3 else k not in ("maj", "demenager")) for f in l)): part(f)
sys.exit(fin())
