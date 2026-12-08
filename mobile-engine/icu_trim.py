#!/usr/bin/env python3
"""ICU 미리 만들어진 데이터(icudt*.dat)에서 한국어·영어 외 언어 자료를 빼낸다.

사용법: python3 icu_trim.py <icudt78l.dat> [icupkg 경로]

LibreOffice는 ICU 데이터를 엔진 .so 안에 통째로(약 30MB) 넣는다. 우리는
한국어·영어 문서만 변환하므로 다른 언어의 지역 자료(통화·시간대·언어 이름·
단위 이름·숫자 읽기·정렬 규칙 등)를 뺀다. 문자 속성·정규화·줄바꿈 규칙·
문자 인코딩 변환표·줄바꿈 사전처럼 언어와 상관없이 쓰는 자료는 그대로 둔다.

ICU 데이터를 소스에서 다시 만드는 공식 필터(ICU_DATA_FILTER_FILE)는
LibreOffice의 ICU 빌드 패치(no-python 등)와 맞지 않아, 완성된 .dat에서
icupkg 로 항목을 지우는 방법을 쓴다.
"""
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

KEEP_LANGS = {"root", "en", "ko"}

# 지역(locale) 자료가 들어 있는 폴더. "" 는 맨 위(날짜·숫자 형식 등 본 자료)
LOCALE_TREES = {"", "curr", "zone", "region", "lang", "unit", "rbnf", "coll"}

# 따로 뺄 파일. 줄바꿈 사전(태국어 등)은 brkitr/root.res 가 참조하므로 지우면 안 된다.
DROP_FILES: set[str] = set()

LOCALE_RE = re.compile(r"^([a-z]{2,3})(_[A-Za-z0-9_]*)?$")  # "de_" 같은 별칭도 포함


def should_drop(item: str) -> bool:
    if item in DROP_FILES:
        return True
    tree, _, name = item.rpartition("/")
    if tree not in LOCALE_TREES or not name.endswith(".res"):
        return False
    stem = name[:-4]
    m = LOCALE_RE.match(stem)
    if not m:
        return False  # res_index, pool, supplementalData 등 공통 자료
    return m.group(1) not in KEEP_LANGS


def main() -> None:
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    dat = Path(sys.argv[1])
    icupkg = sys.argv[2] if len(sys.argv) > 2 else shutil.which("icupkg")
    if not icupkg:
        sys.exit("icu_trim: icupkg 가 없습니다 (우분투: sudo apt install icu-devtools)")

    listing = subprocess.run([icupkg, "-l", str(dat)], check=True, capture_output=True, text=True).stdout
    prefix = dat.stem + "/"  # icupkg -l 은 'icudt78l/...' 없이 나오지만 혹시 대비
    items = [line.strip().removeprefix(prefix) for line in listing.splitlines() if line.strip()]
    drop = [i for i in items if should_drop(i)]

    before = dat.stat().st_size
    with tempfile.NamedTemporaryFile("w", suffix=".lst", delete=False) as f:
        f.write("\n".join(drop) + "\n")
        lst = f.name
    subprocess.run([icupkg, "-r", lst, str(dat)], check=True)
    Path(lst).unlink()
    after = dat.stat().st_size
    print(f"icu_trim: {len(drop)}/{len(items)}개 항목 제거, {before / 1e6:.1f} MB → {after / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
