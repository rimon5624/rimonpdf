"""v1.5.0: document collection, large text, accessibility and the new features. Runs on the minified build."""
import os, time
import ui_test as U
import safety_test as S
from ui_test import PKG, OUT, sh, adb, log, tap, find, shot, back, wait_for
from safety_test import check, put, get, view, field, draw, pages_annots

RA = "sh /data/local/tmp/ra"


def texts():
    r = U.dump()
    return [] if r is None else [(n.get("text") or "") + "|" + (n.get("content-desc") or "") for n in r.iter("node")]


def home():
    for _ in range(3):
        sh(f"am force-stop {PKG}"); time.sleep(1)
        r = sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
        if find("תמונות ל-PDF", True):
            return
        log("  (home did not open) " + r.replace("\n", " ")[-200:] + " focus: " + sh("dumpsys window | grep mCurrentFocus").strip())
        back()


def save_picker():
    """Confirm the system 'save as' screen (Downloads)."""
    wait_for(["SAVE", "Save"], 90); time.sleep(1)
    ok = tap("SAVE", exact=True, wait=3) or tap("Save", exact=True, wait=3)
    return ok


def collection():
    log("== document collection")
    import corpus
    log("  " + " ".join(corpus.make("/tmp/corpus")))
    U.set_prefs("NORMAL", {})
    for n in ("form.pdf", "rotated.pdf", "restricted.pdf", "hebrew.pdf"):
        put("/tmp/corpus/" + n, n); view(n); shot("c_" + n[:-4])
        ok = find("עמוד 1 מתוך 1", True)
        if n == "rotated.pdf":      # a wide, short page: draw inside it
            tap("ציור", exact=True); tap("עט", exact=True)
            sh("input swipe 200 350 700 450 400"); time.sleep(1); sh("input swipe 200 450 700 350 400"); time.sleep(2)
        else:
            draw()
        tap("שמירה", exact=True, wait=5)
        if find("המסמך חתום"): back()
        try:
            pg, an = pages_annots(get("files/" + n, "out_" + n))
        except Exception as e:
            pg, an = 0, [repr(e)]
        check(f"{n}: opens, can be marked and saved", ok and pg == 1 and an.count("/Ink") == 2, f"{pg} {an}")
    for n in ("damaged.pdf", "notpdf.pdf"):
        put("/tmp/corpus/" + n, n); view(n); shot("c_" + n[:-4])
        check(f"{n}: clear message, no crash", find("הקובץ פגום") and sh(f"pidof {PKG}").strip())
    put("/tmp/corpus/password.pdf", "password.pdf"); view("password.pdf")
    check("password.pdf: asks for the password", find("המסמך מוגן בסיסמה"))
    field(0); sh("input text Test1234"); time.sleep(1); back(1); tap("פתיחה", exact=True, wait=5)
    check("password.pdf: opens", find("עמוד 1 מתוך 1", True))


def niqqud():
    log("== search without vowel points")
    put("/tmp/corpus/hebrew.pdf", "hebrew.pdf")
    for q in ("בראשית", "ספר"):
        sh(f"am force-stop {PKG}")
        sh(f"am start -W -d content://{PKG}.files/files/hebrew.pdf --es search {q} -n {PKG}/.ViewerActivity"); time.sleep(5)
        t = [x for x in texts() if "מתוך" in x or "תוצאות" in x or "אין" in x]
        shot("n_" + ("1" if q == "בראשית" else "2"))
        check(f"found: {q}", any(("1 מתוך 1" if q == "בראשית" else "מתוך 2") in x for x in t if "עמוד" not in x), str(t))


def long_file():
    log("== 520 pages")
    put("/tmp/corpus/long.pdf", "long.pdf")
    sh(f"am force-stop {PKG}"); t = time.time()
    sh(f"am start -W -d content://{PKG}.files/files/long.pdf -n {PKG}/.ViewerActivity")
    got = wait_for(["עמוד 1 מתוך 520"], 40); dt = time.time() - t
    check("first page of 520 is shown quickly", got and dt < 15, f"{dt:.1f}s including the test tool")
    shot("l_open"); time.sleep(6)
    sh(f"am start -W -d content://{PKG}.files/files/long.pdf --ei page 350 -n {PKG}/.ViewerActivity"); time.sleep(1)
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -d content://{PKG}.files/files/long.pdf --ei page 350 -n {PKG}/.ViewerActivity"); time.sleep(8); shot("l_351")
    check("jump to page 351, stays there after measuring", find("עמוד 351 מתוך 520", True), str([x for x in texts() if "מתוך" in x]))
    log("  memory: " + " ".join(sh(f"dumpsys meminfo {PKG} | grep 'TOTAL PSS'").split()[:3]))


def signing():
    log("== digital signature on the minified build")
    put(".github/ui-test/signed.pdf", "signed.pdf"); view("signed.pdf")
    tap("עוד", exact=True); tap("חתימה דיגיטלית", exact=True, scroll=True, sx=300, wait=4); shot("d_sign")
    t = texts()
    check("signature is verified", any("Test Signer" in x for x in t) and not any("לא תקינה" in x or "אינה תקינה" in x for x in t), str([x for x in t if "חתימ" in x])[:300])
    sh(f"{RA} rm -rf files/certs")
    field(0); sh("input text Tester"); back(1)
    for i in (3, 4):
        field(i); sh("input text Test1234"); time.sleep(1); back(1)
    tap("יצירת תעודה", exact=True, wait=6); shot("d_cert")
    check("certificate is created", "signing.p12" in sh(f"{RA} ls files/certs"))


def pdfa():
    log("== PDF/A")
    sh("rm -f /sdcard/Download/*_archive*.pdf")
    for n in ("hebrew.pdf", "form.pdf"):
        put("/tmp/corpus/" + n, n); view(n)
        tap("עוד", exact=True); tap("ייצוא לארכוב (PDF/A)", exact=True, scroll=True, sx=300, wait=2)
        tap("ייצוא", exact=True, wait=2); save_picker(); time.sleep(6)
        f = f"/sdcard/Download/{n[:-4]}_archive.pdf"
        adb("pull", f, os.path.join(OUT, f"pdfa_{n}"))
        p = os.path.join(OUT, f"pdfa_{n}")
        check(f"PDF/A copy of {n}", os.path.exists(p) and os.path.getsize(p) > 5000)


def camera():
    log("== own camera")
    U.EXTRA_PREFS = '<boolean name="own_camera" value="true" />\n<boolean name="auto_capture" value="false" />\n'
    U.set_prefs("MAX", {"mode": "DOCUMENT", "ocr": False, "rot": False, "name": False, "review": True}); U.EXTRA_PREFS = ""
    sh(f"am start -W -a com.rimon.pdf.SCAN -n {PKG}/.MainActivity"); time.sleep(3)
    tap("התחל סריקה", exact=True, scroll=True, wait=6); shot("k_camera")
    res = [x for x in texts() if "פיקסלים" in x]
    tap("צילום", exact=True, wait=6); shot("k_after")
    ok = tap("סיום (1)", exact=True, wait=5)
    check("picture taken with the own camera", ok, str(res))
    got = wait_for(["שיפור אוטומטי"], 30); shot("k_review")
    check("picture opens in the edit screen", got)
    f = sh(f"{RA} sh -c 'ls -la cache/camscan'"); log("  " + f.replace("\n", " "))


def settings_tap(label, wait=2):
    home(); tap("הגדרות", exact=True, wait=2)
    for _ in range(9):
        if find(label, True):
            return tap(label, exact=True, wait=wait)
        sh("input swipe 540 1500 540 700 300"); time.sleep(0.7)
    return tap(label, exact=True, wait=wait)


def maintenance():
    log("== backup, problem report, update, widget")
    U.set_prefs("HIGH", {}); sh("rm -f /sdcard/Download/RimonPDF_backup*")
    settings_tap("גיבוי הגדרות"); 
    for i in (0, 1):
        field(i); sh("input text Test1234"); time.sleep(1)
    back(1); shot("m_backup"); tap("הבא", exact=True, wait=2); save_picker(); time.sleep(3)
    size = sh("ls -l /sdcard/Download/ | grep RimonPDF_backup")
    check("backup file written", "RimonPDF_backup" in size, size.strip())
    raw = adb("exec-out", "cat /sdcard/Download/RimonPDF_backup.rbk").stdout
    check("backup is encrypted", raw[:8] == b"RIMONBK1" and b"img_quality" not in raw)
    U.set_prefs("NORMAL", {})
    for pw, want in (("Wrong999", "NORMAL"), ("Test1234", "HIGH")):
        settings_tap("שחזור מגיבוי"); field(0); sh(f"input text {pw}"); time.sleep(1); back(1)
        tap("הבא", exact=True, wait=4)
        shot(f"m_restore_picker_{want}")
        for _ in range(3):
            if not find("RimonPDF_backup.rbk", True):      # exact: "Preview the file …" is a different button
                break
            tap("RimonPDF_backup.rbk", exact=True, wait=4); shot(f"m_restore_after_{want}")
        check("backup file accepted by the picker", not find("RimonPDF_backup.rbk", True))
        now = sh(f"{RA} cat shared_prefs/rimonpdf.xml")
        check(f"restore with {'the right' if want == 'HIGH' else 'a wrong'} password", f'img_quality">{want}<' in now)

    real = sh("logcat -d -b crash")
    check("no crash so far", PKG not in real, real[-600:] if PKG in real else "")
    home(); sh(f"am crash {PKG}"); time.sleep(3)
    n = sh(f"{RA} ls no_backup/crash").split()
    home(); shot("m_crash_card")
    check("crash is recorded and offered for sharing", n and find("האפליקציה נסגרה בגלל תקלה"), str(n))
    sh("logcat -b crash -c")

    settings_tap("בדיקת עדכונים", wait=8); shot("m_update")
    check("newer version is found (test build says 1.0.0)", find("זמינה"), sh("logcat -d -s RimonPDF:W | tail -3").strip())
    if tap("הקישו להורדה", wait=30):
        for _ in range(12):
            if not find("מוריד"): break
            time.sleep(5)
        shot("m_update_install")
        t = " ".join(texts())
        check("update downloaded, installer or permission screen opens", PKG in sh("dumpsys activity activities | grep -i 'packageinstaller\\|ManageExternalSources\\|unknown'") or "nstall" in t or "unknown" in t.lower(), t[:200])

    sh("input keyevent 3")
    if settings_tap("הוספת ווידג׳ט למסך הבית", wait=3):
        shot("m_widget_dialog"); tap("Add to home screen", wait=3) or tap("הוספה", wait=3)
        sh("input keyevent 3"); time.sleep(3); shot("m_widget")
        check("widget is on the home screen", find("סריקת מסמך") or "RimonWidget" in sh("dumpsys appwidget | grep -A3 'views=\\|provider='"))


def audit(name, seen):
    """Buttons without a spoken label, and touch targets that are too small."""
    r = U.dump()
    if r is None: return
    dens = int(sh("wm density").split()[-1]) / 160
    for n in r.iter("node"):
        if n.get("clickable") != "true" or n.get("package") != PKG or n.get("enabled") != "true": continue
        lab = "".join((x.get("text") or "") + (x.get("content-desc") or "") for x in n.iter("node"))
        import re
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        w, h = (x2 - x1) / dens, (y2 - y1) / dens
        if w < 2 or h < 40 or (w < 40 and not lab.strip()): continue      # cut by the edge of a scrolling list
        if not lab.strip(): seen["label"].append(f"{name} {n.get('class').split('.')[-1]} {n.get('bounds')}")
        if (w < 40 or h < 40) and n.get("class") != "android.widget.EditText" and x1 > 0 and x2 < 1080 and y2 < 2200: seen["small"].append(f"{name} '{lab[:20]}' {w:.0f}x{h:.0f}")


def large_text():
    log("== accessibility and large text")
    seen = {"label": [], "small": []}
    U.make_images()
    U.set_prefs("NORMAL", {}); put(".github/ui-test/sample.pdf", "sample.pdf")
    try:
        for scale in ("1.0", "1.8"):
            sh(f"settings put system font_scale {scale}"); time.sleep(2); t = scale.replace(".", "")
            home(); shot(f"f{t}_home"); audit("home", seen)
            tap("הגדרות", exact=True, wait=2); shot(f"f{t}_settings"); audit("settings", seen); back()
            tap("סריקת מסמך", exact=True, wait=2); shot(f"f{t}_scan"); audit("scan", seen); back()
            view("sample.pdf"); shot(f"f{t}_viewer"); audit("viewer", seen)
            for c in ("סימון", "ציור", "חתימה ומילוי", "כלים"):
                ok = tap(c, exact=True, wait=1); audit(c, seen)
                if scale != "1.0": check(f"large text: tab {c} reachable", ok)
            shot(f"f{t}_tools")
            tap("עמודים", exact=True, wait=3); shot(f"f{t}_pages"); audit("pages", seen); back()
            tap("עוד", exact=True, wait=1); shot(f"f{t}_menu"); back()
            U.share_image("/tmp/tilted.jpg", "tilted.jpg"); wait_for(["שיפור אוטומטי"], 40); time.sleep(2); shot(f"f{t}_review"); audit("review", seen)
            if scale != "1.0": check("large text: save button in the edit screen", find("שמירה", True))
    finally:
        sh("settings put system font_scale 1.0")
    for k in seen: seen[k] = sorted(set(seen[k])); log(f"  {k}: {len(seen[k])} " + " ; ".join(seen[k][:40]))
    check("every button has a spoken label", not seen["label"])


def pixels(name):
    from PIL import Image
    shot(name)
    return Image.open(os.path.join(OUT, name + ".png")).convert("RGB")


def bars():
    """(bottom edge of the top bar, top edge of the bottom toolbar) in pixels, from the buttons inside them."""
    import re
    top, low = 0, None
    r = U.dump()
    for n in (r.iter("node") if r is not None else []):
        d = (n.get("text") or "") + (n.get("content-desc") or "")
        b = list(map(int, re.findall(r"\d+", n.get("bounds") or "0 0 0 0")))
        if d in ("שמירה", "חיפוש", "הבא", "הקודם"): top = max(top, b[3])
        if d in ("כלים", "עמודים"): low = b[1] if low is None else min(low, b[1])
    return top, low


def red_rows(im, x0=0.2, x1=0.8):
    """Rows that belong to the red title strip printed at the top of every sample page."""
    w, h = im.size
    out = []
    for y in range(0, h, 2):
        n = sum(1 for k in range(40) if (lambda p: 185 < p[0] < 212 and 25 < p[1] < 55 and 40 < p[2] < 75)(im.getpixel((int(w * (x0 + (x1 - x0) * k / 40)), y))))
        if n > 14: out.append(y)
    return out


def sides_free(w, label):
    """No control of ours may sit in the strip of the phone's own buttons (48dp = 126px, at the right in landscape)."""
    import re
    bad = []
    r = U.dump()
    for n in (r.iter("node") if r is not None else []):
        if n.get("clickable") != "true" or n.get("package") != PKG: continue
        b = list(map(int, re.findall(r"\d+", n.get("bounds") or "0 0 0 0")))
        if b[2] - b[0] < w * 0.8 and b[2] > w - 120: bad.append(((n.get("text") or "") + (n.get("content-desc") or ""), b))
    check(f"{label}: no button under the phone's own buttons", not bad, str(bad[:4]))


def under_bars():
    log("== nothing stays hidden behind the bars")
    import corpus
    corpus.make("/tmp/corpus")
    put(".github/ui-test/sample.pdf", "sample.pdf"); put("/tmp/corpus/hebrew.pdf", "hebrew.pdf")
    sh("cmd uimode night no")
    for mode in ("VERTICAL", "DOUBLE", "HORIZONTAL"):
        U.EXTRA_PREFS = f'<string name="view_mode">{mode}</string>\n<boolean name="cover_alone" value="true" />\n'
        U.set_prefs("NORMAL", {}); U.EXTRA_PREFS = ""
        for turn in ("portrait", "landscape"):
            sh("settings put system accelerometer_rotation 0"); sh(f"settings put system user_rotation {0 if turn == 'portrait' else 1}"); time.sleep(3)
            view("sample.pdf"); time.sleep(2)
            for _ in range(3):      # the emulator's portrait-only launcher can swallow a rotation; ask again with our screen in front
                size = pixels("b_turn").size
                if (size[0] > size[1]) == (turn == "landscape"): break
                sh(f"cmd window user-rotation lock {0 if turn == 'portrait' else 1}"); time.sleep(3)
            top, low = bars(); n = f"b_{mode.lower()}_{turn}"
            im = pixels(n)
            check(f"{mode} {turn}: the screen really is {turn}", (im.size[0] > im.size[1]) == (turn == "landscape"), str(im.size))
            if turn == "landscape":
                sides_free(im.size[0], f"{mode} {turn}")
            wide = (0.35, 0.65) if mode != "VERTICAL" else (0.2, 0.8)
            rows = red_rows(im, *wide)
            strip = [y for y in rows if y < top + im.size[1] * 0.5]
            check(f"{mode} {turn}: page title starts below the top bar", strip and strip[0] >= top + 6, f"bar ends {top}, title {strip[:1]}..{strip[-1:]}")
            if mode == "HORIZONTAL":
                # the whole page must fit: grey background visible right above the toolbar
                p = im.getpixel((im.size[0] // 2, low - 24)) if low else (255, 255, 255)
                check(f"{mode} {turn}: page ends above the toolbar", p != (255, 255, 255), str(p))
            if turn == "portrait":
                sh(f"input tap {im.size[0] // 2} 1300"); time.sleep(2)
                im2 = pixels(n + "_full"); r2 = red_rows(im2, *wide)
                check(f"{mode}: title visible also with the bars closed", r2 and r2[0] >= 130, f"{r2[:1]}")
                sh(f"input tap {im.size[0] // 2} 1300"); time.sleep(2)
                r3 = red_rows(pixels(n + "_again"), *wide)
                check(f"{mode}: title below the bar again when it returns", r3 and abs(r3[0] - rows[0]) <= 4, f"{r3[:1]} {rows[:1]}")
    # a full-screen page (page manager) in landscape, night pages in a light app
    U.EXTRA_PREFS = '<string name="color_mode">NIGHT</string>\n'; U.set_prefs("NORMAL", {}); U.EXTRA_PREFS = ""; view("sample.pdf"); time.sleep(2); im = pixels("b_night_landscape")
    a, b = im.getpixel((im.size[0] - 8, 500)), im.getpixel((im.size[0] - 220, 500))
    check("night: the strip at the side has the colour of the page background", max(abs(x - y) for x, y in zip(a, b)) < 12, f"{a} {b}")
    tap("עמודים"); time.sleep(3); shot("b_pages_landscape"); sides_free(im.size[0], "page manager landscape")
    sh("settings put system user_rotation 0"); time.sleep(3)
    # large letters
    sh("settings put system font_scale 1.5"); time.sleep(1); U.set_prefs("NORMAL", {})
    view("sample.pdf"); time.sleep(2); top, _ = bars(); r = red_rows(pixels("b_large_font"))
    check("large font: page title below the top bar", r and r[0] >= top + 6, f"bar {top}, title {r[:1]}")
    sh("settings put system font_scale 1.0"); time.sleep(1)
    U.set_prefs("NORMAL", {})
    # jump to a page in the middle, and scroll to the very end
    sh(f"am start -W -d content://{PKG}.files/files/sample.pdf --ei page 3 -n {PKG}/.ViewerActivity"); time.sleep(6)
    top, low = bars(); r = red_rows(pixels("b_page4")); r = [y for y in r if y > top - 200]
    check("jump to page 4: its title is below the bar", r and top <= r[0] < top + 260 and find("עמוד 4 מתוך 6", True), f"bar {top}, title {r[:1]}")
    for _ in range(8): sh("input swipe 540 1700 540 500 120")
    time.sleep(3); im = pixels("b_end"); top, low = bars()
    p = im.getpixel((540, low - 24))
    check("end of the last page is above the toolbar", p != (255, 255, 255) and p[0] > 200, str(p))
    # a search result in the first line of a page
    sh(f"am force-stop {PKG}"); sh(f"am start -W -d content://{PKG}.files/files/hebrew.pdf --es search בראשית -n {PKG}/.ViewerActivity"); time.sleep(6)
    top, _ = bars(); im = pixels("b_search")
    hit = [y for y in range(0, im.size[1], 2) if sum(1 for x in range(300, 1060, 4) if (lambda q: q[0] > 235 and 90 < q[1] < 200 and q[2] < 175 and q[0] - q[2] > 70)(im.getpixel((x, y)))) >= 8]
    check("search result in the first line is visible below the search bar", hit and hit[0] > top, f"bar {top}, result {hit[:1]}..{hit[-1:]}")


def run(only=""):
    groups = (under_bars, collection, niqqud, long_file, signing, pdfa, camera, maintenance, large_text)
    return S.suite("features", [g for g in groups if not only or g.__name__ == only])
