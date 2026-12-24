"""Generates the document collection for the tests. Everything is synthetic: no real documents, names or places."""
import io, os, sys
from pypdf import PdfReader, PdfWriter
from pypdf.generic import ArrayObject, NameObject, NumberObject
from reportlab.lib.pagesizes import A4, A5, landscape
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

FONT = "app/src/main/assets/fonts/DejaVuSans.ttf"


def visual(s):
    """Logical Hebrew → left-to-right drawing order; points stay after their letter."""
    out = []
    for ch in s:
        if "\u0591" <= ch <= "\u05c7" and ch != "\u05be" and out:
            out[-1] += ch
        else:
            out.append(ch)
    return "".join(reversed(out))


def make(d):
    os.makedirs(d, exist_ok=True)
    p = lambda n: os.path.join(d, n)
    pdfmetrics.registerFont(TTFont("D", FONT))

    c = canvas.Canvas(p("hebrew.pdf"), A4)
    c.setFont("D", 20)
    for i, t in enumerate(["בְּרֵאשִׁית הָיָה סֵפֶר", "שורה בלי ניקוד", "ספר שני - Book 2"]):
        c.drawRightString(540, 760 - i * 40, visual(t) if i < 2 else "Book 2 - " + visual("ספר שני"))
    c.showPage(); c.save()

    c = canvas.Canvas(p("form.pdf"), A4)
    c.drawString(72, 760, "Form"); c.acroForm.textfield(name="name", x=72, y=700, width=250, height=24); c.acroForm.checkbox(name="ok", x=72, y=660)
    c.showPage(); c.save()

    # 520 pages with bookmarks; the page size changes far into the file
    c = canvas.Canvas(p("long.pdf"), A4)
    for i in range(520):
        c.setPageSize(landscape(A5) if i >= 300 and i % 7 == 0 else A4)
        c.bookmarkPage(f"p{i}"); c.addOutlineEntry(f"Chapter {i + 1}", f"p{i}")
        c.setFont("Helvetica", 12)
        for k in range(20):
            c.drawString(60, 380 - k * 16, f"Page {i + 1} line {k + 1} lorem ipsum dolor sit amet consectetur")
        c.showPage()
    c.save()

    def crypt(name, user, owner):
        w = PdfWriter(); w.append(p("hebrew.pdf")); w.encrypt(user_password=user, owner_password=owner, algorithm="AES-256", permissions_flag=4); w.write(p(name))
    crypt("password.pdf", "Test1234", "Owner1234")
    crypt("restricted.pdf", "", "Owner1234")

    w = PdfWriter(); w.append(p("form.pdf")); w.pages[0].rotate(90)
    w.pages[0][NameObject("/CropBox")] = ArrayObject([NumberObject(x) for x in (30, 30, 560, 810)]); w.write(p("rotated.pdf"))

    raw = open(p("long.pdf"), "rb").read()
    open(p("damaged.pdf"), "wb").write(b"%PDF-1.4\n" + raw[5000:9000])
    open(p("notpdf.pdf"), "wb").write(b"this is not a pdf file\n" * 50)
    return sorted(os.listdir(d))


if __name__ == "__main__":
    print(make(sys.argv[1]))
