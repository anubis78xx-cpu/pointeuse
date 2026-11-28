"""Builds the Pointeuse phone app (APK): work-hours tracker.

    python pointeuse/android/build_apk.py                     build pointeuse/dist/Pointeuse-<v>.apk
    python pointeuse/android/build_apk.py --bump              same, after raising the version (1.6 -> 1.7)
    python pointeuse/android/build_apk.py --publish "notes"   build, then put it on your own server: the
                                                              phones get a notification "mise à jour disponible"
    python pointeuse/android/build_apk.py --play              also build the Google Play Store bundle
                                                              pointeuse/dist/Pointeuse-<v>-play.aab (no self-update)
    python pointeuse/android/build_apk.py --install           build, then install it right away with adb on every
                                                              connected device (USB/wireless debugging, BlueStacks)

The options combine: --bump --publish "Nouveau : ..." --install is the usual release.
A version only reaches the phones if its versionCode is higher than theirs, hence --bump.

What it does:
  1. draws the launcher icon (gradient ring + clock hand) into res/mipmap-*
  2. gradle assembleRelease (JDK 17, Gradle 8.11.1, SDK in %LOCALAPPDATA%/Android),
     signed with this PC's debug key, the same every time, so updates install over the old app
  3. copies the APK to pointeuse/dist/
  4. assets/config.json = update address /apps/pointeuse-<token> on your own server (same server
     and SSH key as SuiviColis); the secret token lives in %APPDATA%/Pointeuse/publish.json
"""
import json
import math
import os
import re
import secrets
import shutil
import subprocess
import sys
import tempfile

from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.dirname(HERE)
RES = os.path.join(HERE, "app", "src", "main", "res")
TOOLS = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android")
ASSETS = os.path.join(HERE, "app", "src", "main", "assets")
GRADLE_FILE = os.path.join(HERE, "app", "build.gradle")
PUBLISH_FILE = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "Pointeuse", "publish.json")
SERVER = os.environ.get("APPS_SERVER", "https://mon-serveur.exemple")
SSH_KEY = os.path.join(os.path.expanduser("~"), ".ssh", "server-key.pem")
ADB_PATHS = [os.path.join(TOOLS, "Sdk", "platform-tools", "adb.exe"), r"C:\Program Files\BlueStacks_nxt\HD-Adb.exe"]


def version():
    gradle = open(GRADLE_FILE, encoding="utf-8").read()
    return int(re.search(r"versionCode (\d+)", gradle).group(1)), re.search(r'versionName "([^"]+)"', gradle).group(1)


def bump():
    code, name = version()
    major, _, minor = name.partition(".")
    new = f"{major}.{int(minor or 0) + 1}"
    g = open(GRADLE_FILE, encoding="utf-8").read()
    g = g.replace(f"versionCode {code}", f"versionCode {code + 1}").replace(f'versionName "{name}"', f'versionName "{new}"')
    open(GRADLE_FILE, "w", encoding="utf-8").write(g)


def publish_settings():
    """Server folder of the updates; the token makes its address impossible to guess."""
    try:
        st = json.load(open(PUBLISH_FILE, encoding="utf-8"))
    except (OSError, ValueError):
        st = {}
    if not st.get("token"):
        st["token"] = secrets.token_hex(8)
        os.makedirs(os.path.dirname(PUBLISH_FILE), exist_ok=True)
        json.dump(st, open(PUBLISH_FILE, "w", encoding="utf-8"))
    folder = f"pointeuse-{st['token']}"
    return {"folder": folder, "update_url": f"{SERVER}/apps/{folder}"}


def write_config(cfg):
    json.dump({"update_url": cfg["update_url"]}, open(os.path.join(ASSETS, "config.json"), "w", encoding="utf-8"))
    # QR code shown in the app (Réglages > Partager l'application): latest APK, always at the same address
    import qrcode
    qr = qrcode.QRCode(border=2, box_size=12, error_correction=qrcode.constants.ERROR_CORRECT_M)
    qr.add_data(cfg["update_url"] + "/Pointeuse.apk")
    qr.make_image(fill_color="black", back_color="white").save(os.path.join(ASSETS, "qr.png"))
    # same for the iPhone (web) version, published by web/build_web.py
    qr = qrcode.QRCode(border=2, box_size=12, error_correction=qrcode.constants.ERROR_CORRECT_M)
    qr.add_data(cfg["update_url"] + "/web/")
    qr.make_image(fill_color="black", back_color="white").save(os.path.join(ASSETS, "qr-iphone.png"))


def publish(cfg, apk, code, name, notes):
    tmp = tempfile.mkdtemp()
    vfile = os.path.join(tmp, "version.json")
    json.dump({"code": code, "name": name, "apk": os.path.basename(apk), "notes": notes},
              open(vfile, "w", encoding="utf-8"), ensure_ascii=False)
    ip = SERVER.split("//")[1].split(".sslip.io")[0].replace("-", ".")
    opts, target = ["-i", SSH_KEY, "-o", "BatchMode=yes", "-o", "ConnectTimeout=15"], f"ubuntu@{ip}"
    subprocess.run(["scp", *opts, apk, vfile, f"{target}:/tmp/"], check=True)
    folder = f"/opt/apps/{cfg['folder']}"
    base = os.path.basename(apk)
    script = (f"set -e; sudo mkdir -p {folder}; "
              f"sudo find {folder} -name 'Pointeuse-*.apk' ! -name '{base}' -delete; "
              f"sudo mv /tmp/{base} /tmp/version.json {folder}/; "
              f"sudo cp {folder}/{base} {folder}/Pointeuse.apk; "  # fixed address for the QR code in the app
              f"sudo chmod 644 {folder}/*; sudo chmod 755 /opt/apps {folder}")
    subprocess.run(["ssh", *opts, target, script], check=True)


def adb_install(apk):
    """Installs on every device adb sees (phone with USB or wireless debugging, BlueStacks)."""
    adb = next((p for p in ADB_PATHS if os.path.exists(p)), None)
    if not adb:
        return {"error": "adb introuvable"}
    subprocess.run([adb, "connect", "127.0.0.1:5555"], capture_output=True, timeout=20)  # BlueStacks
    lines = subprocess.run([adb, "devices"], capture_output=True, text=True, timeout=20).stdout.splitlines()[1:]
    devices = [l.split()[0] for l in lines if l.strip().endswith("device")]
    done = {}
    for d in devices:
        r = subprocess.run([adb, "-s", d, "install", "-r", apk], capture_output=True, text=True, timeout=180)
        done[d] = "ok" if "Success" in r.stdout else (r.stdout + r.stderr).strip()[-200:]
        if done[d] == "ok":
            subprocess.run([adb, "-s", d, "shell", "monkey", "-p", "fr.pointeuse.app", "-c",
                            "android.intent.category.LAUNCHER", "1"], capture_output=True, timeout=30)
    return done


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def make_icon(size=512):
    """Three rings like the home gauges (month, week, day) with clock hands in the middle."""
    s = size * 4  # supersampled, then reduced for smooth edges
    u = s / 100  # drawn on a 100 x 100 grid
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((0, 0, s - 1, s - 1), radius=int(23 * u), fill=(15, 16, 32, 255))
    c, w = 50 * u, 7.5 * u

    def pt(r, ang):
        return c + r * u * math.cos(math.radians(ang)), c + r * u * math.sin(math.radians(ang))

    def dot(x, y, rad, col):
        d.ellipse((x - rad, y - rad, x + rad, y + rad), fill=col)

    track = (27, 28, 42, 255)  # white at 7 % on the background
    # (radius, sweep in degrees from 12 o'clock, colour): month, week, day
    for r, sweep, col in ((35, 252, (196, 181, 253)), (25.5, 290, (124, 58, 237)), (16, 225, (56, 189, 248))):
        box = tuple(v * u for v in (50 - r - 3.75, 50 - r - 3.75, 50 + r + 3.75, 50 + r + 3.75))
        d.ellipse(box, outline=track, width=int(w))  # arc strokes go inside the box: centre line on r
        d.arc(box, -90, -90 + sweep, fill=col + (255,), width=int(w))
        for ang in (-90, -90 + sweep):  # round caps
            dot(*pt(r, ang), w / 2, col + (255,))
    white, hw = (255, 255, 255, 255), 3 * u  # clock hands
    for x, y in ((50, 42.5), (55.5, 53)):
        d.line((c, c, x * u, y * u), fill=white, width=int(hw))
        dot(x * u, y * u, hw / 2, white)
    dot(c, c, 2.2 * u, white)
    return img.resize((size, size), Image.LANCZOS)


def write_icons():
    big = make_icon()
    for folder, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        os.makedirs(os.path.join(RES, f"mipmap-{folder}"), exist_ok=True)
        big.resize((size, size), Image.LANCZOS).save(os.path.join(RES, f"mipmap-{folder}", "ic_launcher.png"))
    return big


def gradle_build(task="assembleDirectRelease"):
    jdk = next(os.path.join(TOOLS, d) for d in os.listdir(TOOLS) if d.startswith("jdk-17"))
    gradle = next(os.path.join(TOOLS, d, "bin", "gradle.bat") for d in os.listdir(TOOLS) if d.startswith("gradle-"))
    env = {**os.environ, "JAVA_HOME": jdk}
    subprocess.run([gradle, "-p", HERE, task, "-q"], check=True, env=env)
    if task == "bundlePlayRelease":
        return os.path.join(HERE, "app", "build", "outputs", "bundle", "playRelease", "app-play-release.aab")
    return os.path.join(HERE, "app", "build", "outputs", "apk", "direct", "release", "app-direct-release.apk")


def run_tests(page=None):
    """Mandatory before every build: pointeuse/tests/test_app.js runs the page with a fake phone.
    Pointeuse 2.3 was published untested and crashed at startup on every phone. No way to skip it."""
    cmd = ["node", os.path.join(APP, "tests", "test_app.js")] + ([page] if page else [])
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120)
    if r.returncode != 0:
        sys.stderr.write(r.stdout + r.stderr + "\nTests en échec : rien n'a été construit ni publié.\n")
        sys.exit(1)


def main():
    run_tests()  # before the version bump: a failed test leaves everything as it was
    if "--bump" in sys.argv:
        bump()
    code, name = version()
    cfg = publish_settings()
    write_config(cfg)
    icon = write_icons()
    try:
        icon.save(os.path.join(APP, "icon.png"))
    except OSError:
        pass  # preview copy only; may be open in a viewer
    built = gradle_build()
    os.makedirs(os.path.join(APP, "dist"), exist_ok=True)
    apk = os.path.join(APP, "dist", f"Pointeuse-{name}.apk")
    shutil.copy2(built, apk)
    keep = {os.path.basename(apk), f"Pointeuse-{name}-play.aab"}
    if "--play" in sys.argv:
        shutil.copy2(gradle_build("bundlePlayRelease"), os.path.join(APP, "dist", f"Pointeuse-{name}-play.aab"))
    for old in os.listdir(os.path.join(APP, "dist")):
        if old.startswith("Pointeuse-") and old not in keep:
            os.remove(os.path.join(APP, "dist", old))
    out = {"success": True, "apk": apk, "version": name, "code": code, "size": os.path.getsize(apk)}
    if "--play" in sys.argv:
        out["play_bundle"] = os.path.join(APP, "dist", f"Pointeuse-{name}-play.aab")
    if "--publish" in sys.argv:
        i = sys.argv.index("--publish")
        notes = sys.argv[i + 1] if len(sys.argv) > i + 1 and not sys.argv[i + 1].startswith("--") else ""
        publish(cfg, apk, code, name, notes)
        out["published"] = cfg["update_url"] + "/version.json"
    if "--install" in sys.argv:
        out["installed"] = adb_install(apk)
    print(json.dumps(out, ensure_ascii=False))


if __name__ == "__main__":
    main()
