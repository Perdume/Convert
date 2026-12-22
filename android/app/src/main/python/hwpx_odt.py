"""HWPX(한글 표준 문서) → ODT 변환.

LibreOffice 는 HWPX 를 읽지 못한다. 그래서 HWPX 안의 XML(OWPML)을 읽어 LibreOffice 가
읽는 ODT 로 옮긴 뒤 엔진에 넘긴다. 표준 라이브러리만 쓴다.

옮기는 것: 쪽 크기·여백, 글자 모양(글꼴·크기·굵게·기울임·밑줄·취소선·색·자간·장평·위/아래 첨자),
문단 모양(정렬·여백·들여/내어쓰기·줄 간격·문단 위아래 간격), 개요·문단 번호, 표(셀 병합·테두리·
배경·안 여백·세로 정렬, 표 안의 표), 그림, 글상자, 머리말·꼬리말, 각주·미주, 쪽 나눔.
옮기지 못하는 것: 도형(선·다각형), 수식(글자로만), 다단, 차트, 글맵시 등.
"""
import re
import zipfile
from xml.etree import ElementTree as ET
from xml.sax.saxutils import escape, quoteattr

HWPUNIT_PER_PT = 100.0          # 1 HWPUNIT = 1/7200 inch = 1/100 pt


def _local(tag):
    return tag.rsplit("}", 1)[-1] if isinstance(tag, str) else ""


def _kids(el, name=None):
    return [c for c in el if name is None or _local(c.tag) == name]


def _kid(el, name):
    for c in el:
        if _local(c.tag) == name:
            return c
    return None


def _find(el, name):
    for c in el.iter():
        if _local(c.tag) == name:
            return c
    return None


def _int(v, default=0):
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return default


def _s32(v):
    """위치 값은 음수가 부호 없는 32비트 수로 적혀 있기도 하다 (4294965376 = -1920)."""
    n = _int(v)
    return n - (1 << 32) if n >= (1 << 31) else n


def _pt(hwpunit):
    return "%.2fpt" % (_int(hwpunit) / HWPUNIT_PER_PT)


def _cm(hwpunit):
    return "%.3fcm" % (_int(hwpunit) / 7200.0 * 2.54)


def _color(v):
    if v and re.fullmatch(r"#[0-9A-Fa-f]{6}", v):
        return v.lower()
    if v and re.fullmatch(r"#[0-9A-Fa-f]{8}", v):      # #AARRGGBB
        return "#" + v[3:].lower()
    return None


# ----------------------------------------------------------------- 번호 매기기

_HANGUL = "가나다라마바사아자차카타파하"
_JAMO = "ㄱㄴㄷㄹㅁㅂㅅㅇㅈㅊㅋㅌㅍㅎ"
_CIRCLED = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
_CIRCLED_HANGUL = "㉮㉯㉰㉱㉲㉳㉴㉵㉶㉷㉸㉹㉺㉻"
_CIRCLED_JAMO = "㉠㉡㉢㉣㉤㉥㉦㉧㉨㉩㉪㉫㉬㉭"
_IDEOGRAPH = "一二三四五六七八九十"


def _roman(n):
    out = ""
    for v, s in ((1000, "M"), (900, "CM"), (500, "D"), (400, "CD"), (100, "C"), (90, "XC"),
                 (50, "L"), (40, "XL"), (10, "X"), (9, "IX"), (5, "V"), (4, "IV"), (1, "I")):
        while n >= v:
            out += s
            n -= v
    return out


def _letters(n, alphabet):
    return alphabet[(n - 1) % len(alphabet)] if n >= 1 else ""


def format_number(n, fmt):
    fmt = (fmt or "DIGIT").upper()
    if fmt == "CIRCLED_DIGIT":
        return _letters(n, _CIRCLED)
    if fmt == "ROMAN_CAPITAL":
        return _roman(n)
    if fmt == "ROMAN_SMALL":
        return _roman(n).lower()
    if fmt == "LATIN_CAPITAL":
        return _letters(n, "ABCDEFGHIJKLMNOPQRSTUVWXYZ")
    if fmt == "LATIN_SMALL":
        return _letters(n, "abcdefghijklmnopqrstuvwxyz")
    if fmt == "CIRCLED_LATIN_CAPITAL":
        return chr(0x24B6 + (n - 1) % 26)
    if fmt == "CIRCLED_LATIN_SMALL":
        return chr(0x24D0 + (n - 1) % 26)
    if fmt == "HANGUL_SYLLABLE":
        return _letters(n, _HANGUL)
    if fmt == "CIRCLED_HANGUL_SYLLABLE":
        return _letters(n, _CIRCLED_HANGUL)
    if fmt == "HANGUL_JAMO":
        return _letters(n, _JAMO)
    if fmt == "CIRCLED_HANGUL_JAMO":
        return _letters(n, _CIRCLED_JAMO)
    if fmt in ("IDEOGRAPH", "CIRCLED_IDEOGRAPH"):
        return _letters(n, _IDEOGRAPH)
    return str(n)


# ----------------------------------------------------------------- 머리말(header.xml)

class Header:
    def __init__(self, root):
        self.fonts = {}          # HANGUL 글꼴 id → 이름
        self.char = {}
        self.para = {}
        self.border = {}
        self.numbering = {}      # id → {level: (형식 문자열, numFormat, 시작값)}
        self.bullet = {}
        if root is None:
            return
        for ff in root.iter():
            if _local(ff.tag) == "fontface" and ff.get("lang", "HANGUL") == "HANGUL":
                for f in _kids(ff, "font"):
                    self.fonts[f.get("id")] = f.get("face") or ""
        for el in root.iter():
            name = _local(el.tag)
            if name == "charPr":
                self.char[el.get("id")] = el
            elif name == "paraPr":
                self.para[el.get("id")] = el
            elif name == "borderFill":
                self.border[el.get("id")] = el
            elif name == "numbering":
                levels = {}
                for ph in _kids(el, "paraHead"):
                    levels[_int(ph.get("level"), 1)] = ((ph.text or ""), ph.get("numFormat"), _int(ph.get("start"), 1))
                self.numbering[el.get("id")] = levels
            elif name == "bullet":
                self.bullet[el.get("id")] = el.get("char") or "•"


def _para_margin(pp):
    """paraPr 의 여백·줄 간격. hp:switch 가 있으면 옛 단위(HWPUNIT) 쪽인 hp:default 를 쓴다."""
    scope = pp
    sw = _kid(pp, "switch")
    if sw is not None:
        scope = _kid(sw, "default") or _kid(sw, "case") or pp
    margin = _kid(scope, "margin")
    spacing = _kid(scope, "lineSpacing")
    vals = {}
    if margin is not None:
        for k in ("intent", "left", "right", "prev", "next"):
            el = _kid(margin, k)
            # 옛 단위에서는 문단 여백이 실제 값의 2배로 저장된다 (HWP 5.0 과 같음)
            vals[k] = _int(el.get("value")) / 2.0 if el is not None else 0.0
    return vals, spacing


# ----------------------------------------------------------------- 변환기

class Converter:
    def __init__(self, zf):
        self.zf = zf
        names = set(zf.namelist())
        self.names = names
        self.hdr = Header(self._xml("Contents/header.xml"))
        self.bin = self._manifest()
        self.auto = []            # 자동 스타일 XML 조각
        self.style_keys = {}      # (종류, 내용) → 스타일 이름
        self.pictures = {}        # ODT 안 경로 → 원본 경로
        self.masters = []         # (이름, 쪽 설정 XML, 머리말 XML, 꼬리말 XML)
        self.counters = {}
        self.outline_id = None
        self.frame_n = 0
        self.in_note = False

    def _xml(self, name):
        if name not in self.names:
            return None
        return ET.fromstring(self.zf.read(name))

    def _manifest(self):
        out = {}
        root = self._xml("Contents/content.hpf")
        if root is not None:
            for it in root.iter():
                if _local(it.tag) == "item" and it.get("href", "").startswith("BinData/"):
                    out[it.get("id")] = it.get("href")
        for n in self.names:                      # manifest 에 없을 때를 대비
            if n.startswith("BinData/"):
                out.setdefault(n.split("/", 1)[1].rsplit(".", 1)[0], n)
        return out

    def sections(self):
        root = self._xml("Contents/content.hpf")
        order = []
        if root is not None:
            items = {it.get("id"): it.get("href") for it in root.iter() if _local(it.tag) == "item"}
            for ref in root.iter():
                if _local(ref.tag) == "itemref":
                    href = items.get(ref.get("idref"), "")
                    if re.search(r"section\d+\.xml$", href):
                        order.append(href)
        if not order:
            order = sorted((n for n in self.names if re.fullmatch(r"Contents/section\d+\.xml", n)),
                           key=lambda n: _int(re.search(r"\d+", n.rsplit("/", 1)[1]).group()))
        return [n for n in order if n in self.names]

    # ---- 스타일

    def _style(self, family, props, parent_extra=""):
        key = (family, props, parent_extra)
        name = self.style_keys.get(key)
        if name is None:
            prefix = {"paragraph": "P", "text": "T", "table": "Tb", "table-column": "Tc",
                      "table-row": "Tr", "table-cell": "Ce", "graphic": "G"}[family]
            name = "%s%d" % (prefix, len(self.style_keys) + 1)
            self.style_keys[key] = name
            self.auto.append('<style:style style:name="%s" style:family="%s"%s>%s</style:style>'
                             % (name, family, parent_extra, props))
        return name

    def char_props(self, cid):
        cp = self.hdr.char.get(cid)
        if cp is None:
            return "", 10.0
        size = _int(cp.get("height"), 1000) / 100.0
        a = []
        ref = _kid(cp, "fontRef")
        face = self.hdr.fonts.get(ref.get("hangul")) if ref is not None else None
        if face:
            q = quoteattr(face)
            a.append("style:font-name=%s style:font-name-asian=%s style:font-name-complex=%s" % (q, q, q))
            self.used_fonts.add(face)
        rel = _kid(cp, "relSz")
        if rel is not None and _int(rel.get("hangul"), 100) not in (0, 100):
            size = size * _int(rel.get("hangul"), 100) / 100.0
        sup = _kid(cp, "supscript") is not None
        sub = _kid(cp, "subscript") is not None
        a.append('fo:font-size="%.1fpt" style:font-size-asian="%.1fpt" style:font-size-complex="%.1fpt"' % (size, size, size))
        col = _color(cp.get("textColor"))
        if col and col != "#000000":
            a.append('fo:color="%s"' % col)
        shade = _color(cp.get("shadeColor"))
        if shade:
            a.append('fo:background-color="%s"' % shade)
        if _kid(cp, "bold") is not None:
            a.append('fo:font-weight="bold" style:font-weight-asian="bold" style:font-weight-complex="bold"')
        if _kid(cp, "italic") is not None:
            a.append('fo:font-style="italic" style:font-style-asian="italic" style:font-style-complex="italic"')
        ul = _kid(cp, "underline")
        if ul is not None and ul.get("type", "NONE") not in ("NONE", ""):
            a.append('style:text-underline-style="solid" style:text-underline-width="auto" style:text-underline-color="%s"'
                     % (_color(ul.get("color")) or "font-color"))
        so = _kid(cp, "strikeout")
        if so is not None and so.get("shape", "NONE") not in ("NONE", ""):
            a.append('style:text-line-through-style="solid"')
        if sup:
            a.append('style:text-position="super 58%"')
        elif sub:
            a.append('style:text-position="sub 58%"')
        sp = _kid(cp, "spacing")
        if sp is not None and _int(sp.get("hangul")) != 0:
            a.append('fo:letter-spacing="%.2fpt"' % (size * _int(sp.get("hangul")) / 100.0))
        ratio = _kid(cp, "ratio")
        if ratio is not None and _int(ratio.get("hangul"), 100) not in (0, 100):
            a.append('style:text-scale="%d%%"' % _int(ratio.get("hangul"), 100))
        return "<style:text-properties %s/>" % " ".join(a), size

    def text_style(self, cid):
        props, _ = self.char_props(cid)
        return self._style("text", props) if props else None

    def para_style(self, pid, first_cid, max_size, has_inline_object, page_break, master):
        pp = self.hdr.para.get(pid)
        a = []
        if pp is not None:
            al = _kid(pp, "align")
            h = (al.get("horizontal") if al is not None else "JUSTIFY") or "JUSTIFY"
            a.append('fo:text-align="%s"' % {"LEFT": "start", "RIGHT": "end", "CENTER": "center"}.get(h, "justify"))
            m, spacing = _para_margin(pp)
            left, indent = m.get("left", 0.0), m.get("intent", 0.0)
            if indent < 0:                       # 내어쓰기: 둘째 줄부터 들어감
                left += -indent
            a.append('fo:margin-left="%s" fo:margin-right="%s" fo:text-indent="%s"' % (_pt(left), _pt(m.get("right", 0.0)), _pt(indent)))
            a.append('fo:margin-top="%s" fo:margin-bottom="%s"' % (_pt(m.get("prev", 0.0)), _pt(m.get("next", 0.0))))
            if spacing is not None:
                typ, val = spacing.get("type", "PERCENT"), _int(spacing.get("value"), 160)
                if typ == "PERCENT":
                    # 한글의 줄 간격 %는 글자 크기 기준이다 (LibreOffice 의 %는 글꼴 줄 높이 기준이라 더 벌어진다)
                    h_pt = max_size * val / 100.0
                    a.append(('style:line-height-at-least="%.2fpt"' if has_inline_object else 'fo:line-height="%.2fpt"') % h_pt)
                elif typ == "FIXED":
                    a.append('fo:line-height="%s"' % _pt(val / 2.0))
                elif typ in ("BETWEEN_LINES", "AT_LEAST"):
                    a.append('style:line-height-at-least="%.2fpt"' % (max_size + val / 2.0 / HWPUNIT_PER_PT))
            br = _kid(pp, "breakSetting")
            if br is not None:
                if br.get("pageBreakBefore") == "1":
                    page_break = True
                if br.get("keepWithNext") == "1":
                    a.append('fo:keep-with-next="always"')
        if page_break and not master:
            a.append('fo:break-before="page"')
        cprops, _ = self.char_props(first_cid)
        extra = ' style:master-page-name="%s"' % master if master else ""
        return self._style("paragraph", "<style:paragraph-properties %s/>%s" % (" ".join(a), cprops), extra)

    # ---- 번호

    def number_prefix(self, pid):
        pp = self.hdr.para.get(pid)
        if pp is None:
            return ""
        hd = _kid(pp, "heading")
        if hd is None:
            return ""
        typ, level = hd.get("type", "NONE"), _int(hd.get("level"))
        if typ == "BULLET":
            return self.hdr.bullet.get(hd.get("idRef"), "•") + " "
        if typ not in ("OUTLINE", "NUMBER"):
            return ""
        nid = self.outline_id if typ == "OUTLINE" else hd.get("idRef")
        levels = self.hdr.numbering.get(nid)
        if not levels:
            return ""
        lv = level + 1
        counters = self.counters.setdefault(nid, {})
        counters[lv] = counters.get(lv, levels.get(lv, ("", None, 1))[2] - 1) + 1
        for deeper in [k for k in counters if k > lv]:
            del counters[deeper]
        pattern = levels.get(lv, ("", None, 1))[0]

        def sub(m):
            n = _int(m.group(1))
            return format_number(counters.get(n, levels.get(n, ("", None, 1))[2]), levels.get(n, ("", None, 1))[1])
        text = re.sub(r"\^(\d+)", sub, pattern)
        return text + " " if text else ""

    # ---- 본문

    def text_of(self, t):
        """hp:t 안의 글자와 특수 문자."""
        out = [self._chars(t.text)]
        for c in t:
            name = _local(c.tag)
            if name == "tab":
                out.append("<text:tab/>")
            elif name == "lineBreak":
                out.append("<text:line-break/>")
            elif name == "fwSpace":
                out.append("\u3000")
            elif name == "nbSpace":
                out.append("\u00a0")
            elif name == "hyphen":
                out.append("-")
            out.append(self._chars(c.tail))
        return "".join(out)

    @staticmethod
    def _chars(s):
        if not s:
            return ""
        s = escape(s)
        return re.sub(r" {2,}", lambda m: ' <text:s text:c="%d"/>' % (len(m.group()) - 1), s)

    def picture(self, pic):
        img = _find(pic, "img")
        href = self.bin.get(img.get("binaryItemIDRef")) if img is not None else None
        if not href or href not in self.names:
            return ""
        target = "Pictures/" + href.split("/", 1)[1]
        self.pictures[target] = href
        return self.frame(pic, '<draw:image xlink:href="%s" xlink:type="simple" xlink:show="embed" xlink:actuate="onLoad"/>' % target)

    def frame(self, obj, inner, min_height=False):
        sz = _kid(obj, "sz")
        if sz is None:
            sz = _kid(obj, "curSz")
        w, h = (_int(sz.get("width")), _int(sz.get("height"))) if sz is not None else (0, 0)
        if w <= 0 or h <= 0:
            return ""
        pos = _kid(obj, "pos")
        as_char = pos is None or pos.get("treatAsChar", "1") == "1"
        self.frame_n += 1
        g = ['style:vertical-pos="%s" style:vertical-rel="%s"' % (("top", "baseline") if as_char else ("from-top", "paragraph")),
             'fo:border="none" fo:padding="0cm" fo:margin-left="0cm" fo:margin-right="0cm" fo:margin-top="0cm" fo:margin-bottom="0cm"']
        attrs = ['draw:name="obj%d"' % self.frame_n, 'svg:width="%s"' % _cm(w)]
        attrs.append(('fo:min-height="%s"' if min_height else 'svg:height="%s"') % _cm(h))
        if as_char:
            attrs.append('text:anchor-type="as-char"')
        else:
            wrap = (obj.get("textWrap") or "TOP_AND_BOTTOM").upper()
            g.append('style:wrap="%s"' % {"SQUARE": "parallel", "TIGHT": "parallel", "THROUGH": "parallel",
                                          "BEHIND_TEXT": "run-through", "IN_FRONT_OF_TEXT": "run-through"}.get(wrap, "none"))
            if wrap == "BEHIND_TEXT":
                g.append('style:run-through="background"')
            horz = (pos.get("horzAlign") or "LEFT").upper()
            if horz in ("CENTER", "RIGHT") and _s32(pos.get("horzOffset")) == 0:
                g.append('style:horizontal-pos="%s" style:horizontal-rel="paragraph"' % horz.lower())
            else:
                g.append('style:horizontal-pos="from-left" style:horizontal-rel="%s"'
                         % ("page" if (pos.get("horzRelTo") or "").upper() in ("PAPER", "PAGE") else "paragraph"))
                attrs.append('svg:x="%s"' % _cm(_s32(pos.get("horzOffset"))))
            attrs.append('svg:y="%s"' % _cm(_s32(pos.get("vertOffset"))))
            attrs.append('text:anchor-type="paragraph"')
        style = self._style("graphic", "<style:graphic-properties %s/>" % " ".join(g), ' style:parent-style-name="Graphics"')
        return '<draw:frame draw:style-name="%s" %s>%s</draw:frame>' % (style, " ".join(attrs), inner)

    def paragraph(self, p, master=None):
        """hp:p 하나 → ODT 블록들(표는 문단 밖으로 뺀다)."""
        runs = _kids(p, "run")
        first_cid = runs[0].get("charPrIDRef") if runs else "0"
        max_size, has_obj = 0.0, False
        for r in runs:
            if _kid(r, "t") is not None or len(runs) == 1:
                max_size = max(max_size, self.char_props(r.get("charPrIDRef"))[1])
        if max_size == 0.0:
            max_size = self.char_props(first_cid)[1]

        before, after, spans = [], [], []
        prefix = self.number_prefix(p.get("paraPrIDRef"))
        if prefix:
            spans.append(escape(prefix))
        for r in runs:
            ts = self.text_style(r.get("charPrIDRef"))

            def wrap(x, ts=ts):
                return '<text:span text:style-name="%s">%s</text:span>' % (ts, x) if ts and x else x
            for c in r:
                name = _local(c.tag)
                if name == "t":
                    spans.append(wrap(self.text_of(c)))
                elif name == "tbl":
                    (after if any(spans) else before).append(self.table(c))
                elif name == "pic":
                    x = self.picture(c)
                    has_obj = has_obj or bool(x)
                    spans.append(x)
                elif name in ("rect", "ellipse", "container", "polygon", "arc", "curve", "connectLine", "line"):
                    x = self.shape(c)
                    has_obj = has_obj or bool(x)
                    spans.append(x)
                elif name == "equation":
                    script = _kid(c, "script")
                    spans.append(wrap(escape((script.text or "") if script is not None else "")))
                elif name == "ctrl":
                    spans.append(self.ctrl(c, wrap))
        style = self.para_style(p.get("paraPrIDRef"), first_cid, max_size, has_obj, p.get("pageBreak") == "1", master)
        body = "".join(spans)
        out = list(before)
        # 표만 들어 있는 문단은 빈 줄을 만들지 않는다 (표 앞뒤 간격이 두 배가 되지 않게)
        if body or not (before or after):
            out.append('<text:p text:style-name="%s">%s</text:p>' % (style, body))
        out.extend(after)
        if master and not (body or not (before or after)):
            # 구역이 표로 시작한다: 쪽 설정을 그 표의 스타일에 건다
            out[0] = self._with_master(out[0], master)
        return out

    def _with_master(self, table_xml, master):
        m = re.match(r'<table:table table:style-name="([^"]+)"', table_xml)
        if not m:
            return table_xml
        for (family, props, extra), name in self.style_keys.items():
            if name == m.group(1):
                new = self._style(family, props, extra + ' style:master-page-name="%s"' % master)
                return table_xml.replace(m.group(0), '<table:table table:style-name="%s"' % new, 1)
        return table_xml

    def ctrl(self, ctrl, wrap):
        out = []
        for c in ctrl:
            name = _local(c.tag)
            if name in ("footNote", "endNote") and not self.in_note:
                self.in_note = True
                body = "".join(self.blocks(_kid(c, "subList")))
                self.in_note = False
                self.note_n = getattr(self, "note_n", 0) + 1
                out.append('<text:note text:id="ftn%d" text:note-class="%s"><text:note-citation/>'
                           '<text:note-body>%s</text:note-body></text:note>'
                           % (self.note_n, "footnote" if name == "footNote" else "endnote", body))
            elif name in ("header", "footer"):
                sub = _kid(c, "subList")
                if sub is not None:
                    self.pending_hf[name] = "".join(self.blocks(sub))
            elif name == "pageNum":
                self.pending_hf.setdefault("pageNum", (c.get("pos") or "BOTTOM_CENTER").upper())
            elif name == "autoNum" and c.get("numType") == "PAGE":
                out.append("<text:page-number text:select-page=\"current\"/>")
        return "".join(out)

    def shape(self, obj):
        """글상자(도형 안의 글)는 틀로 옮기고, 묶음 안의 그림은 꺼낸다."""
        name = _local(obj.tag)
        if name == "container":
            return "".join(self.picture(c) if _local(c.tag) == "pic" else self.shape(c)
                           for c in obj if _local(c.tag) in ("pic", "rect", "ellipse", "container"))
        text = _kid(obj, "drawText")
        if text is None:
            return ""
        sub = _kid(text, "subList")
        body = "".join(self.blocks(sub)) if sub is not None else ""
        return self.frame(obj, "<draw:text-box>%s</draw:text-box>" % body, min_height=True)

    def blocks(self, container, master=None):
        out = []
        if container is None:
            return out
        for p in _kids(container, "p"):
            out.extend(self.paragraph(p, master))
            master = None
        return out

    # ---- 표

    def border_props(self, bid):
        bf = self.hdr.border.get(bid)
        a = []
        if bf is None:
            return a
        for side in ("left", "right", "top", "bottom"):
            b = _kid(bf, side + "Border")
            typ = (b.get("type") if b is not None else "NONE") or "NONE"
            if typ == "NONE":
                a.append('fo:border-%s="none"' % side)
                continue
            width = max(0.05, float(re.sub(r"[^0-9.]", "", b.get("width") or "0.12") or 0.12))
            line = "double" if "DOUBLE" in typ or "TRIPLE" in typ else \
                   "dashed" if "DASH" in typ else "dotted" if "DOT" in typ else "solid"
            a.append('fo:border-%s="%.2fmm %s %s"' % (side, width, line, _color(b.get("color")) or "#000000"))
        brush = _find(bf, "winBrush")
        bg = _color(brush.get("faceColor")) if brush is not None else None
        if bg:
            a.append('fo:background-color="%s"' % bg)
        return a

    def table(self, tbl):
        rows, cols = _int(tbl.get("rowCnt")), _int(tbl.get("colCnt"))
        cells = {}
        for tr in _kids(tbl, "tr"):
            for tc in _kids(tr, "tc"):
                addr, span = _kid(tc, "cellAddr"), _kid(tc, "cellSpan")
                if addr is None:
                    continue
                r, c = _int(addr.get("rowAddr")), _int(addr.get("colAddr"))
                cells[(r, c)] = (tc, _int(span.get("rowSpan"), 1) if span is not None else 1,
                                 _int(span.get("colSpan"), 1) if span is not None else 1)
                rows, cols = max(rows, r + 1), max(cols, c + 1)
        if not cells:
            return ""
        # 열 너비·행 높이: 병합되지 않은 셀에서 얻고, 없으면 병합 셀을 고르게 나눈다
        col_w, row_h = [0] * cols, [0] * rows
        for (r, c), (tc, rs, cs) in cells.items():
            sz = _kid(tc, "cellSz")
            if sz is None:
                continue
            if cs == 1:
                col_w[c] = max(col_w[c], _int(sz.get("width")))
            if rs == 1:
                row_h[r] = max(row_h[r], _int(sz.get("height")))
        for (r, c), (tc, rs, cs) in sorted(cells.items(), key=lambda kv: kv[1][2]):
            sz = _kid(tc, "cellSz")
            if sz is None or cs == 1:
                continue
            missing = [i for i in range(c, min(c + cs, cols)) if col_w[i] == 0]
            if missing:
                rest = _int(sz.get("width")) - sum(col_w[c:c + cs])
                for i in missing:
                    col_w[i] = max(rest // len(missing), 100)
        tsz = _kid(tbl, "sz")
        total = sum(col_w) or (_int(tsz.get("width")) if tsz is not None else 0)
        col_w = [w or max(total // max(cols, 1), 100) for w in col_w]
        total = sum(col_w)

        in_margin = _kid(tbl, "inMargin")
        out_margin = _kid(tbl, "outMargin")
        tprops = ['style:width="%s"' % _cm(total), 'table:align="left"', 'table:border-model="collapsing"']
        if out_margin is not None:
            tprops.append('fo:margin-top="%s" fo:margin-bottom="%s"' % (_cm(out_margin.get("top")), _cm(out_margin.get("bottom"))))
        tstyle = self._style("table", "<style:table-properties %s/>" % " ".join(tprops))
        x = ['<table:table table:style-name="%s">' % tstyle]
        for w in col_w:
            cs_name = self._style("table-column", '<style:table-column-properties style:column-width="%s"/>' % _cm(w))
            x.append('<table:table-column table:style-name="%s"/>' % cs_name)
        # 한글의 셀 높이는 '최소 높이'다. 그런데 LibreOffice 는 행이 쪽을 넘어가면 넘어간 쪽에서도
        # 최소 높이를 다시 적용해 큰 빈칸이 생긴다. 내용만으로 이미 그만큼 높은 큰 행은 최소 높이를 주지 않는다.
        for (r, c), (tc, rs, cs) in cells.items():
            if rs == 1 and row_h[r] > 8000:
                width = sum(col_w[c:c + cs]) - 300
                if self.estimate_height(_kid(tc, "subList"), width) >= 0.6 * row_h[r]:
                    row_h[r] = 0
        covered = set()
        for r in range(rows):
            rstyle = self._style("table-row", '<style:table-row-properties style:min-row-height="%s" fo:keep-together="auto"/>' % _cm(row_h[r])) \
                if row_h[r] else None
            x.append("<table:table-row%s>" % (' table:style-name="%s"' % rstyle if rstyle else ""))
            for c in range(cols):
                if (r, c) in covered:
                    x.append("<table:covered-table-cell/>")
                    continue
                cell = cells.get((r, c))
                if cell is None:
                    x.append("<table:table-cell><text:p/></table:table-cell>")
                    continue
                tc, rs, cs = cell
                for rr in range(r, r + rs):
                    for cc in range(c, c + cs):
                        if (rr, cc) != (r, c):
                            covered.add((rr, cc))
                props = self.border_props(tc.get("borderFillIDRef"))
                margin = _kid(tc, "cellMargin") if tc.get("hasMargin") == "1" else in_margin
                if margin is None:
                    margin = _kid(tc, "cellMargin")
                if margin is not None:
                    props.append('fo:padding-left="%s" fo:padding-right="%s" fo:padding-top="%s" fo:padding-bottom="%s"'
                                 % tuple(_cm(margin.get(k)) for k in ("left", "right", "top", "bottom")))
                sub = _kid(tc, "subList")
                va = (sub.get("vertAlign") if sub is not None else "TOP") or "TOP"
                props.append('style:vertical-align="%s"' % {"CENTER": "middle", "BOTTOM": "bottom"}.get(va.upper(), "top"))
                cstyle = self._style("table-cell", "<style:table-cell-properties %s/>" % " ".join(props))
                span = ""
                if cs > 1:
                    span += ' table:number-columns-spanned="%d"' % cs
                if rs > 1:
                    span += ' table:number-rows-spanned="%d"' % rs
                body = "".join(self.blocks(sub)) or "<text:p/>"
                x.append('<table:table-cell table:style-name="%s"%s>%s</table:table-cell>' % (cstyle, span, body))
            x.append("</table:table-row>")
        x.append("</table:table>")
        return "".join(x)

    def estimate_height(self, sub, width):
        """셀 안 글의 대략적인 높이(HWPUNIT). 글자 수와 글자 크기로 줄 수를 어림한다."""
        if sub is None or width <= 0:
            return 0
        total = 0.0
        for p in _kids(sub, "p"):
            size, units, inner = 10.0, 0.0, 0.0
            for r in _kids(p, "run"):
                size = max(size if units else 0.0, self.char_props(r.get("charPrIDRef"))[1])
                for c in r:
                    name = _local(c.tag)
                    if name == "t":
                        text = "".join(c.itertext())
                        units += sum(0.5 if ord(ch) < 0x2E80 else 1.0 for ch in text)
                    elif name == "tbl":
                        sz = _kid(c, "sz")
                        inner += _int(sz.get("height")) if sz is not None else 0
            pp = self.hdr.para.get(p.get("paraPrIDRef"))
            percent, extra = 160, 0.0
            if pp is not None:
                m, spacing = _para_margin(pp)
                extra = m.get("prev", 0.0) + m.get("next", 0.0)
                if spacing is not None and spacing.get("type", "PERCENT") == "PERCENT":
                    percent = _int(spacing.get("value"), 160)
            lines = max(1, -(-int(units * size * 100) // int(width)))
            total += lines * size * percent + extra + inner
        return total

    # ---- 구역·쪽

    def master_for(self, sec_pr, index):
        page = _find(sec_pr, "pagePr") if sec_pr is not None else None
        w, h = (59528, 84186)
        margin = None
        if page is not None:
            w, h = _int(page.get("width"), w), _int(page.get("height"), h)
            if (page.get("landscape") or "").upper() in ("NARROWLY", "LANDSCAPE") and w < h:
                w, h = h, w                     # 가로 방향: 종이를 돌린다
            margin = _kid(page, "margin")
        m = {k: _int(margin.get(k)) if margin is not None else d
             for k, d in (("left", 8504), ("right", 8504), ("top", 5668), ("bottom", 4252), ("header", 4252), ("footer", 4252))}
        name = "MP%d" % index
        hf = self.pending_hf
        header, footer = hf.get("header", ""), hf.get("footer", "")
        num = hf.get("pageNum")
        if num and "NONE" not in num:
            para = '<text:p text:style-name="%s"><text:page-number text:select-page="current"/></text:p>' % self._style(
                "paragraph", '<style:paragraph-properties fo:text-align="%s"/>'
                % ("start" if "LEFT" in num else "end" if "RIGHT" in num else "center"))
            if "TOP" in num:
                header += para
            else:
                footer += para
        # 한글: 위 여백 + 머리말 영역 뒤에 본문. ODF: 쪽 여백 안에 머리말이 들어간다.
        layout = ('<style:page-layout style:name="PL%d"><style:page-layout-properties fo:page-width="%s" fo:page-height="%s" '
                  'style:print-orientation="%s" fo:margin-left="%s" fo:margin-right="%s" fo:margin-top="%s" fo:margin-bottom="%s"/>'
                  '<style:header-style><style:header-footer-properties fo:min-height="%s" fo:margin-bottom="0cm"/></style:header-style>'
                  '<style:footer-style><style:header-footer-properties fo:min-height="%s" fo:margin-top="0cm"/></style:footer-style>'
                  '</style:page-layout>'
                  % (index, _cm(w), _cm(h), "landscape" if w > h else "portrait", _cm(m["left"]), _cm(m["right"]),
                     _cm(m["top"]), _cm(m["bottom"]), _cm(m["header"]), _cm(m["footer"])))
        # 머리말·꼬리말이 없어도 그 높이만큼 자리를 둔다 (한글과 본문 시작 위치를 맞춘다)
        master = ('<style:master-page style:name="%s" style:page-layout-name="PL%d">'
                  '<style:header>%s</style:header><style:footer>%s</style:footer></style:master-page>'
                  % (name, index, header or "<text:p/>", footer or "<text:p/>"))
        self.masters.append((layout, master))
        return name

    def convert(self):
        self.used_fonts = set()
        self.marker_map = {}      # 임시 표식 → 쪽 설정 이름 (자동 스타일 안에도 들어 있어서 끝에 한꺼번에 바꾼다)
        body = []
        for i, name in enumerate(self.sections()):
            root = self._xml(name)
            sec_pr = _find(root, "secPr")
            if sec_pr is not None:
                self.outline_id = sec_pr.get("outlineShapeIDRef") or self.outline_id
            self.pending_hf = {}
            # 머리말·꼬리말은 본문 문단 안의 조판 부호로 들어 있어서, 본문을 먼저 만든 뒤 쪽 설정을 만든다
            marker = "@@MASTER%d@@" % i
            blocks = self.blocks(root, master=marker)
            self.marker_map[marker] = self.master_for(sec_pr, i)
            body.append("".join(blocks))
        content = "".join(body)
        if content.endswith("</table:table>"):
            # 문서가 표로 끝나면 LibreOffice 가 보통 크기의 빈 문단을 덧붙여 빈 쪽이 생길 수 있다.
            # 높이가 거의 없는 문단을 직접 넣어 막는다.
            content += '<text:p text:style-name="%s"/>' % self._style(
                "paragraph", '<style:paragraph-properties fo:line-height="1pt" fo:margin-top="0cm" fo:margin-bottom="0cm"/>'
                             '<style:text-properties fo:font-size="1pt" style:font-size-asian="1pt" style:font-size-complex="1pt"/>')
        return content


_NS = ('xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" '
       'xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" '
       'xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" '
       'xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" '
       'xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" '
       'xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" '
       'xmlns:xlink="http://www.w3.org/1999/xlink" '
       'xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" '
       'office:version="1.3"')

_MEDIA = {"png": "image/png", "jpg": "image/jpeg", "jpeg": "image/jpeg", "gif": "image/gif",
          "bmp": "image/bmp", "tif": "image/tiff", "tiff": "image/tiff", "wmf": "image/x-wmf",
          "emf": "image/x-emf", "svg": "image/svg+xml"}


def hwpx_to_odt(src, dst):
    with zipfile.ZipFile(str(src)) as zf:
        if not any(re.fullmatch(r"Contents/section\d+\.xml", n) for n in zf.namelist()):
            raise ValueError("HWPX 문서가 아닙니다 (Contents/section*.xml 없음)")
        conv = Converter(zf)
        body = conv.convert()
        fonts = "".join('<style:font-face style:name=%s svg:font-family=%s/>' % (quoteattr(f), quoteattr("'%s'" % f))
                        for f in sorted(conv.used_fonts))
        content = ('<?xml version="1.0" encoding="UTF-8"?><office:document-content %s>'
                   '<office:font-face-decls>%s</office:font-face-decls>'
                   '<office:automatic-styles>%s</office:automatic-styles>'
                   '<office:body><office:text>%s</office:text></office:body></office:document-content>'
                   % (_NS, fonts, "".join(conv.auto), body))
        # 머리말·꼬리말에서 쓰는 자동 스타일은 styles.xml 에도 있어야 한다
        styles = ('<?xml version="1.0" encoding="UTF-8"?><office:document-styles %s>'
                  '<office:font-face-decls>%s</office:font-face-decls>'
                  '<office:styles>'
                  '<style:default-style style:family="paragraph"><style:paragraph-properties fo:orphans="0" fo:widows="0" '
                  'style:punctuation-wrap="hanging" style:line-break="strict"/>'
                  '<style:text-properties fo:font-size="10pt" style:font-size-asian="10pt" fo:language="ko" fo:country="KR" '
                  'style:language-asian="ko" style:country-asian="KR"/></style:default-style>'
                  '<style:style style:name="Standard" style:family="paragraph"/>'
                  '<style:style style:name="Graphics" style:family="graphic"/>'
                  '</office:styles>'
                  '<office:automatic-styles>%s%s</office:automatic-styles>'
                  '<office:master-styles>%s</office:master-styles></office:document-styles>'
                  % (_NS, fonts, "".join(conv.auto), "".join(l for l, _ in conv.masters), "".join(m for _, m in conv.masters)))
        for marker, master in conv.marker_map.items():
            content = content.replace(marker, master)
            styles = styles.replace(marker, master)
        manifest = ['<?xml version="1.0" encoding="UTF-8"?><manifest:manifest '
                    'xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">'
                    '<manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/>'
                    '<manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>'
                    '<manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/>']
        for target in sorted(conv.pictures):
            manifest.append('<manifest:file-entry manifest:full-path=%s manifest:media-type="%s"/>'
                            % (quoteattr(target), _MEDIA.get(target.rsplit(".", 1)[-1].lower(), "application/octet-stream")))
        manifest.append("</manifest:manifest>")
        with zipfile.ZipFile(str(dst), "w", zipfile.ZIP_DEFLATED) as out:
            out.writestr(zipfile.ZipInfo("mimetype"), "application/vnd.oasis.opendocument.text", zipfile.ZIP_STORED)
            out.writestr("content.xml", content)
            out.writestr("styles.xml", styles)
            out.writestr("META-INF/manifest.xml", "".join(manifest))
            for target, href in sorted(conv.pictures.items()):
                out.writestr(target, zf.read(href))
