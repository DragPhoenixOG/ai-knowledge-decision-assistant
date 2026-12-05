#!/usr/bin/env python3
"""Builds the test-data PDFs from their Markdown sources.

    pip install reportlab        # once
    python3 test-data/generate_pdfs.py

Reads test-data/source/<org>/<Name>.md and writes test-data/<org>/<Name>.pdf. The PDFs are
committed, so this is only needed after editing a source.

The sources use a small Markdown subset: "# " title, "> " subtitle line, "## " and "### "
headings, paragraphs, "- " bullets, "1. " numbered steps, "| a | b |" tables (first row is the
header), **bold**, and a line with only "---" for a page break. Page breaks are explicit so
that page references ("Scholarship_Rules.pdf — Page 2") stay stable; the script fails if a
page's content overflows onto an extra page.
"""

import re
import sys
from pathlib import Path

from reportlab import rl_config
from reportlab.lib import colors
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle, getSampleStyleSheet
from reportlab.lib.units import mm
from reportlab.pdfgen import canvas
from reportlab.platypus import (ListFlowable, ListItem, PageBreak, Paragraph,
                                SimpleDocTemplate, Spacer, Table, TableStyle)

# Same input, same bytes: no timestamps or random IDs, so regenerating doesn't churn git.
rl_config.invariant = 1

ROOT = Path(__file__).resolve().parent
ORGANIZATIONS = {
    "org-a": "Acme University",
    "org-b": "Globex Corporation",
    "org-c": "Ash Hospitality",
    "org-d": "Vicky's Restro",
}

styles = getSampleStyleSheet()
BODY = ParagraphStyle("Body", parent=styles["BodyText"], fontName="Helvetica", fontSize=10,
                      leading=14, spaceAfter=6, alignment=TA_LEFT)
TITLE = ParagraphStyle("Title", parent=styles["Title"], fontName="Helvetica-Bold", fontSize=20,
                       leading=24, spaceAfter=4, alignment=TA_LEFT)
SUBTITLE = ParagraphStyle("Subtitle", parent=BODY, textColor=colors.HexColor("#555555"),
                          fontName="Helvetica-Oblique", spaceAfter=14)
H2 = ParagraphStyle("H2", parent=styles["Heading2"], fontName="Helvetica-Bold", fontSize=13,
                    leading=17, spaceBefore=10, spaceAfter=6)
H3 = ParagraphStyle("H3", parent=styles["Heading3"], fontName="Helvetica-Bold", fontSize=11,
                    leading=15, spaceBefore=6, spaceAfter=4)
CELL = ParagraphStyle("Cell", parent=BODY, fontSize=9, leading=12, spaceAfter=0)
CELL_HEAD = ParagraphStyle("CellHead", parent=CELL, fontName="Helvetica-Bold")


def inline(text):
    """Escapes XML and turns **bold** into <b>."""
    text = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return re.sub(r"\*\*(.+?)\*\*", r"<b>\1</b>", text)


def table(rows):
    data = [[Paragraph(inline(c), CELL_HEAD if i == 0 else CELL) for c in row] for i, row in enumerate(rows)]
    columns = len(rows[0])
    width = A4[0] - 40 * mm
    widths = [width * 0.36, width * 0.64] if columns == 2 else [width / columns] * columns
    t = Table(data, colWidths=widths, repeatRows=1)
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#E8EEF4")),
        ("GRID", (0, 0), (-1, -1), 0.5, colors.HexColor("#B0BCC8")),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("TOPPADDING", (0, 0), (-1, -1), 3),
        ("BOTTOMPADDING", (0, 0), (-1, -1), 3),
    ]))
    return t


def parse(source):
    """Returns (title, flowables, expected page count)."""
    lines = source.splitlines()
    flowables, paragraph, items, rows = [], [], [], []
    list_kind = None
    title = None
    pages = 1

    def flush():
        nonlocal paragraph, items, rows, list_kind
        if paragraph:
            flowables.append(Paragraph(inline(" ".join(paragraph)), BODY))
            paragraph = []
        if items:
            flowables.append(ListFlowable(
                [ListItem(Paragraph(inline(i), BODY), leftIndent=14) for i in items],
                bulletType="1" if list_kind == "numbered" else "bullet",
                start="1" if list_kind == "numbered" else "•", bulletFormat="%s." if list_kind == "numbered" else None,
                leftIndent=16, bulletFontSize=9))
            items, list_kind = [], None
        if rows:
            flowables.append(table(rows))
            flowables.append(Spacer(1, 6))
            rows = []

    for raw in lines:
        line = raw.rstrip()
        if line.strip() == "---":
            flush()
            flowables.append(PageBreak())
            pages += 1
        elif line.startswith("# "):
            flush()
            title = line[2:].strip()
            flowables.append(Paragraph(inline(title), TITLE))
        elif line.startswith("> "):
            flush()
            flowables.append(Paragraph(inline(line[2:]), SUBTITLE))
        elif line.startswith("## "):
            flush()
            flowables.append(Paragraph(inline(line[3:]), H2))
        elif line.startswith("### "):
            flush()
            flowables.append(Paragraph(inline(line[4:]), H3))
        elif line.startswith("|"):
            if paragraph or items:
                flush()
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if not all(re.fullmatch(r":?-+:?", c) for c in cells):
                rows.append(cells)
        elif re.match(r"^- ", line):
            if list_kind == "numbered" or paragraph or rows:
                flush()
            list_kind = "bullet"
            items.append(line[2:])
        elif re.match(r"^\d+\. ", line):
            if list_kind == "bullet" or paragraph or rows:
                flush()
            list_kind = "numbered"
            items.append(re.sub(r"^\d+\. ", "", line))
        elif not line.strip():
            flush()
        else:
            if items or rows:
                flush()
            paragraph.append(line.strip())
    flush()
    if title is None:
        raise ValueError("the source has no '# ' title line")
    return title, flowables, pages


def numbered_canvas(organization, title):
    """A canvas that adds a header and a "Page N of M" footer once the page count is known."""

    class NumberedCanvas(canvas.Canvas):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, **kwargs)
            self._pages = []

        def showPage(self):
            self._pages.append(dict(self.__dict__))
            self._startPage()

        def save(self):
            total = len(self._pages)
            for state in self._pages:
                self.__dict__.update(state)
                self._decorate(total)
                super().showPage()
            super().save()

        def _decorate(self, total):
            width, height = A4
            self.setFont("Helvetica", 8)
            self.setFillColor(colors.HexColor("#666666"))
            self.drawString(20 * mm, height - 12 * mm, organization)
            self.drawRightString(width - 20 * mm, height - 12 * mm, title)
            self.drawString(20 * mm, 10 * mm, f"{organization} · {title}")
            self.drawRightString(width - 20 * mm, 10 * mm, f"Page {self._pageNumber} of {total}")

    return NumberedCanvas


def build(source_path, organization, output_path):
    title, flowables, expected_pages = parse(source_path.read_text(encoding="utf-8"))
    doc = SimpleDocTemplate(str(output_path), pagesize=A4, leftMargin=20 * mm, rightMargin=20 * mm,
                            topMargin=20 * mm, bottomMargin=18 * mm, title=title, author=organization,
                            subject=f"{organization} — {title} (synthetic test data)")
    doc.build(flowables, canvasmaker=numbered_canvas(organization, title))
    pages = doc.page - 0  # SimpleDocTemplate leaves the last page number here
    if pages != expected_pages:
        raise SystemExit(f"{source_path.name}: content overflows: {pages} pages built, "
                         f"{expected_pages} expected from the '---' page breaks. Shorten a page.")
    return pages


def main():
    built = 0
    for folder, organization in ORGANIZATIONS.items():
        out_dir = ROOT / folder
        out_dir.mkdir(exist_ok=True)
        for source in sorted((ROOT / "source" / folder).glob("*.md")):
            output = out_dir / (source.stem + ".pdf")
            pages = build(source, organization, output)
            print(f"{output.relative_to(ROOT)}: {pages} page(s), {output.stat().st_size // 1024} KB")
            built += 1
    if built == 0:
        sys.exit("No sources found under test-data/source/")


if __name__ == "__main__":
    main()
