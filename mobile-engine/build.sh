#!/usr/bin/env bash
# 엔진은 별도 저장소로 옮겼다: https://github.com/Perdume/Converter-Core
#
# 이 파일은 예전 워크플로(.github/workflows/build-engine-apk.yml)가 그대로 돌아가도록 남겨 둔
# 빈 껍데기다. 그 워크플로는 이 스크립트를 부른 뒤 앱 APK를 빌드해 Releases에 올리는데,
# 이제 앱에는 엔진이 들어가지 않으므로 여기서는 할 일이 없다 (엔진은 앱이 처음 실행될 때 내려받는다).
# 워크플로를 android/ci/build-apk.yml 로 바꾸면 이 파일은 지워도 된다.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$HERE/../android/lokit/build-report"
cat > "$HERE/../android/lokit/build-report/size-report.txt" <<'TXT'
이 APK에는 문서 엔진이 들어 있지 않습니다.
엔진은 앱에서 '엔진 다운로드'를 누르면 Converter-Core 저장소에서 내려받습니다.
엔진 크기 보고서: https://github.com/Perdume/Converter-Core
TXT
echo "엔진 빌드는 Converter-Core 저장소로 옮겼습니다. 앱만 빌드합니다."
