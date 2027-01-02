#!/usr/bin/env python3
"""Compare deux versions sur le même téléphone simulé, tour à tour : temps d'ouverture, travail du fil qui dessine l'écran, images en retard, mémoire.
   mesurer.py <ancienne.apk> <neuve.apk> <dossier>"""
import json, os, re, statistics as st, subprocess, sys, time
ancienne, neuve, OUT = sys.argv[1:4]; sys.argv[1:] = [ancienne, OUT]
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "appareil"))
import telephone as t
from telephone import *
PARIS = (48.8600, 2.3430); R = {"1.9.1": {}, "neuve": {}}

def note(v, k, x): R[v].setdefault(k, []).append(x); print(f"{v:6} {k} : {x}", flush=True)
def fil():
    """Le temps de calcul du fil d'affichage, puis celui de tout le processus, en millisecondes."""
    p = sh("pidof " + t.PKG).strip().split()[0]; a = sh(f"cat /proc/{p}/task/{p}/stat").rsplit(")", 1)[1].split(); b = sh(f"cat /proc/{p}/stat").rsplit(")", 1)[1].split()
    return (int(a[11]) + int(a[12])) * 10, (int(b[11]) + int(b[12])) * 10
def regarder(v, nom, secondes):
    sh(f"dumpsys gfxinfo {t.PKG} reset"); m0, p0 = fil(); t0 = time.time(); time.sleep(secondes); m1, p1 = fil(); d = time.time() - t0; g = sh(f"dumpsys gfxinfo {t.PKG}")
    def n(x): r = re.search(x, g); return float(r[1]) if r else -1
    note(v, nom + " · fil d'affichage, ms par seconde", round((m1 - m0) / d, 1)); note(v, nom + " · tout le processus, ms par seconde", round((p1 - p0) / d, 1))
    note(v, nom + " · images par seconde", round(n(r"Total frames rendered: (\d+)") / d, 1)); note(v, nom + " · images en retard, %", n(r"Janky frames: \d+ \(([\d.]+)%\)")); note(v, nom + " · 90e centile, ms", n(r"90th percentile: (\d+)ms"))
def installer(v, apk):
    sh("pm uninstall " + t.PKG); print(adb("install", "-r", apk)); sh(f"cmd locale set-app-locales {t.PKG} --locales fr-FR")
    for p in ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS"): sh(f"pm grant {t.PKG} android.permission.{p}")
    ici(*PARIS); launch(); time.sleep(4); tap("Commencer"); tap("Plus tard"); tap("Continuer"); tap("C'est parti", wait=20)
def ouvrir(v, fois):
    for _ in range(fois):
        sh(f"input keyevent 3; am force-stop {t.PKG}"); time.sleep(2.5); r = sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {t.MAIN}"); m = re.search(r"TotalTime: (\d+)", r); m and note(v, "ouverture à froid, ms", int(m[1])); time.sleep(5)
def tour(v, apk, film):
    installer(v, apk); ouvrir(v, 7); ici(*PARIS); time.sleep(14); shot(f"{v}-accueil"); regarder(v, "accueil, carte animée", 30)
    go("FLEET"); wait("en circulation", 45); time.sleep(8); shot(f"{v}-vehicules"); regarder(v, "véhicules en direct", 30)
    tap("La liste", wait=3, must=False); sh("input tap 540 1500"); time.sleep(8); shot(f"{v}-suivi"); regarder(v, "un véhicule suivi", 20); tap("Vue à bord", must=False, wait=6); shot(f"{v}-bord"); regarder(v, "à bord", 20)
    if film: sh("screenrecord --time-limit 9 --size 720x1600 /sdcard/bord.mp4", timeout=60); time.sleep(1); adb("pull", "/sdcard/bord.mp4", f"{t.OUT}/{v}-bord.mp4")
    m = re.search(r"TOTAL PSS:\s+(\d+)", sh(f"dumpsys meminfo {t.PKG}")) or re.search(r"TOTAL\s+(\d+)", sh(f"dumpsys meminfo {t.PKG}")); m and note(v, "mémoire, Mo", round(int(m[1]) / 1024)); back(); back()
adb("root"); time.sleep(5); adb("wait-for-device")
for c in ("settings put system screen_off_timeout 1800000", "svc power stayon true", "settings put system time_12_24 24", "cmd alarm set-timezone Europe/Paris", "service call alarm 3 s16 Europe/Paris"): sh(c)
import datetime; from zoneinfo import ZoneInfo
sh("settings put global auto_time 0"); h = datetime.datetime.now(ZoneInfo("Europe/Paris"))
if not 7 <= h.hour < 20: d = h.replace(hour=8, minute=31, second=0) + datetime.timedelta(days=h.hour >= 20); print("horloge :", sh(f"date -u @{int(d.timestamp())}"))
for i in range(3):
    for v, apk in (("1.9.1", ancienne), ("neuve", neuve))[:: 1 if i % 2 == 0 else -1]: tour(v, apk, i == 0)
json.dump(R, open(f"{OUT}/mesures.json", "w"), ensure_ascii=False, indent=1); L = ["| Mesure | 1.9.1 | Neuve | Écart |", "|---|---|---|---|"]
for k in R["1.9.1"]:
    a, b = st.median(R["1.9.1"][k]), st.median(R["neuve"].get(k, [float("nan")])); L.append(f"| {k} | {a:g} | {b:g} | {(b - a) / a * 100 if a else 0:+.0f} % |")
open(f"{OUT}/mesures.md", "w").write("\n".join(L)); print("\n".join(L)); print("problèmes :", problems)
