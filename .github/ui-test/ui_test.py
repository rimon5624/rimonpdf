#!/usr/bin/env python3
"""
RimonPDF UI smoke test on an emulator: opens the main screens in light and dark mode,
Hebrew UI, 3-button navigation, and saves screenshots + window/inset dumps to ./shots.
Never fails the job for a missing element - everything is logged to shots/report.txt.
"""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET

PKG = "com.rimon.pdf"
OUT = "shots"
os.makedirs(OUT, exist_ok=True)
REPORT = open(os.path.join(OUT, "report.txt"), "w", encoding="utf-8")


def log(msg):
    print(msg, flush=True)
    REPORT.write(msg + "\n"); REPORT.flush()


def adb(*args, check=False, timeout=60):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    if check and r.returncode != 0:
        log(f"adb {' '.join(args)} failed: {r.stderr.decode(errors='ignore')}")
    return r


def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout).stdout.decode(errors="ignore")


def shot(name):
    path = os.path.join(OUT, f"{name}.png")
    with open(path, "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", timeout=30).stdout)
    log(f"  shot {name}")


def windows(name):
    """Window frames and insets - the facts behind any layout bug."""
    txt = sh("dumpsys window windows")
    keep = []
    for line in txt.splitlines():
        if re.search(r"Window #|mFrame|mAttrs=|mHasSurface|InsetsSource|frame=|mGivenContentInsets|mRequestedWidth|fl=", line):
            keep.append(line.rstrip())
    with open(os.path.join(OUT, f"{name}_windows.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(keep))
    disp = sh("wm size") + sh("wm density")
    with open(os.path.join(OUT, f"{name}_windows.txt"), "a", encoding="utf-8") as f:
        f.write("\n\n" + disp)


def dump():
    sh("uiautomator dump /sdcard/ui.xml", timeout=30)
    raw = adb("exec-out", "cat", "/sdcard/ui.xml").stdout.decode(errors="ignore")
    try:
        return ET.fromstring(raw)
    except Exception:
        return None


def bounds(node):
    m = re.findall(r"\d+", node.get("bounds", ""))
    if len(m) != 4:
        return None
    x1, y1, x2, y2 = map(int, m)
    if x2 - x1 < 4 or y2 - y1 < 4:      # off-screen (e.g. not yet scrolled into a menu): not tappable
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


# Hebrew / English variants of every label used below
ALT = {
    "סריקת מסמך": "Scan document", "חיפוש בכל הקבצים": "Search all files", "הגדרות": "Settings",
    "אשף חיבור": "Connection wizard", "עמודים": "Pages", "סימון": "Annotate", "קריאה": "View", "עוד": "More",
    "קריאה מותאמת": "Reflow reading", "סימן מים ומספור עמודים": "Watermark & page numbers",
    "הגדרות תצוגה": "View settings", "עוזר AI": "AI assistant", "עזרה": "Help",
    "חתימה ומילוי": "Sign & Fill", "חתימה": "Signature",
}


def find(label, exact=False):
    root = dump()
    if root is None:
        log("  (ui dump failed)")
        return None
    labels = [label] + ([ALT[label]] if label in ALT else [])
    nodes = list(root.iter("node"))
    for n in nodes:
        for attr in ("text", "content-desc"):
            v = n.get(attr) or ""
            for lb in labels:
                if (v == lb) if exact else (lb in v):
                    b = bounds(n)
                    if b:
                        return b
    return None


def where(label, exact=True):
    """Log the on-screen bounds of a label (for checking the system-bar gaps automatically)."""
    root = dump()
    if root is None:
        return
    labels = [label] + ([ALT[label]] if label in ALT else [])
    for n in root.iter("node"):
        for attr in ("text", "content-desc"):
            v = n.get(attr) or ""
            if any((v == lb) if exact else (lb in v) for lb in labels):
                log(f"  bounds[{label}] = {n.get('bounds')}")
                return
    log(f"  bounds[{label}] = NOT ON SCREEN")


def tap(label, exact=False, scroll=False, wait=1.6, sx=540):
    for attempt in range(5 if scroll else 1):
        p = find(label, exact)
        if p:
            adb("shell", "input", "tap", str(p[0]), str(p[1]))
            time.sleep(wait)
            return True
        if scroll:
            sh(f"input swipe {sx} 1900 {sx} 900 400")
            time.sleep(0.8)
    log(f"  !! not found: {label}")
    return False


def back(wait=1.2):
    sh("input keyevent 4"); time.sleep(wait)


def setup():
    log("== setup")
    sh("cmd overlay enable com.android.internal.systemui.navbar.threebutton")
    sh("cmd overlay disable com.android.internal.systemui.navbar.gestural")
    sh("settings put global window_animation_scale 0")
    sh("settings put global transition_animation_scale 0")
    sh("settings put global animator_duration_scale 0")
    apk = sys.argv[1]
    log(adb("install", "-r", "-g", apk, timeout=240).stdout.decode(errors="ignore").strip())
    sh(f"cmd locale set-app-locales {PKG} --user 0 --locales iw-IL")
    log("  app locale: " + sh(f"cmd locale get-app-locales {PKG} --user 0").strip())
    # skip the first-run language picker; give the app a sample file
    prefs = ('<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n'
             '<boolean name="lang_chosen" value="true" />\n</map>\n')
    with open("/tmp/rimonpdf.xml", "w") as f:
        f.write(prefs)
    adb("push", "/tmp/rimonpdf.xml", "/data/local/tmp/rimonpdf.xml")
    adb("push", ".github/ui-test/sample.pdf", "/data/local/tmp/sample.pdf")
    sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
    sh(f"am force-stop {PKG}")
    sh(f"run-as {PKG} sh -c 'mkdir -p shared_prefs files && cp /data/local/tmp/rimonpdf.xml shared_prefs/rimonpdf.xml && cp /data/local/tmp/sample.pdf files/sample.pdf'")
    log("  files: " + sh(f"run-as {PKG} ls files shared_prefs").replace("\n", " "))
    sh(f"cmd locale set-app-locales {PKG} --user 0 --locales iw-IL")
    log("  app locale after first launch: " + sh(f"cmd locale get-app-locales {PKG} --user 0").strip())


def open_viewer():
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -a android.intent.action.VIEW -t application/pdf "
       f"-d content://{PKG}.files/files/sample.pdf -n {PKG}/.ViewerActivity")
    time.sleep(4)


def run(mode):
    log(f"== mode {mode}")
    sh(f"cmd uimode night {'yes' if mode == 'dark' else 'no'}")
    time.sleep(1)

    # ---------------- home ----------------
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
    shot(f"{mode}_01_home")
    if tap("סריקת מסמך"):
        shot(f"{mode}_02_scan_options"); windows(f"{mode}_02_scan_options"); back()
    if tap("חיפוש בכל הקבצים", exact=True):
        shot(f"{mode}_03_library_search"); windows(f"{mode}_03_library_search"); where("חיפוש בכל הקבצים")
        if tap("חיפוש במסמך"):
            time.sleep(1.5); shot(f"{mode}_03b_library_search_keyboard")
            back()
        back()
    if tap("הגדרות", exact=True):
        shot(f"{mode}_04_settings")
        if tap("אשף חיבור", scroll=True):
            shot(f"{mode}_05_gemini_wizard"); windows(f"{mode}_05_gemini_wizard"); back()
        back()

    # ---------------- viewer ----------------
    open_viewer()
    shot(f"{mode}_10_viewer"); windows(f"{mode}_10_viewer")
    if tap("עמודים", exact=True):
        time.sleep(2)
        shot(f"{mode}_11_page_manager"); windows(f"{mode}_11_page_manager")
        where("ניהול עמודים"); where("שכפול"); back()
    if tap("סימון", exact=True):
        shot(f"{mode}_12_annotate_tools")
        tap("קריאה", exact=True)
    menu = [("קריאה מותאמת", "14_reflow"), ("סימן מים ומספור עמודים", "15_marks"),
            ("הגדרות תצוגה", "16_view_settings"), ("עוזר AI", "17_ai_sheet"), ("עזרה", "18_help")]
    for i, (item, name) in enumerate(menu):
        open_viewer()
        if tap("עוד", exact=True):
            if i == 0:
                shot(f"{mode}_13_menu")
            if tap(item, exact=True, scroll=True, sx=300):
                time.sleep(2); shot(f"{mode}_{name}"); windows(f"{mode}_{name}")
                if name == "14_reflow":
                    where("קריאה מותאמת")
    open_viewer()
    if tap("חתימה ומילוי", exact=True) and tap("חתימה", exact=True):
        time.sleep(1.5); shot(f"{mode}_19_signature"); windows(f"{mode}_19_signature")


if __name__ == "__main__":
    t0 = time.time()
    try:
        setup()
        for m in ("light", "dark"):
            try:
                run(m)
            except Exception as e:
                log(f"!! {m} crashed: {e}")
        # crash check
        crashes = sh("logcat -d -b crash")
        with open(os.path.join(OUT, "crash_log.txt"), "w", encoding="utf-8") as f:
            f.write(crashes)
        log("crash buffer: " + ("EMPTY" if PKG not in crashes else "HAS RIMONPDF CRASHES"))
    finally:
        log(f"done in {int(time.time() - t0)}s")
        REPORT.close()
