#!/usr/bin/env python3
"""APK 안의 Python 패키지가 쓰는 네이티브 라이브러리(.so)가 빠짐없이 들어 있는지 확인한다.

사용법: python3 check_native_deps.py app-release.apk

Chaquopy 패키지를 --no-deps 로 설치하기 때문에, lxml 이 쓰는 libxslt.so 처럼
"다른 패키지가 주는 .so"가 빠질 수 있다. 빠지면 빌드는 되지만 기기에서 import 가 실패한다.
"""
import io
import re
import sys
import zipfile

# 안드로이드 시스템이 주는 라이브러리
SYSTEM = {"libc.so", "libm.so", "libdl.so", "libz.so", "liblog.so", "libandroid.so",
          "libjnigraphics.so", "libGLESv2.so", "libEGL.so", "libstdc++.so"}


def needed(data: bytes) -> set[str]:
    """ELF 의 DT_NEEDED 이름을 대충 뽑는다 (문자열 표에서 lib*.so 를 찾음)."""
    return {m.decode() for m in re.findall(rb"\x00(lib[A-Za-z0-9_+.\-]+\.so(?:\.[0-9]+)*)\x00", data)}


def main() -> int:
    apk = zipfile.ZipFile(sys.argv[1])
    have = {n.rsplit("/", 1)[-1] for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")}
    sos: dict[str, bytes] = {}
    for name in apk.namelist():
        if name.startswith("assets/chaquopy/") and name.endswith(".imy"):
            inner = zipfile.ZipFile(io.BytesIO(apk.read(name)))
            for n in inner.namelist():
                if n.endswith(".so"):
                    sos[f"{name.rsplit('/', 1)[-1]}:{n}"] = inner.read(n)
                    have.add(n.rsplit("/", 1)[-1])
        elif name.startswith("assets/chaquopy/") and name.endswith(".so"):
            have.add(name.rsplit("/", 1)[-1])
    missing = []
    for path, data in sorted(sos.items()):
        own = path.rsplit("/", 1)[-1]
        for lib in sorted(needed(data) - SYSTEM - have - {own}):
            missing.append((path, lib))
    if missing:
        print("빠진 네이티브 라이브러리:")
        for path, lib in missing:
            print(f"  {path} → {lib}")
        return 1
    print(f"OK: Python 패키지의 .so {len(sos)}개가 필요한 라이브러리를 모두 찾았습니다.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
