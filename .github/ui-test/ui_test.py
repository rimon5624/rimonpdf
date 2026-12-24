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
REPORT = open(os.path.join(OUT, "report.txt"), "a", encoding="utf-8")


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


RA = """#!/system/bin/sh
# runs a command inside the app's private folder and gives new files back to the app
cd /data/data/%s || exit 1
"$@"; r=$?
o=$(stat -c %%u:%%g .); c=$(ls -Zd . | cut -d" " -f1)
for d in files shared_prefs no_backup; do [ -d $d ] && chown -R $o $d && chcon -R $c $d; done
exit $r
""" % PKG


def setup():
    log("== setup")
    # the tests run on the real (minified, not debuggable) build, so private files are reached as root
    adb("root"); time.sleep(3); adb("wait-for-device")
    open("/tmp/ra", "w", newline="\n").write(RA); adb("push", "/tmp/ra", "/data/local/tmp/ra")
    log("  adb user: " + sh("id -u").strip())
    sh("cmd overlay enable com.android.internal.systemui.navbar.threebutton")
    sh("cmd overlay disable com.android.internal.systemui.navbar.gestural")
    sh("settings put global window_animation_scale 0")
    sh("settings put global transition_animation_scale 0")
    sh("settings put global animator_duration_scale 0")
    apk = sys.argv[1]
    adb("uninstall", PKG)          # the cached emulator may hold an older copy with another key
    r = adb("install", "-g", apk, timeout=240)
    log((r.stdout + r.stderr).decode(errors="ignore").strip())
    want = sh(f"dumpsys package {PKG} | grep versionName").strip()
    log("  installed: " + want)
    if r.returncode != 0 or "versionName=1.0.0" not in want:
        raise RuntimeError("the build under test is not installed")
    sh(f"cmd locale set-app-locales {PKG} --user 0 --locales iw-IL")
    log("  app locale: " + sh(f"cmd locale get-app-locales {PKG} --user 0").strip())
    # skip the first-run language picker; give the app a sample file
    prefs = ('<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n'
             '<boolean name="lang_chosen" value="true" />\n<boolean name="auto_update" value="false" />\n</map>\n')
    with open("/tmp/rimonpdf.xml", "w") as f:
        f.write(prefs)
    adb("push", "/tmp/rimonpdf.xml", "/data/local/tmp/rimonpdf.xml")
    adb("push", ".github/ui-test/sample.pdf", "/data/local/tmp/sample.pdf")
    sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
    sh(f"am force-stop {PKG}")
    sh(f"sh /data/local/tmp/ra sh -c 'mkdir -p shared_prefs files && cp /data/local/tmp/rimonpdf.xml shared_prefs/rimonpdf.xml && cp /data/local/tmp/sample.pdf files/sample.pdf'")
    log("  files: " + sh(f"sh /data/local/tmp/ra ls files shared_prefs").replace("\n", " "))
    sh(f"cmd locale set-app-locales {PKG} --user 0 --locales iw-IL")
    log("  app locale after first launch: " + sh(f"cmd locale get-app-locales {PKG} --user 0").strip())


# ---------------------------------------------------------------------------
# Scan editing / quality tests
# ---------------------------------------------------------------------------
def make_images():
    """A tilted document photo (paper on a dark desk, shadow) and a 48 MP stress picture."""
    from PIL import Image, ImageDraw, ImageFont, ImageFilter
    W, H = 2480, 3508
    page = Image.new("RGB", (W, H), (246, 244, 238))
    d = ImageDraw.Draw(page)
    try:
        font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 46)
    except Exception:
        font = ImageFont.load_default()
    d.text((200, 160), "RimonPDF scan quality test", fill=(20, 20, 20), font=font)
    for i in range(52):
        d.text((200, 300 + i * 60), f"Line {i + 1:02d}: The quick brown fox jumps over the lazy dog 0123456789", fill=(25, 25, 25), font=font)
    rot = page.rotate(5, expand=True, fillcolor=(70, 62, 55))          # tilted 5 degrees
    desk = Image.new("RGB", (3000, 4000), (70, 62, 55))
    desk.paste(rot, ((3000 - rot.width) // 2, (4000 - rot.height) // 2))
    shade = Image.linear_gradient("L").resize((3000, 4000)).point(lambda v: 255 - v // 3)   # light falls off to one side
    desk = Image.composite(desk, Image.new("RGB", desk.size, (0, 0, 0)), shade)
    desk.save("/tmp/tilted.jpg", quality=92)
    big = desk.resize((6000, 8000), Image.BICUBIC)
    big.save("/tmp/big.jpg", quality=90)
    log(f"  test images: tilted 3000x4000 {os.path.getsize('/tmp/tilted.jpg') // 1024} KB, big 6000x8000 {os.path.getsize('/tmp/big.jpg') // 1024} KB")


EXTRA_PREFS = ""


def set_prefs(quality, opts):
    import json, html
    prefs = ('<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n'
             '<boolean name="lang_chosen" value="true" />\n<boolean name="auto_update" value="false" />\n' + EXTRA_PREFS +
             f'<string name="img_quality">{quality}</string>\n'
             f'<string name="scan_opts">{html.escape(json.dumps(opts))}</string>\n</map>\n')
    with open("/tmp/rimonpdf.xml", "w") as f:
        f.write(prefs)
    sh(f"am force-stop {PKG}")
    adb("push", "/tmp/rimonpdf.xml", "/data/local/tmp/rimonpdf.xml")
    sh(f"sh /data/local/tmp/ra cp /data/local/tmp/rimonpdf.xml shared_prefs/rimonpdf.xml")


def share_image(local, name):
    adb("push", local, f"/data/local/tmp/{name}")
    sh(f"sh /data/local/tmp/ra cp /data/local/tmp/{name} files/{name}")
    sh(f"am start -W -a android.intent.action.SEND -t image/jpeg --eu android.intent.extra.STREAM "
       f"content://{PKG}.files/files/{name} -n {PKG}/.MainActivity")


def wait_for(labels, secs):
    t = time.time()
    while time.time() - t < secs:
        for lb in labels:
            if find(lb, exact=True):
                return lb
        time.sleep(2)
    return None


def finish_save(tag):
    """Save → (system 'save as' picker → back = keep inside the app) → result sheet; then pull the PDF."""
    sh(f"sh /data/local/tmp/ra rm -rf files/scans")
    tap("שמירה", exact=True, wait=1)
    t0 = time.time()
    got = wait_for(["סיום", "Save", "SAVE", "שמירה"], 240)
    log(f"  processing took {int(time.time() - t0)}s, then: {got}")
    time.sleep(2); shot(f"{tag}_save_picker")
    back(3)
    wait_for(["פתיחה"], 30)
    shot(f"{tag}_result")
    lst = sh(f"sh /data/local/tmp/ra sh -c 'ls files/scans/*/*.pdf'").split()
    log(f"  saved: {lst}")
    if lst:
        sh(f"sh /data/local/tmp/ra cat '{lst[0]}' > /data/local/tmp/{tag}.pdf")
        adb("pull", f"/data/local/tmp/{tag}.pdf", os.path.join(OUT, f"{tag}.pdf"))
        analyze(os.path.join(OUT, f"{tag}.pdf"), tag)


def analyze(path, tag):
    try:
        from pypdf import PdfReader
        import hashlib
        r = PdfReader(path)
        for i, p in enumerate(r.pages):
            for nm, xo in (p["/Resources"].get("/XObject") or {}).items():
                o = xo.get_object()
                if o.get("/Subtype") == "/Image":
                    raw = o._data if hasattr(o, "_data") else b""
                    log(f"  [{tag}] page {i + 1}: image {o['/Width']}x{o['/Height']} filter={o.get('/Filter')} "
                        f"bytes={len(raw)} md5={hashlib.md5(raw).hexdigest()[:10]}")
        log(f"  [{tag}] file size {os.path.getsize(path) // 1024} KB")
    except Exception as e:
        log(f"  [{tag}] analyze failed: {e}")


def scan_tests():
    log("== scan editing")
    make_images()
    import hashlib
    log(f"  tilted.jpg md5={hashlib.md5(open('/tmp/tilted.jpg','rb').read()).hexdigest()[:10]}")
    base = {"mode": "DOCUMENT", "color": "COLOR", "kb": 0, "ocr": False, "rot": True, "name": False,
            "review": True, "deskew": True, "flatten": False, "enhance": False, "crop": False}

    # 1) high quality, automatic corrections, crop editor
    for mode in ("light", "dark"):
        sh(f"cmd uimode night {'yes' if mode == 'dark' else 'no'}")
        set_prefs("HIGH", base)
        share_image("/tmp/tilted.jpg", "tilted.jpg")
        got = wait_for(["שיפור אוטומטי"], 40)
        log(f"  review screen: {got}")
        time.sleep(4); shot(f"{mode}_20_review"); windows(f"{mode}_20_review")
        where("שמירה"); where("תיקונים")
        if tap("שיפור אוטומטי", exact=True, wait=7):
            shot(f"{mode}_21_review_auto")
        if tap("חיתוך ופרספקטיבה", exact=True, wait=4):
            shot(f"{mode}_22_crop")
            if tap("זיהוי גבולות", exact=True, wait=5):
                shot(f"{mode}_23_crop_detected")
            # drag the top-left corner handle a bit (magnifier shows while dragging)
            tap("תיקונים", exact=True, wait=5)
            shot(f"{mode}_24_after_crop")
        if mode == "light":
            finish_save("high_auto")
        else:
            back(1); shot(f"{mode}_25_cancel_q"); tap("ביטול הסריקה", exact=True)

    sh("cmd uimode night no")
    # 2) lossless: untouched page must be embedded byte-for-byte
    set_prefs("LOSSLESS", dict(base, deskew=False, rot=False))
    share_image("/tmp/tilted.jpg", "tilted.jpg")
    wait_for(["שיפור אוטומטי"], 40); time.sleep(3)
    tap("חזרה למקור", exact=True, wait=3)
    finish_save("lossless")

    # 3) maximum quality on a 48 MP picture: must not crash
    set_prefs("MAX", dict(base, flatten=True, enhance=True))
    share_image("/tmp/big.jpg", "big.jpg")
    got = wait_for(["שיפור אוטומטי"], 60); time.sleep(6)
    shot("light_26_big_review")
    finish_save("max_big")
    log("  memory: " + sh(f"dumpsys meminfo {PKG} | grep -E 'TOTAL PSS|Java Heap|Native Heap' | head -3").replace("\n", " | "))


def pick_in_system_picker(name):
    """Choose a picture in the system picker (Documents UI or Photo picker)."""
    time.sleep(3)
    shot(f"picker_{name}")
    for lb in (name, name.split(".")[0]):
        if tap(lb, wait=2):
            break
    else:
        root = dump()
        hit = None
        if root is not None:
            for n in root.iter("node"):
                d = (n.get("content-desc") or "") + " " + (n.get("text") or "")
                if re.search(r"Photo taken|Image taken|tilted|\.jpg", d) and bounds(n):
                    hit = bounds(n); break
        if hit:
            sh(f"input tap {hit[0]} {hit[1]}"); time.sleep(2)
        else:
            log("  !! picture not found in picker")
    for lb in ("Add (", "Add", "ADD", "Done", "DONE", "Select", "SELECT", "הוספה"):
        if find(lb):
            tap(lb, wait=2); break


def pull_newest_doc(tag):
    lst = sh(f"sh /data/local/tmp/ra sh -c 'ls -t files/docs/*.pdf'").split()
    log(f"  docs: {lst[:3]}")
    if lst:
        sh(f"sh /data/local/tmp/ra cat '{lst[0]}' > /data/local/tmp/{tag}.pdf")
        adb("pull", f"/data/local/tmp/{tag}.pdf", os.path.join(OUT, f"{tag}.pdf"))
        analyze(os.path.join(OUT, f"{tag}.pdf"), tag)


def images_tests():
    log("== pictures to PDF / insert picture (edit screen)")
    make_images()
    import hashlib
    log(f"  tilted.jpg md5={hashlib.md5(open('/tmp/tilted.jpg','rb').read()).hexdigest()[:10]}")
    adb("push", "/tmp/tilted.jpg", "/sdcard/Download/tilted.jpg")
    adb("push", "/tmp/tilted.jpg", "/sdcard/Pictures/tilted.jpg")
    sh("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/tilted.jpg")
    sh("content call --uri content://media/ --method scan_volume --arg external_primary")
    time.sleep(3)
    sh(f"cmd uimode night no")
    for case in ("untouched", "auto"):
        set_prefs("LOSSLESS", {"review": True})
        sh(f"sh /data/local/tmp/ra rm -rf files/docs")
        sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
        if not tap("תמונות ל-PDF", exact=True, wait=2):
            log("  !! images-to-PDF button not found"); continue
        pick_in_system_picker("tilted.jpg")
        got = wait_for(["חזרה למקור"], 40)
        log(f"  [{case}] edit screen: {got}")
        time.sleep(4); shot(f"light_30_images_{case}")
        if case == "auto":
            tap("שיפור אוטומטי", exact=True, wait=7); shot("light_31_images_auto")
        tap("שמירה", exact=True, wait=2)
        wait_for(["SAVE", "Save"], 120); time.sleep(2); shot(f"light_32_images_{case}_saveas")
        back(2)
        pull_newest_doc(f"images_{case}")

    # insert a picture into an open document: single-picture editor
    set_prefs("HIGH", {"review": True})
    open_viewer()
    if tap("חתימה ומילוי", exact=True) and tap("תמונה", exact=True, wait=2):
        sh("input tap 540 1100"); time.sleep(2)
        pick_in_system_picker("tilted.jpg")
        got = wait_for(["חזרה למקור"], 40)
        log(f"  insert picture edit screen: {got}")
        time.sleep(4); shot("light_33_insert_edit"); windows("light_33_insert_edit")
        if tap("חיתוך ופרספקטיבה", exact=True, wait=4) and tap("זיהוי גבולות", exact=True, wait=5):
            shot("light_34_insert_crop")
        tap("שמירה", exact=True, wait=6)
        shot("light_35_insert_placed")
        log("  images in app: " + sh(f"sh /data/local/tmp/ra ls -l files/images").replace("\n", " | "))
    else:
        log("  !! image tool not reached")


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
    bad = []
    try:
        setup()
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        sys.modules["ui_test"] = sys.modules["__main__"]
        part = sys.argv[2] if len(sys.argv) > 2 else "all"
        if part in ("safety", "all"):
            import safety_test
            bad += safety_test.run()
        if part in ("features", "all"):
            import features_test
            bad += features_test.run(sys.argv[3] if len(sys.argv) > 3 else "")
        if part in ("pictures", "all"):
            images_tests()
            scan_tests()
            rep = open(os.path.join(OUT, "report.txt"), encoding="utf-8").read()
            md5 = re.findall(r"tilted.jpg md5=(\w+)", rep)[-1]
            for name, ok in (("untouched picture → PDF is identical to the source", f"[images_untouched] page 1: image 3000x4000 filter=/DCTDecode" in rep and re.search(r"\[images_untouched\].*md5=" + md5, rep)),
                             ("lossless scan is identical to the source", re.search(r"\[lossless\].*md5=" + md5, rep)),
                             ("corrected picture", "[images_auto] page 1" in rep), ("300 DPI scan", "[high_auto] page 1" in rep),
                             ("48 MP picture at full quality", "[max_big] page 1" in rep), ("picture inserted into a document", "insert picture edit screen: חזרה למקור" in rep)):
                log(f"  {'PASS' if ok else 'FAIL'}: {name}")
                if not ok:
                    bad.append(name)
    except Exception as e:
        import traceback
        log(traceback.format_exc()); bad.append(repr(e))
    finally:
        # crash check
        crashes = sh("logcat -d -b crash")
        with open(os.path.join(OUT, "crash_log.txt"), "w", encoding="utf-8") as f:
            f.write(crashes)
        log("crash buffer: " + ("EMPTY" if PKG not in crashes else "HAS RIMONPDF CRASHES"))
        if PKG in crashes:
            bad.append("crash")
        log(f"done in {int(time.time() - t0)}s")
        REPORT.close()
    sys.exit(1 if bad else 0)
