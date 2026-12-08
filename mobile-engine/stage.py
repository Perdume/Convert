#!/usr/bin/env python3
"""LibreOffice 안드로이드 빌드 결과를 앱의 lokit 모듈로 옮긴다.

사용법: python3 stage.py <LibreOffice 빌드 경로> <android/lokit 경로>

LibreOffice 뷰어 앱의 build.gradle.kts(copyAssets 등)가 하던 일을 그대로 하되,
변환에 필요 없는 파일은 넣지 않는다. 결과:
  lokit/src/main/jniLibs/arm64-v8a/*.so   엔진 본체, NSS, libc++_shared
  lokit/src/main/assets/...               설정·필터·글꼴 등 엔진 데이터
  lokit/build-report/size-report.txt      무엇이 얼마나 차지하는지

엔진(lo-bootstrap)은 APK 안의 assets를 압축되지 않은 상태로만 읽으므로,
lokit/build.gradle.kts에서 압축을 끈다.
"""
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
APP_ID = "com.convert.app"

# share/registry 에서 뺄 설정 묶음. 엔진에 넣지 않은 기능의 형식·필터 등록이라 빼도 된다.
# (Langpack-en-US.xcd 는 "설치된 언어" 등록이 들어 있어 반드시 남긴다)
REGISTRY_DROP = {
    "calc.xcd", "base.xcd", "pdfimport.xcd", "reportbuilder.xcd",
    "postgresql.xcd", "mysql.xcd", "firebird.xcd", "librelogo.xcd",
}

# main.xcd 에서 mobile-config.py 목록 외에 추가로 뺄 부분.
# 엔진에 없는 Calc·Math 의 메뉴 이름·창 배치뿐이다. Writer·Impress 쪽 설정은
# 문서를 열 때 읽을 수 있으므로 LibreOffice 뷰어 앱과 똑같이 남긴다.
MAIN_XCD_EXTRA_DISCARD = [
    "org.openoffice.Office.UI/CalcCommands",
    "org.openoffice.Office.UI/CalcWindowState",
    "org.openoffice.Office.UI/MathCommands",
    "org.openoffice.Office.UI/MathWindowState",
]

# share/config 에서 넣을 파일 — LibreOffice 뷰어 앱(화면 뺀 빌드)이 넣는 것과 같다.
# 화면이 없어도 Writer·Impress 가 문서를 열 때 불러오는 조각들(메모 창, 탭 막대 등)이다.
CONFIG_INCLUDE = [
    "images_*.zip",           # 아이콘 묶음 — 없어도 되는지는 기기에서 확인한 뒤 뺀다
    "**/simpress/*.xml",      # 애니메이션·전환 효과 정의 (PPTX 불러올 때)
    "**/annotation.ui", "**/hfmenubutton.ui", "**/inforeadonlydialog.ui",
    "**/pbmenubutton.ui", "**/scrollbars.ui", "**/tabbuttons.ui",
    "**/tabbuttonsmirrored.ui", "**/tabviewbar.ui",
]

# 넣을 글꼴: 오피스 기본 글꼴과 글자 폭이 같은 대체 글꼴 + 글머리표용 OpenSymbol
FONT_PATTERNS = ["LiberationSans-*.ttf", "LiberationSerif-*.ttf", "LiberationMono-*.ttf",
                 "Carlito-*.ttf", "Caladea-*.ttf", "opens___.ttf"]

# 줄바꿈 사전 중 일본어·중국어 전용 (한국어는 ICU 규칙으로 처리)
BREAKITER_SKIP = ("dict_ja", "dict_zh")


def read_config(builddir: Path) -> dict:
    cfg = {}
    for line in (builddir / "config_host.mk").read_text(encoding="utf-8").splitlines():
        if line.startswith("export ") and "=" in line:
            k, v = line[len("export "):].split("=", 1)
            cfg[k] = v
    return cfg


def copy(src: Path, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dst)


def copytree_filtered(src: Path, dst: Path, skip=lambda p: False) -> None:
    for p in sorted(src.rglob("*")):
        if p.is_file() and not skip(p):
            copy(p, dst / p.relative_to(src))


def strip_main_xcd(srcroot: Path, src: Path, dst: Path) -> None:
    """LibreOffice의 mobile-config.py를 우리 목록을 더해 실행한다."""
    code = (srcroot / "android/mobile-config.py").read_text(encoding="utf-8")
    extra = "main_xcd_discard += %r\n" % MAIN_XCD_EXTRA_DISCARD
    code = code.replace("if __name__ == '__main__':", extra + "if __name__ == '__main__':", 1)
    tmp = dst.parent / "_mobile_config.py"
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp.write_text(code, encoding="utf-8")
    try:
        subprocess.run([sys.executable, str(tmp), str(src), str(dst)], check=True)
    finally:
        tmp.unlink()


def write_rc_files(assets: Path, cfg: dict) -> None:
    """뷰어 build.gradle.kts의 createRCfiles 와 같은 내용."""
    commit = subprocess.run(["git", "-C", cfg["SRC_ROOT"], "log", "-1", "--format=%H"],
                            capture_output=True, text=True).stdout.strip() or "unknown"
    files = {
        "unpack/program/sofficerc": """[Bootstrap]
Logo=1
NativeProgress=1
URE_BOOTSTRAP=file:///assets/program/fundamentalrc
HOME=$APP_DATA_DIR/cache
OSL_SOCKET_PATH=$APP_DATA_DIR/cache
""",
        "program/fundamentalrc": """[Bootstrap]
LO_LIB_DIR=file://$APP_DATA_DIR/lib/
BRAND_BASE_DIR=file:///assets
BRAND_SHARE_SUBDIR=share
CONFIGURATION_LAYERS=xcsxcu:${BRAND_BASE_DIR}/share/registry res:${BRAND_BASE_DIR}/share/registry
URE_BIN_DIR=file:///assets/ure/bin/dir/nothing-here/we-can/exec-anyway
""",
        "program/bootstraprc": f"""[Bootstrap]
InstallMode=<installmode>
ProductKey=LibreOffice {cfg['LIBO_VERSION_MAJOR']}.{cfg['LIBO_VERSION_MINOR']}
UserInstallation=file://$APP_DATA_DIR
""",
        "program/unorc": """[Bootstrap]
URE_INTERNAL_LIB_DIR=file://$APP_DATA_DIR/lib/
UNO_TYPES=file://$APP_DATA_DIR/program/udkapi.rdb file://$APP_DATA_DIR/program/offapi.rdb file://$APP_DATA_DIR/program/oovbaapi.rdb
UNO_SERVICES=file:///assets/program/services.rdb file:///assets/program/services/services.rdb
""",
        "program/versionrc": f"""[Version]
AllLanguages=en-US
buildid={commit}
ReferenceOOoMajorMinor=4.1
""",
    }
    for rel, text in files.items():
        p = assets / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")


def limit_services(srcroot: Path, rdb: Path) -> None:
    """엔진에 넣은 부품만 services.rdb에 남긴다 (native-code.py -r)."""
    groups = ["-g", "core", "-g", "convert_writer", "-g", "convert_draw", "-g", "convert_edit"]
    subprocess.run([sys.executable, str(srcroot / "solenv/bin/native-code.py"), *groups, "-r", str(rdb)],
                   check=True, stdout=subprocess.DEVNULL)
    out = Path(str(rdb) + ".out")
    if not out.exists():
        sys.exit("stage: native-code.py -r 가 services.rdb 를 만들지 못했습니다.")
    out.replace(rdb)


def size_report(lokit: Path) -> str:
    rows = []
    main = lokit / "src/main"
    for top in ["jniLibs", "assets"]:
        base = main / top
        if not base.exists():
            continue
        for p in sorted(base.rglob("*")):
            if p.is_file():
                rows.append((p.stat().st_size, str(p.relative_to(main))))
    rows.sort(reverse=True)
    total = sum(s for s, _ in rows)
    lines = [f"합계 {total / 1e6:.1f} MB ({len(rows)}개 파일)", ""]
    groups: dict[str, int] = {}
    for s, name in rows:
        key = "/".join(name.split("/")[:3])
        groups[key] = groups.get(key, 0) + s
    lines.append("[폴더별]")
    for k, s in sorted(groups.items(), key=lambda kv: -kv[1])[:30]:
        lines.append(f"{s / 1e6:8.2f} MB  {k}")
    lines += ["", "[큰 파일 40개]"]
    for s, name in rows[:40]:
        lines.append(f"{s / 1e6:8.2f} MB  {name}")
    return "\n".join(lines) + "\n"


def engine_breakdown(cfg: dict, builddir: Path) -> str:
    """엔진 .so 안에서 무엇이 큰지 대략 나눠 본다 (다음에 무엇을 뺄지 정하는 자료).
    strip 하기 전 파일의 기호(symbol) 크기를 이름 앞부분으로 묶는다. 실패해도 빌드는 계속한다."""
    so = builddir / "android/obj/local" / cfg["ANDROID_APP_ABI"] / "liblo-native-code.so"
    ndk_bin = Path(cfg.get("ANDROID_NDK_DIR", "")) / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    lines = ["", "[엔진 .so 구성 — 섹션]"]
    try:
        out = subprocess.run([str(ndk_bin / "llvm-size"), "-A", str(so)], capture_output=True, text=True, check=True).stdout
        secs = []
        for ln in out.splitlines():
            parts = ln.split()
            if len(parts) >= 2 and parts[0].startswith(".") and parts[1].isdigit():
                secs.append((int(parts[1]), parts[0]))
        for size, name in sorted(secs, reverse=True)[:12]:
            lines.append(f"{size / 1e6:8.2f} MB  {name}")

        out = subprocess.run([str(ndk_bin / "llvm-nm"), "--defined-only", "--print-size", "--demangle", str(so)],
                             capture_output=True, text=True, check=True).stdout
        import re
        groups: dict[str, int] = {}
        total = 0
        for ln in out.splitlines():
            parts = ln.split(None, 3)
            if len(parts) < 4:
                continue
            try:
                size = int(parts[1], 16)
            except ValueError:
                continue
            name = parts[3]
            for prefix in ("vtable for ", "typeinfo for ", "typeinfo name for ", "non-virtual thunk to ",
                           "virtual thunk to ", "guard variable for "):
                if name.startswith(prefix):
                    name = name[len(prefix):]
            name = re.sub(r"^\(anonymous namespace\)::", "", name)
            if "::" in name.split("(")[0]:
                key = name.split("(")[0].split("::")[0] + "::"
            else:
                m = re.match(r"[A-Za-z]+?(?=[A-Z_0-9]|$)|[A-Za-z_]+", name)
                key = (name[:2] if re.match(r"[A-Z][a-z][A-Z]", name) else (m.group(0) if m else name)[:12]) + "*"
            key = re.sub(r"<.*", "", key)
            groups[key] = groups.get(key, 0) + size
            total += size
        lines += ["", f"[엔진 .so 구성 — 이름 앞부분별 기호 크기, 합계 {total / 1e6:.1f} MB]"]
        for key, size in sorted(groups.items(), key=lambda kv: -kv[1])[:70]:
            lines.append(f"{size / 1e6:8.2f} MB  {key}")
    except Exception as e:  # 분석은 참고용
        lines.append(f"(분석 실패: {e})")
    return "\n".join(lines) + "\n"


def main() -> None:
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(2)
    builddir = Path(sys.argv[1]).resolve()
    lokit = Path(sys.argv[2]).resolve()
    cfg = read_config(builddir)
    srcroot = Path(cfg["SRC_ROOT"])
    instdir = Path(cfg["INSTDIR"])
    workdir = Path(cfg["WORKDIR"])
    abi = cfg["ANDROID_APP_ABI"]
    etc = instdir / cfg["LIBO_ETC_FOLDER"]
    ure_misc = instdir / cfg["LIBO_URE_MISC_FOLDER"]

    main_dir = lokit / "src/main"
    jni = main_dir / "jniLibs" / abi
    assets = main_dir / "assets"
    for d in (main_dir / "jniLibs", assets):
        if d.exists():
            shutil.rmtree(d)

    # 1) 네이티브 라이브러리 (이미 strip 된 상태로 나옴)
    sodir = builddir / "android/jniLibs" / abi
    if not (sodir / "liblo-native-code.so").exists():
        sys.exit(f"stage: {sodir}/liblo-native-code.so 가 없습니다. LibreOffice 빌드가 끝났는지 확인하세요.")
    for so in sodir.glob("*.so"):
        copy(so, jni / so.name)

    # 2) 기기에 풀어 쓰는 파일 (assets/unpack → 앱 데이터 폴더)
    unpack = assets / "unpack"
    copy(etc / "types/offapi.rdb", unpack / "program/offapi.rdb")
    if (etc / "types/oovbaapi.rdb").exists():
        copy(etc / "types/oovbaapi.rdb", unpack / "program/oovbaapi.rdb")
    copy(ure_misc / "types.rdb", unpack / "program/udkapi.rdb")
    fontdir = instdir / "share/fonts/truetype"
    for pat in FONT_PATTERNS:
        for f in fontdir.glob(pat):
            copy(f, unpack / "user/fonts" / f.name)
    fonts_conf = (HERE / "fonts.conf").read_text(encoding="utf-8").replace("@@APPLICATION_ID@@", APP_ID)
    (unpack / "etc/fonts").mkdir(parents=True, exist_ok=True)
    (unpack / "etc/fonts/fonts.conf").write_text(fonts_conf, encoding="utf-8")

    # 3) APK 안에서 바로 읽는 파일
    copy(instdir / "program/services.rdb", assets / "program/services.rdb")
    copy(instdir / "program/services/services.rdb", assets / "program/services/services.rdb")
    limit_services(srcroot, assets / "program/services/services.rdb")

    cfgdir = instdir / "share/config"
    seen = set()
    for pat in CONFIG_INCLUDE:
        for p in cfgdir.glob(pat):
            if p.is_file() and p not in seen:
                seen.add(p)
                copy(p, assets / "share/config" / p.relative_to(cfgdir))

    reg = instdir / "share/registry"
    copytree_filtered(
        reg, assets / "share/registry",
        skip=lambda p: p.name in REGISTRY_DROP
        or p.relative_to(reg).as_posix() in ("main.xcd", "res/registry_en-US.xcd"),
    )
    strip_main_xcd(srcroot, reg / "main.xcd", assets / "share/registry/main.xcd")
    strip_main_xcd(srcroot, reg / "res/registry_en-US.xcd", assets / "share/registry/res/registry_en-US.xcd")
    # 한국어 기본 설정 (동아시아 언어 = 한국어)
    copy(HERE / "convert.xcd", assets / "share/registry/convert.xcd")

    # 필터 데이터: OOXML 도형 정의(oox-drawingml-*, vml-shape-types) 등
    copytree_filtered(instdir / "share/filter", assets / "share/filter")

    bi = workdir / "CustomTarget/i18npool/breakiterator"
    for p in bi.glob("*.data"):
        if not p.name.startswith(BREAKITER_SKIP):
            copy(p, assets / "share" / p.name)

    # UI 설정 폴더가 비어 있어도 폴더 자체는 있어야 한다 (뷰어의 assets_strippedUI 와 동일)
    (assets / "share/config/soffice.cfg").mkdir(parents=True, exist_ok=True)
    (assets / "share/config/soffice.cfg/empty").write_text("", encoding="utf-8")

    write_rc_files(assets, cfg)

    # 라이선스 고지 (MPL: 앱에 LibreOffice 라이선스를 함께 넣는다)
    for name in ("LICENSE", "NOTICE"):
        if (instdir / name).exists():
            copy(instdir / name, assets / "licenses" / f"libreoffice-{name}.txt")

    report = size_report(lokit) + engine_breakdown(cfg, builddir)
    (lokit / "build-report").mkdir(exist_ok=True)
    (lokit / "build-report/size-report.txt").write_text(report, encoding="utf-8")
    print(report)


if __name__ == "__main__":
    main()
