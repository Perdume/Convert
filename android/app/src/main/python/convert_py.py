"""앱 안에서 Python으로 처리하는 변환 (Chaquopy).

- HWP → ODT        : pyhwp (서버 app/hwp5odt_worker.py 와 같은 방식)
- HWPX → ODT       : hwpx_odt.py
- 페이지 이미지 → PPTX / DOCX / HWPX : 서버 app/convert.py 의 _pdf_to_* 와 같은 결과

페이지 이미지는 Kotlin 쪽에서 안드로이드 PdfRenderer 로 그려 PNG 파일로 넘긴다.
pages 인자는 [(png 경로, 폭 pt, 높이 pt), ...] 목록이다.
"""
import io

# HWPX 내부 단위: 1 HWPUNIT = 1/7200 inch, PDF 포인트(1/72 inch) = 100 HWPUNIT
_HWPUNIT_PER_PT = 100
_MM_PER_PT = 25.4 / 72
_EMU_PER_PT = 12700


def _pages(pages):
    """Java 리스트/배열로 넘어와도 (경로, 폭, 높이) 튜플로 다룬다."""
    out = []
    for p in pages:
        path, w, h = p[0], p[1], p[2]
        out.append((str(path), float(w), float(h)))
    if not out:
        raise ValueError("변환할 페이지가 없습니다.")
    return out


def _read(path):
    with open(path, "rb") as f:
        return f.read()


def hwp_to_odt(src, dst):
    """HWP 5.0 문서를 ODT로. 엄격한 ODF 스키마 검증은 끈다 (LibreOffice는 그런 ODT도 연다)."""
    from hwp5.hwp5odt import ODTPackage, ODTTransform
    from hwp5.xmlmodel import Hwp5File

    class NoValidateODTTransform(ODTTransform):
        def make_odf_validator(self):
            return None

    transform = NoValidateODTTransform()
    pkg = ODTPackage(str(dst))
    try:
        hwp5file = Hwp5File(str(src))
        try:
            transform.transform_hwp5_to_package(hwp5file, pkg)
        finally:
            hwp5file.close()
    finally:
        pkg.close()


def hwpx_to_odt(src, dst):
    """HWPX 문서를 ODT로 (hwpx_odt.py — 표준 라이브러리만 쓴다)."""
    import hwpx_odt
    hwpx_odt.hwpx_to_odt(str(src), str(dst))


def pages_to_pptx(pages, dst):
    from pptx import Presentation
    from pptx.util import Emu

    pres = Presentation()
    blank = pres.slide_layouts[6]
    first = True
    for path, w_pt, h_pt in _pages(pages):
        if first:
            pres.slide_width = Emu(int(w_pt * _EMU_PER_PT))
            pres.slide_height = Emu(int(h_pt * _EMU_PER_PT))
            first = False
        slide = pres.slides.add_slide(blank)
        slide.shapes.add_picture(io.BytesIO(_read(path)), 0, 0,
                                 width=pres.slide_width, height=pres.slide_height)
    pres.save(str(dst))


def pages_to_docx(pages, dst):
    """페이지를 전면 이미지로 배치한 워드 문서 (한 문단 = 한 페이지)."""
    from docx import Document
    from docx.shared import Emu

    doc = Document()
    section = doc.sections[0]
    first = True
    for path, w_pt, h_pt in _pages(pages):
        if first:
            section.page_width = Emu(int(w_pt * _EMU_PER_PT))
            section.page_height = Emu(int(h_pt * _EMU_PER_PT))
            section.left_margin = section.right_margin = Emu(0)
            section.top_margin = section.bottom_margin = Emu(0)
            section.header_distance = section.footer_distance = Emu(0)
            first = False
        p = doc.add_paragraph()
        p.paragraph_format.space_before = Emu(0)
        p.paragraph_format.space_after = Emu(0)
        p.add_run().add_picture(io.BytesIO(_read(path)),
                                width=Emu(int(w_pt * _EMU_PER_PT)),
                                height=Emu(int(h_pt * _EMU_PER_PT)))
    doc.save(str(dst))


def pages_to_hwpx(pages, dst):
    """페이지를 전면 이미지로 배치한 한글(HWPX) 문서. python-hwpx 7.x API."""
    from hwpx import HwpxDocument

    doc = HwpxDocument.new()
    first = True
    for path, w_pt, h_pt in _pages(pages):
        if first:
            doc.page.set_size(
                width=int(w_pt * _HWPUNIT_PER_PT),
                height=int(h_pt * _HWPUNIT_PER_PT),
                orientation="LANDSCAPE" if w_pt > h_pt else "PORTRAIT",
            )
            doc.page.set_margins(left=0, right=0, top=0, bottom=0,
                                 header=0, footer=0, gutter=0)
            first = False
        doc.add_picture(_read(path), "png",
                        width_mm=w_pt * _MM_PER_PT, height_mm=h_pt * _MM_PER_PT)
    doc.save(str(dst))
