#!/usr/bin/env bash
# Convert 앱용 LibreOffice 엔진 빌드 → 앱 APK 까지 한 번에.
#
#   ./build.sh                 엔진 빌드 + APK (release)
#   ./build.sh --install-deps  우분투 빌드 도구 설치부터 (sudo 필요)
#   ./build.sh --engine-only   엔진만 빌드해서 android/lokit 에 넣기
#   ./build.sh --apk-only      이미 넣어 둔 엔진으로 APK만 다시 만들기
#
# 환경 변수
#   LO_WORKDIR        LibreOffice 소스·빌드 폴더 (기본: ~/convert-lo, 약 40GB 필요)
#   ANDROID_SDK_ROOT  안드로이드 SDK (기본: ~/Android/Sdk). NDK가 없으면 자동 설치
#   PARALLELISM       동시 컴파일 수 (기본: CPU 개수)
#   SHRINK_ICU=0      ICU 언어 자료 줄이기 끄기 (문제가 생길 때 확인용)
#   LOCALES="en ko"   LibreOffice 지역 데이터 제한 (실험적, 기본은 끔)
#
# 윈도우에서는 WSL2 우분투 안에서 실행하세요. 소스 폴더는 /mnt/c 가 아닌 리눅스 쪽(~)에 두어야 빠릅니다.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
LO_BRANCH="$(tr -d '[:space:]' < "$HERE/lo-version")"
LO_WORKDIR="${LO_WORKDIR:-$HOME/convert-lo}"
LO_SRC="$LO_WORKDIR/core"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
NDK_VERSION="28.2.13676358"
PARALLELISM="${PARALLELISM:-$(nproc)}"
SHRINK_ICU="${SHRINK_ICU:-1}"
LOCALES="${LOCALES:-}"

DO_ENGINE=1; DO_APK=1; DO_DEPS=0
for a in "$@"; do
  case "$a" in
    --install-deps) DO_DEPS=1 ;;
    --engine-only)  DO_APK=0 ;;
    --apk-only)     DO_ENGINE=0 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "알 수 없는 옵션: $a"; exit 2 ;;
  esac
done

say() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }

if [ "$DO_DEPS" = 1 ]; then
  say "빌드 도구 설치"
  sudo apt-get update
  sudo apt-get install -y git build-essential autoconf automake bison ccache flex gperf libtool \
    make nasm pkg-config zip unzip xsltproc libxml2-utils python3 python3-dev python3-venv gettext \
    libfontconfig1-dev libnss3-dev icu-devtools openjdk-17-jdk wget curl
fi

ensure_ndk() {
  if [ ! -d "$ANDROID_SDK_ROOT/ndk/$NDK_VERSION" ]; then
    say "안드로이드 NDK $NDK_VERSION 설치"
    local sm="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
    if [ ! -x "$sm" ]; then
      mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
      wget -q -O /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
      unzip -q -o /tmp/clt.zip -d "$ANDROID_SDK_ROOT/cmdline-tools"
      mv "$ANDROID_SDK_ROOT/cmdline-tools/cmdline-tools" "$ANDROID_SDK_ROOT/cmdline-tools/latest"
    fi
    yes | "$sm" --licenses >/dev/null || true
    "$sm" "platform-tools" "platforms;android-35" "build-tools;35.0.0" "ndk;$NDK_VERSION"
  fi
}

if [ "$DO_ENGINE" = 1 ]; then
  ensure_ndk
  command -v icupkg >/dev/null || { [ "$SHRINK_ICU" = 0 ] || { echo "icupkg 가 없습니다: sudo apt install icu-devtools (또는 SHRINK_ICU=0)"; exit 1; }; }

  say "LibreOffice 소스 준비 ($LO_BRANCH)"
  mkdir -p "$LO_WORKDIR"
  if [ ! -d "$LO_SRC/.git" ]; then
    git clone --depth 1 --branch "$LO_BRANCH" https://git.libreoffice.org/core "$LO_SRC"
  else
    # 우리 변형을 되돌리고 같은 브랜치의 최신으로
    git -C "$LO_SRC" checkout -- solenv/bin/native-code.py android/source/Makefile external/icu
    git -C "$LO_SRC" fetch --depth 1 origin "$LO_BRANCH"
    git -C "$LO_SRC" checkout -q FETCH_HEAD
  fi

  say "Convert 엔진용 변형 적용"
  MODS=()
  [ "$SHRINK_ICU" = 1 ] && MODS+=(--shrink-icu)
  python3 "$HERE/lo_mods.py" "$LO_SRC" "${MODS[@]}"

  say "빌드 설정 (autogen)"
  {
    sed -e "s#@ANDROID_NDK@#$ANDROID_SDK_ROOT/ndk/$NDK_VERSION#" \
        -e "s#@ANDROID_SDK@#$ANDROID_SDK_ROOT#" \
        -e '/^#/d' -e '/^$/d' "$HERE/autogen.input.in"
    echo "--with-parallelism=$PARALLELISM"
    [ -n "$LOCALES" ] && echo "--with-locales=$LOCALES"
    true
  } > "$LO_SRC/autogen.input"
  (cd "$LO_SRC" && ./autogen.sh)

  say "LibreOffice 빌드 (처음에는 몇 시간 걸립니다)"
  (cd "$LO_SRC" && make)

  say "엔진을 앱(android/lokit)에 넣기"
  python3 "$HERE/stage.py" "$LO_SRC" "$REPO/android/lokit"
fi

if [ "$DO_APK" = 1 ]; then
  say "APK 빌드"
  [ -f "$REPO/android/local.properties" ] || echo "sdk.dir=$ANDROID_SDK_ROOT" > "$REPO/android/local.properties"
  (cd "$REPO/android" && ./gradlew --no-daemon assembleRelease)
  APK="$REPO/android/app/build/outputs/apk/release/app-release.apk"
  say "완성: $APK ($(du -h "$APK" | cut -f1))"
fi
