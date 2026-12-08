#!/usr/bin/env python3
"""LibreOffice 소스에 Convert 엔진용 변형을 적용한다.

사용법: python3 lo_mods.py <LibreOffice 소스 경로> [--shrink-icu]

패치 파일(diff) 대신 문자열 치환을 쓰는 이유: LibreOffice는 줄 번호가 자주
바뀌므로 diff가 쉽게 깨진다. 여기서는 바꿀 부분을 찾지 못하면 즉시 멈춰서
조용히 잘못 빌드되는 일을 막는다. 여러 번 실행해도 결과는 같다.

변형 내용
 1. native-code.py: 변환에 필요한 부품만 묶는 그룹(convert_*) 추가
    - Calc·Math 내보내기, writerperfect(Visio·MS Works·MWAW·EPUB) 필터 제외
 2. android/source/Makefile: 뷰어 앱(gradle) 대신 엔진 .so만 링크,
    부품 그룹을 convert_* 로 교체
 3. (--shrink-icu) ICU 데이터(.dat)에서 한국어·영어 외 지역 자료 제거 (약 33MB → 14MB)
"""
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
MARK = "# [convert-engine]"


def die(msg: str) -> None:
    print(f"lo_mods: {msg}", file=sys.stderr)
    sys.exit(1)


def edit(path: Path, fn) -> None:
    text = path.read_text(encoding="utf-8")
    new = fn(text)
    if new != text:
        path.write_text(new, encoding="utf-8")
        print(f"lo_mods: 수정함 {path}")
    else:
        print(f"lo_mods: 이미 적용됨 {path}")


# ---------------------------------------------------------------- 1. native-code.py

# 변환 엔진에 넣지 않을 구현체 (이름 일부 일치)
EXCLUDE_PATTERNS = [
    "Calc_",                      # Calc ODF 내보내기 → sc 전체를 끌어옴
    "Math_XML", "math_FormatDetector",  # 수식 문서 단독 저장/감지 (문서 안 수식 표시는 core에 남음)
    "VisioImportFilter",          # libvisio
    "MSWorksImportFilter",        # libwps
    "MWAWImportFilter",           # libmwaw
    "EPUBExportFilter",           # libepubgen
]

NATIVE_CODE_ADDITION = f'''
{MARK} 변환 엔진 전용 그룹: 기존 그룹에서 필요 없는 구현체를 뺀 것
def _convert_filter(items):
    bad = {EXCLUDE_PATTERNS!r}
    def name(it):
        return it[0] if isinstance(it, tuple) else it
    return [it for it in items if not any(b in name(it) for b in bad)]

convert_writer_constructor_list = _convert_filter(writer_constructor_list)
convert_draw_constructor_list = _convert_filter(draw_constructor_list)
convert_edit_constructor_list = _convert_filter(edit_constructor_list)
'''


def mod_native_code(text: str) -> str:
    if MARK in text:
        return text
    anchor = "factory_map = {"
    if anchor not in text:
        die("native-code.py에서 factory_map을 찾지 못했습니다.")
    text = text.replace(anchor, NATIVE_CODE_ADDITION + "\n" + anchor, 1)

    def add_entries(t: str, mapname: str, kind: str) -> str:
        m = re.search(rf"{mapname} = \{{\n", t)
        if not m:
            die(f"native-code.py에서 {mapname}을 찾지 못했습니다.")
        entries = (
            f"    'convert_writer' : {'writer_factory_list' if kind == 'factory' else 'convert_writer_constructor_list'},\n"
            f"    'convert_draw' : {'draw_factory_list' if kind == 'factory' else 'convert_draw_constructor_list'},\n"
            f"    'convert_edit' : {'edit_factory_list' if kind == 'factory' else 'convert_edit_constructor_list'},\n"
        )
        return t[: m.end()] + entries + t[m.end():]

    text = add_entries(text, "factory_map", "factory")
    text = add_entries(text, "constructor_map", "constructor")
    return text


# ------------------------------------------------------- 2. android/source/Makefile

def mod_android_makefile(text: str) -> str:
    old_groups = "-g core -g writer -g calc -g draw -g edit"
    new_groups = "-g core -g convert_writer -g convert_draw -g convert_edit"
    if new_groups not in text:
        if old_groups not in text:
            die("android/source/Makefile에서 부품 그룹 줄을 찾지 못했습니다.")
        text = text.replace(old_groups, new_groups)
    # 뷰어 APK(gradle) 빌드 대신 엔진 .so 링크까지만
    if "all: link-so" not in text:
        if "all: build-gradle" not in text:
            die("android/source/Makefile에서 'all: build-gradle'을 찾지 못했습니다.")
        text = text.replace("all: build-gradle", "all: link-so " + MARK)
    return text


# ------------------------------------------------------------------- 3. ICU 축소

def mod_icu_unpack(text: str) -> str:
    """안드로이드용 ICU를 풀 때, 미리 만들어진 데이터(.dat)에서 한국어·영어 외 자료를 뺀다.
    (빌드 도구용 ICU는 그대로 둔다 — OS 가 ANDROID 일 때만 실행)"""
    if MARK in text:
        return text
    anchor = "$(eval $(call gb_UnpackedTarball_set_patchlevel,icu,0))"
    if anchor not in text:
        die("UnpackedTarball_icu.mk에서 set_patchlevel 줄을 찾지 못했습니다.")
    trim = HERE / "icu_trim.py"
    rule = (
        f"{MARK} 한국어·영어 외 ICU 자료 제거 (mobile-engine/icu_trim.py)\n"
        "ifeq ($(OS),ANDROID)\n"
        "$(eval $(call gb_UnpackedTarball_set_post_action,icu,\\\n"
        f"\tfor f in source/data/in/icudt*l.dat; do python3 {trim} $$$$f || exit 1; done \\\n"
        "))\n"
        "endif\n\n"
    )
    return text.replace(anchor, rule + anchor, 1)


def main() -> None:
    if len(sys.argv) < 2:
        die("사용법: lo_mods.py <LibreOffice 소스 경로> [--shrink-icu]")
    src = Path(sys.argv[1]).resolve()
    if not (src / "solenv/bin/native-code.py").exists():
        die(f"{src}는 LibreOffice 소스가 아닙니다.")

    edit(src / "solenv/bin/native-code.py", mod_native_code)
    edit(src / "android/source/Makefile", mod_android_makefile)

    if "--shrink-icu" in sys.argv[2:]:
        edit(src / "external/icu/UnpackedTarball_icu.mk", mod_icu_unpack)


if __name__ == "__main__":
    main()
