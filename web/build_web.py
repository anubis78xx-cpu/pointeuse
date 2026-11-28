"""Builds the iPhone (web) version of the Pointeuse from the SAME page as the Android app.

    python pointeuse/web/build_web.py             build pointeuse/web/site/
    python pointeuse/web/build_web.py --publish   build, then put it on your own server at
                                                  <update_url>/web/  (same secret folder as the APK)

On the iPhone: open the address in Safari, Partager > "Sur l'écran d'accueil". It then opens full screen
like an app, and works offline (service worker).

What changes compared with Android (the Java bridge "Native" does not exist on the web):
  - hours are kept in the page storage (localStorage), asked to be persistent; there is no automatic
    copy in a Downloads folder, so a reminder asks for a backup (share sheet > Enregistrer dans Fichiers)
    every 7 days;
  - Sauvegarder / CSV open the iOS share sheet with the file;
  - Relevé PDF opens the print preview (Partager > Enregistrer dans Fichiers gives the PDF);
  - no chrono notification, no vibration, no self-update button: the service worker loads the new
    version by itself as soon as the phone is online.

Never edit site/ by hand: change android/app/src/main/assets/index.html, then rebuild.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.dirname(HERE)
SRC = os.path.join(APP, "android", "app", "src", "main", "assets", "index.html")
GRADLE_FILE = os.path.join(APP, "android", "app", "build.gradle")
OUT = os.path.join(HERE, "site")
PUBLISH_FILE = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "Pointeuse", "publish.json")
SERVER = os.environ.get("APPS_SERVER", "https://mon-serveur.exemple")
SSH_KEY = os.path.join(os.path.expanduser("~"), ".ssh", "server-key.pem")
BG = "#0b0f1a"

HEAD = """<link rel="manifest" href="manifest.webmanifest">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="Pointeuse">
<meta name="theme-color" content="#0b0f1a">
<link rel="apple-touch-icon" href="apple-touch-icon.png">
<style>
main{padding-top:calc(18px + env(safe-area-inset-top))}
.tabs{bottom:calc(12px + env(safe-area-inset-bottom))}
.toast{bottom:calc(110px + env(safe-area-inset-bottom))}
.sheet{padding-bottom:calc(22px + env(safe-area-inset-bottom))}
#print-area{display:none}
@media print{
  html,body{background:#fff!important;color:#000!important}
  body>*:not(#print-area){display:none!important}
  #print-area{display:block;white-space:pre-wrap;font:12pt/1.55 -apple-system,system-ui,sans-serif;color:#000}
}
</style>
"""

SHIM = r"""<div id="print-area"></div>
<script>
/* ---------- iPhone / web version (added by web/build_web.py) ---------- */
(function () {
  "use strict";
  var IOS = /iP(hone|ad|od)/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
  var APPMODE = navigator.standalone === true || matchMedia("(display-mode: standalone)").matches;
  var BK = "pointeuse.lastBackup", SNOOZE = "pointeuse.backupSnooze", EVERY = 7 * DAY;

  ["upd-check", "app-share"].forEach(function (id) { var e = $(id); if (e) e.style.display = "none"; });
  $("app-ver").textContent = "__VERSION__ (iPhone)";
  $("home-ver").textContent = "V __VERSION__";

  if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(function () {});
  if ("serviceWorker" in navigator) navigator.serviceWorker.register("sw.js").catch(function () {});

  function download(name, content, mime) {
    var a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([content], {type: mime})); a.download = name;
    document.body.appendChild(a); a.click(); a.remove();
  }
  function done(name) {
    if (/^pointeuse_sauvegarde/.test(name)) { localStorage.setItem(BK, String(Date.now())); render(); }
  }
  /* Opens the share sheet with the file: "Enregistrer dans Fichiers", Mail, WhatsApp... */
  window.saveFile = function (name, content, mime) {
    var file = null;
    try { file = new File([content], name, {type: mime}); } catch (e) {}
    if (file && navigator.canShare && navigator.canShare({files: [file]})) {
      navigator.share({files: [file], title: name}).then(function () { done(name); toast("Fichier enregistré"); })
        .catch(function (err) { if (err && err.name !== "AbortError") { download(name, content, mime); done(name); } });
    } else { download(name, content, mime); done(name); toast("Fichier téléchargé : " + name); }
  };

  /* Relevé PDF: print preview, where Partager > Enregistrer dans Fichiers gives the PDF */
  window.webPdf = function (t) {
    if (typeof window.print !== "function") return navigator.share ? navigator.share({text: t}) : toast("Impossible");
    $("print-area").textContent = t;
    window.print();
  };

  function hints() {
    var el = $("web-hint"); if (!el) return;
    var h = "";
    if (IOS && !APPMODE) {
      h += '<div class="insight" style="border-color:rgba(34,211,238,.45)"><i>&#128241;</i><div class="sp"><b>Installer sur l\'écran d\'accueil</b>' +
        '<div class="small" style="margin-top:2px">Dans Safari, touchez <b>Partager</b> (le carré avec la flèche), puis <b>Sur l\'écran d\'accueil</b>. ' +
        'Ouvrez ensuite toujours la Pointeuse par son icône : les heures notées ici dans Safari n\'y sont pas reprises.</div></div></div>';
    }
    var last = +localStorage.getItem(BK) || 0, snooze = +localStorage.getItem(SNOOZE) || 0, now = Date.now();
    if (D.entries.length && now - last > EVERY && now > snooze) {
      h += '<div class="insight" style="border-color:rgba(251,191,36,.5);background:linear-gradient(135deg,rgba(251,191,36,.13),rgba(248,113,113,.05))"><i>&#128190;</i><div class="sp">' +
        '<b>' + (last ? "Dernière sauvegarde il y a " + Math.floor((now - last) / DAY) + " jours" : "Pensez à sauvegarder vos heures") + '</b>' +
        '<div class="small" style="margin-top:2px">Touchez Sauvegarder puis <b>Enregistrer dans Fichiers</b> (iCloud Drive). Si l\'app est supprimée ou si vous changez de téléphone, ce fichier permet de tout récupérer.</div>' +
        '<div class="row" style="gap:8px;margin-top:8px"><button class="btn pri" onclick="backup()">Sauvegarder</button>' +
        '<button class="btn" onclick="localStorage.setItem(\'' + SNOOZE + '\', String(Date.now() + 2 * DAY)); render()">Plus tard</button></div></div></div>';
    }
    el.innerHTML = h;
  }
  var baseHome = window.renderHome;
  window.renderHome = function () { baseHome.apply(this, arguments); hints(); };
  render();
})();
</script>
"""

# (old text, new text): every one must be found, so a change in the Android page cannot slip through unnoticed
PATCHES = [
    ('content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">',
     'content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover">'),
    ("<title>Pointeuse</title>", "<title>Pointeuse</title>\n" + HEAD),
    ("  <h2>Données</h2>\n", """  <h2>Mode d'emploi (iPhone)</h2>
  <div class="card small" style="line-height:1.55">
    <b>1. Installer</b> : dans Safari, Partager &rarr; <b>Sur l'écran d'accueil</b>. Ouvrir ensuite toujours la Pointeuse par son icône.<br>
    <b>2. Pointer</b> : Aujourd'hui &rarr; démarrer, pause, fin. Le chrono continue même app fermée, mais il n'y a pas de notification.<br>
    <b>3. Sauvegarder</b> : chaque semaine, Réglages &rarr; Sauvegarder &rarr; <b>Enregistrer dans Fichiers</b> (iCloud Drive). Les heures ne sont que dans ce téléphone.<br>
    <b>4. Restaurer</b> : après une réinstallation ou sur un nouveau téléphone, Restaurer &rarr; choisir le dernier fichier <b>pointeuse_sauvegarde</b>.<br>
    <b>5. Relevé PDF</b> : dans l'aperçu, Partager &rarr; Enregistrer dans Fichiers ou envoyer.<br>
    <b>6. Mises à jour</b> : automatiques, il suffit d'ouvrir l'app avec Internet.
  </div>

  <h2>Données</h2>
"""),
    ('<div id="restore-hint"></div>','<div id="web-hint"></div>\n  <div id="restore-hint"></div>'),
    ('  if (kind === "pdf" && N && N.sharePdf) {',
     '  if (kind === "pdf" && !N && window.webPdf) return webPdf(t);\n  if (kind === "pdf" && N && N.sharePdf) {'),
    ("Le PDF est aussi gardé dans Téléchargements/Pointeuse.",
     "Pour le PDF : dans l'aperçu, touchez Partager puis Enregistrer dans Fichiers."),
    ("Les fichiers vont dans Téléchargements/Pointeuse. Une copie automatique (pointeuse_auto.json) y est mise à jour "
     "à chaque saisie : elle permet de tout récupérer après une réinstallation.",
     "Sauvegarder ouvre le menu Partager : choisissez <b>Enregistrer dans Fichiers</b> (iCloud Drive de préférence). "
     "Ce fichier permet de tout récupérer si l'app est supprimée ou si vous changez de téléphone."),
    ("""La Pointeuse en garde une copie automatique. Touchez Restaurer, puis choisissez
    le fichier <b>pointeuse_auto</b> le plus récent dans Téléchargements/Pointeuse.""",
     """Touchez Restaurer, puis choisissez votre dernier fichier
    <b>pointeuse_sauvegarde</b> dans Fichiers (iCloud Drive)."""),
]


def version():
    return re.search(r'versionName "([^"]+)"', open(GRADLE_FILE, encoding="utf-8").read()).group(1)


def build():
    v = version()
    html = open(SRC, encoding="utf-8").read()
    for old, new in PATCHES:
        if html.count(old) != 1:
            sys.exit(f"Texte introuvable dans index.html (la page Android a changé ?) :\n{old[:90]}")
        html = html.replace(old, new)
    i = html.rindex("</body>")
    html = html[:i] + SHIM.replace("__VERSION__", v) + html[i:]

    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)
    open(os.path.join(OUT, "index.html"), "w", encoding="utf-8", newline="\n").write(html)

    icon = Image.open(os.path.join(APP, "icon.png")).convert("RGBA")
    for name, size, solid in (("icon-192.png", 192, False), ("icon-512.png", 512, False), ("apple-touch-icon.png", 180, True)):
        im = icon.resize((size, size), Image.LANCZOS)
        if solid:  # iOS shows transparency as black: put the app background behind
            bg = Image.new("RGBA", im.size, BG)
            bg.alpha_composite(im)
            im = bg.convert("RGB")
        im.save(os.path.join(OUT, name))

    json.dump({"name": "Pointeuse", "short_name": "Pointeuse", "lang": "fr", "start_url": "./", "scope": "./",
               "display": "standalone", "background_color": BG, "theme_color": BG,
               "icons": [{"src": "icon-192.png", "sizes": "192x192", "type": "image/png"},
                         {"src": "icon-512.png", "sizes": "512x512", "type": "image/png"}]},
              open(os.path.join(OUT, "manifest.webmanifest"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    stamp = f"{v}-{int(time.time())}"  # new cache name every build, so phones take the new version
    sw = """const C = "pointeuse-%s";
const FILES = ["./", "index.html", "manifest.webmanifest", "icon-192.png", "icon-512.png", "apple-touch-icon.png"];
self.addEventListener("install", e => e.waitUntil(caches.open(C).then(c => c.addAll(FILES)).then(() => self.skipWaiting())));
self.addEventListener("activate", e => e.waitUntil(caches.keys()
  .then(k => Promise.all(k.filter(x => x !== C).map(x => caches.delete(x)))).then(() => self.clients.claim())));
/* Network first (always the latest version), cache when offline or the network is too slow */
self.addEventListener("fetch", e => {
  const u = new URL(e.request.url);
  if (e.request.method !== "GET" || u.origin !== location.origin || u.pathname.startsWith("/pointeuse-backup/")) return;
  const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 4000);
  e.respondWith(fetch(e.request, {signal: ctl.signal, cache: "no-cache"}).then(r => {
    clearTimeout(t);
    if (r.ok) { const cp = r.clone(); caches.open(C).then(c => c.put(e.request, cp)); }
    return r;
  }).catch(() => caches.match(e.request, {ignoreSearch: true}).then(r => r || caches.match("index.html"))));
});
""" % stamp
    open(os.path.join(OUT, "sw.js"), "w", encoding="utf-8", newline="\n").write(sw)
    return v


def web_url():
    st = json.load(open(PUBLISH_FILE, encoding="utf-8"))
    return f"{SERVER}/apps/pointeuse-{st['token']}/web/", f"pointeuse-{st['token']}"


def publish():
    url, folder = web_url()
    ip = SERVER.split("//")[1].split(".sslip.io")[0].replace("-", ".")
    opts, target = ["-i", SSH_KEY, "-o", "BatchMode=yes", "-o", "ConnectTimeout=15"], f"ubuntu@{ip}"
    subprocess.run(["ssh", *opts, target, "rm -rf /tmp/pointeuse-web && mkdir /tmp/pointeuse-web"], check=True)
    files = [os.path.join(OUT, f) for f in os.listdir(OUT)]
    subprocess.run(["scp", *opts, *files, f"{target}:/tmp/pointeuse-web/"], check=True)
    dest = f"/opt/apps/{folder}/web"
    subprocess.run(["ssh", *opts, target,
                    f"set -e; sudo mkdir -p {dest}; sudo rm -f {dest}/*; sudo mv /tmp/pointeuse-web/* {dest}/; "
                    f"sudo chmod 644 {dest}/*; sudo chmod 755 {dest}"], check=True)
    import qrcode
    qr = qrcode.QRCode(border=2, box_size=12, error_correction=qrcode.constants.ERROR_CORRECT_M)
    qr.add_data(url)
    qr.make_image(fill_color="black", back_color="white").save(os.path.join(HERE, "qr-iphone.png"))
    return url


if __name__ == "__main__":
    v = build()
    print(f"Pointeuse web {v} -> {OUT}")
    # Mandatory: the built page must pass pointeuse/tests/test_app.js before it can go online.
    r = subprocess.run(["node", os.path.join(APP, "tests", "test_app.js"), os.path.join(OUT, "index.html")],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120)
    if r.returncode != 0:
        sys.stderr.write(r.stdout + r.stderr + "\nTests en échec : rien n'a été publié.\n")
        sys.exit(1)
    print("Tests OK")
    if "--publish" in sys.argv:
        print("En ligne :", publish())
        print("QR code :", os.path.join(HERE, "qr-iphone.png"))
