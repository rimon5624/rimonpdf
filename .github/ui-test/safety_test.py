"""v1.4.0: unsaved work, saving, redaction, encryption, lock. Every check logs PASS / FAIL."""
import os, time
import ui_test as U
from ui_test import PKG, OUT, sh, adb, log, tap, find, shot, back, wait_for

RES = []


def check(name, ok, info=""):
    RES.append((name, bool(ok)))
    log(f"  {'PASS' if ok else 'FAIL'}: {name} {info}")


def put(local, name):
    adb("push", local, f"/data/local/tmp/{name}")
    sh(f"sh /data/local/tmp/ra cp /data/local/tmp/{name} files/{name}")


def get(path, name):
    p = os.path.join(OUT, name)
    with open(p, "wb") as f:
        f.write(adb("exec-out", f"sh /data/local/tmp/ra cat '{path}'").stdout)
    return p


def view(name, stop=True):
    if stop:
        sh(f"am force-stop {PKG}")
    sh(f"am start -W -a android.intent.action.VIEW -t application/pdf -d content://{PKG}.files/files/{name} -n {PKG}/.ViewerActivity")
    time.sleep(4)


def draw():
    ok = tap("ציור", exact=True) and tap("עט", exact=True)
    sh("input swipe 300 900 800 1100 400"); time.sleep(1)
    sh("input swipe 300 1100 800 900 400"); time.sleep(2.5)
    return ok


def field(i):
    """Focus the i-th text field."""
    root = U.dump()
    f = [U.bounds(n) for n in root.iter("node") if n.get("class") == "android.widget.EditText" and U.bounds(n)] if root is not None else []
    if i < len(f):
        sh(f"input tap {f[i][0]} {f[i][1]}"); time.sleep(1)
    else:
        log(f"  !! text field {i} not found ({len(f)})")


def pages_annots(path):
    from pypdf import PdfReader
    r = PdfReader(path)
    return len(r.pages), [str(a.get_object().get("/Subtype")) for p in r.pages for a in (p.get("/Annots") or [])]


def secret_left(path, token="SECRET-TOKEN-A"):
    from pypdf import PdfReader
    r = PdfReader(path)
    n = 0
    for i in range(1, int(r.trailer["/Size"])):
        try:
            o = r.get_object(i)
        except Exception:
            continue
        s = str(o) + (o.get_data().decode("latin1") if hasattr(o, "get_data") else "")
        n += token in s
    return n


def drafts():
    log("== unsaved work in a document")
    put(".github/ui-test/sample.pdf", "sample.pdf")
    view("sample.pdf"); draw(); shot("s01_drawn")
    log("  work: " + sh(f"sh /data/local/tmp/ra sh -c 'ls no_backup/work/*'").replace("\n", " "))
    sh(f"am force-stop {PKG}"); time.sleep(1)
    sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
    check("home shows the unsaved document", find("שינויים שלא נשמרו", False)); shot("s02_home_card")
    view("sample.pdf", stop=False)
    check("restore is offered after a kill", find("שחזור", True)); shot("s03_restore")
    tap("שחזור", exact=True, wait=3); shot("s04_restored")
    tap("שמירה", exact=True, wait=5); shot("s05_saved")
    n, a = pages_annots(get("files/sample.pdf", "saved_draft.pdf"))
    check("restored drawing was saved into the file", n == 6 and a.count("/Ink") == 2, f"{n} pages {a}")
    time.sleep(1)
    check("draft removed after saving", "draft.json" not in sh(f"sh /data/local/tmp/ra sh -c 'ls no_backup/work/*'"))

    log("== screen destroyed in the background")
    draw()
    sh("input keyevent 3"); time.sleep(2)
    sh(f"am kill {PKG}"); time.sleep(2)
    check("process really gone", not sh(f"pidof {PKG}").strip())
    sh("input keyevent 187"); time.sleep(2); shot("s06_recents")
    view("sample.pdf", stop=False); shot("s07_back")
    check("work available after process death", find("שחזור", True) or not find("המסמך נסגר לפני השמירה"))
    if find("שחזור", True): tap("שחזור", exact=True, wait=3)
    log("== rotation with unsaved drawing")
    sh("settings put system accelerometer_rotation 0"); sh("settings put system user_rotation 1"); time.sleep(3); shot("s08_landscape")
    check("no restore question on rotation", not find("שחזור", True))
    sh("settings put system user_rotation 0"); time.sleep(2)
    tap("שמירה", exact=True, wait=5)
    n, a = pages_annots(get("files/sample.pdf", "saved_kill.pdf"))
    check("all drawings in the file", a.count("/Ink") == 4, str(a))
    sh(f"am force-stop {PKG}"); sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(4)
    left = sh(f"sh /data/local/tmp/ra sh -c 'ls no_backup/work'").split()
    check("working copies deleted at next start", len(left) == 0, str(left))


def review():
    log("== edit screen: rotation, process death, interrupted save, same names")
    base = {"mode": "DOCUMENT", "color": "COLOR", "kb": 0, "ocr": False, "rot": False, "name": True, "review": True, "deskew": False}
    U.set_prefs("NORMAL", base); sh(f"sh /data/local/tmp/ra rm -rf files/scans")
    U.share_image("/tmp/tilted.jpg", "tilted.jpg")
    wait_for(["שיפור אוטומטי"], 40)
    tap("שיפור אוטומטי", exact=True, wait=5)
    sh("settings put system user_rotation 1"); time.sleep(4); shot("s10_review_landscape")
    check("edit screen survives rotation", find("שמירה", True))
    sh("settings put system user_rotation 0"); time.sleep(3)
    shot("s11_review_portrait")
    sh("input keyevent 3"); time.sleep(2); sh(f"am kill {PKG}"); time.sleep(2)
    check("process really gone (edit)", not sh(f"pidof {PKG}").strip())
    sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {PKG}/.MainActivity"); time.sleep(6)
    check("edit screen survives process death", find("שיפור אוטומטי", True)); shot("s12_review_after_kill")
    tap("שמירה", exact=True, wait=1)
    wait_for(["SAVE", "Save"], 90); time.sleep(1); shot("s13_picker")
    sh(f"am kill {PKG}"); time.sleep(2)
    check("process really gone (picker)", not sh(f"pidof {PKG}").strip())
    back(3); wait_for(["פתיחה"], 20); shot("s14_after_picker")
    ls = sh(f"sh /data/local/tmp/ra sh -c 'ls files/scans/*'")
    check("scan kept although the app was closed during save", ls.count(".pdf") == 1, ls.replace("\n", " "))
    U.set_prefs("NORMAL", base)
    U.share_image("/tmp/tilted.jpg", "tilted.jpg"); wait_for(["שיפור אוטומטי"], 40); time.sleep(1)
    tap("שמירה", exact=True, wait=1); wait_for(["SAVE", "Save"], 90); time.sleep(1); back(3); wait_for(["פתיחה"], 20)
    ls = sh(f"sh /data/local/tmp/ra sh -c 'ls files/scans/*'")
    check("second scan with the same name does not replace the first", ls.count(".pdf") == 2, ls.replace("\n", " "))
    # killed while "save as" is open, then started again from the icon
    U.share_image("/tmp/tilted.jpg", "tilted.jpg"); wait_for(["שיפור אוטומטי"], 40); time.sleep(1)
    tap("שמירה", exact=True, wait=1); wait_for(["SAVE", "Save"], 90); time.sleep(1)
    sh(f"am force-stop {PKG}"); time.sleep(1); sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(6); shot("s15_recovered")
    ls = sh(f"sh /data/local/tmp/ra sh -c 'ls files/scans/*'")
    check("interrupted scan is recovered at the next start", ls.count(".pdf") == 3, ls.replace("\n", " "))


def documents():
    log("== redaction")
    U.set_prefs("NORMAL", {})
    put(".github/ui-test/bookmarks.pdf", "bookmarks.pdf")
    log(f"  token objects before: {secret_left('.github/ui-test/bookmarks.pdf')}")
    view("bookmarks.pdf")
    ok = tap("כלים", exact=True) and tap("השחרה", exact=True, scroll=False)
    if not ok:
        sh("input swipe 200 2020 900 2020 300"); time.sleep(1); ok = tap("השחרה", exact=True)
    sh("input swipe 60 420 1000 700 500"); time.sleep(2); shot("s20_redact_marked")
    tap("שמירה", exact=True, wait=6); shot("s21_redact_saved")
    p = get("files/bookmarks.pdf", "redacted.pdf")
    check("redacted text is really gone", ok and secret_left(p) == 0, f"objects with the text: {secret_left(p)}")
    check("other page intact", secret_left(p, "PUBLIC") >= 1)

    log("== signed document")
    put(".github/ui-test/signed.pdf", "signed.pdf")
    before = open(".github/ui-test/signed.pdf", "rb").read()
    view("signed.pdf"); time.sleep(1); draw()
    tap("שמירה", exact=True, wait=3); shot("s22_signed_warning")
    check("warning before breaking a signature", find("המסמך חתום דיגיטלית"))
    check("signed original untouched", open(get("files/signed.pdf", "signed_after.pdf"), "rb").read() == before)
    tap("ביטול", exact=True)

    log("== password")
    put(".github/ui-test/sample.pdf", "pw.pdf")
    view("pw.pdf")
    if tap("עוד", exact=True) and tap("סיסמה", scroll=True, sx=300, wait=2):
        for i in (0, 1):
            field(i); sh("input text Test1234"); time.sleep(1)
        shot("s23_password"); back(1)
        tap("הגדרת סיסמה", exact=True, wait=2)
        tap("שמירה", exact=True, wait=6); shot("s24_password_saved")
        from pypdf import PdfReader
        r = PdfReader(get("files/pw.pdf", "encrypted.pdf"))
        e = r.trailer.get("/Encrypt")
        e = e.get_object() if e is not None else {}
        check("AES-256 encryption", e.get("/V") == 5 and r.is_encrypted, f"V={e.get('/V')} R={e.get('/R')}")
        view("pw.pdf"); shot("s25_password_ask")
        check("password is asked", find("המסמך מוגן בסיסמה"))
        field(0); sh("input text Test1234"); time.sleep(1); back(1)
        tap("פתיחה", exact=True, wait=5); shot("s26_password_open")
        check("AES-256 file opens with the password", find("עמודים", True) and not find("המסמך מוגן בסיסמה"))


def lock():
    log("== app lock")
    import html
    sh("locksettings set-pin 1234")
    prefs = '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n<boolean name="lang_chosen" value="true" />\n<boolean name="auto_update" value="false" />\n<boolean name="app_lock" value="true" />\n</map>\n'
    open("/tmp/l.xml", "w").write(prefs); sh(f"am force-stop {PKG}")
    adb("push", "/tmp/l.xml", "/data/local/tmp/rimonpdf.xml"); sh(f"sh /data/local/tmp/ra cp /data/local/tmp/rimonpdf.xml shared_prefs/rimonpdf.xml")
    try:
        sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(3)
        check("home is closed before unlocking", not find("תמונות ל-PDF", True))
        check("screenshots blocked", "SECURE" in "".join(l for l in sh("dumpsys window windows").split("Window #") if PKG in l))
        sh("input text 1234"); time.sleep(1); sh("input keyevent 66"); time.sleep(3)
        check("opens after the PIN", find("תמונות ל-PDF", True))
        sh("input keyevent 3"); time.sleep(65)
        sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {PKG}/.MainActivity"); time.sleep(3)
        check("locks again after a minute in the background", not find("תמונות ל-PDF", True))
    finally:
        sh(f"am force-stop {PKG}"); sh("locksettings clear --old 1234")


def suite(name, fns):
    """Runs the groups; a group with a failure gets one more chance (emulators are not perfectly steady)."""
    bad = []
    for f in fns:
        for attempt in (1, 2):
            RES.clear()
            try:
                f()
            except Exception as e:
                import traceback; log(traceback.format_exc()[-900:])
                check(f.__name__ + " finished", False, repr(e))
            wrong = [n for n, ok in RES if not ok]
            log(f"  -- {f.__name__}: {len(RES) - len(wrong)}/{len(RES)}" + (" (attempt 2)" if attempt == 2 else ""))
            if not wrong:
                break
            shot(f"fail_{f.__name__}_{attempt}")
        bad += wrong
    log(f"== {name}: " + ("ALL PASSED" if not bad else "FAILED: " + "; ".join(bad)))
    return bad


def run():
    U.make_images()
    return suite("safety", (drafts, review, documents, lock))
