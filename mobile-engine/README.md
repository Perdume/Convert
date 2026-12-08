# 모바일 변환 엔진 (LibreOffice 안드로이드 빌드)

앱 안에서 문서를 변환하는 엔진입니다. LibreOffice를 안드로이드 arm64용으로 빌드하되,
**문서를 열어 PDF·DOCX·PPTX로 저장하는 데 필요 없는 부분을 걷어냈습니다.**
C++ 엔진 코드는 고치지 않고 빌드 설정·부품 목록·데이터만 바꾸므로, 새 LibreOffice
버전으로 올릴 때 `lo-version`만 바꾸면 됩니다.

## 빌드 (윈도우는 WSL2 우분투에서)

필요: 디스크 약 40GB, 메모리 8GB 이상, 인터넷. 첫 빌드는 PC 성능에 따라 3~10시간.

```bash
# 처음 한 번: 빌드 도구 설치 (sudo)
mobile-engine/build.sh --install-deps

# 이후
mobile-engine/build.sh
```

- 결과 APK: `android/app/build/outputs/apk/release/app-release.apk`
- 용량 보고서: `android/lokit/build-report/size-report.txt` — 무엇이 얼마나 차지하는지
- 두 번째부터는 바뀐 부분만 다시 빌드합니다 (ccache).
- 윈도우: 소스는 리눅스 쪽 폴더(`~`)에 두세요. `/mnt/c`에서 빌드하면 몇 배 느립니다.
  안드로이드 SDK는 WSL 안에 따로 설치됩니다 (`~/Android/Sdk`, 스크립트가 NDK를 자동 설치).

GitHub에서 빌드하려면 Actions → "Build APK with LibreOffice engine" → Run workflow
(먼저 `android/ci/build-engine-apk.yml`을 `.github/workflows/`로 옮겨야 합니다). 완성된 APK는 Releases에 올라갑니다.
첫 빌드가 6시간 제한에 걸리면 다시 실행하면 이어서 빌드합니다.

## 무엇을 바꿨나

| 파일 | 내용 |
|---|---|
| `autogen.input.in` | 빌드 옵션: arm64 전용, 릴리스·디버그 정보 없음, Java·매크로·DB·확장·동영상·PDF 불러오기·Lotus·해 찾기·갤러리·서식 파일·도움말·사전 끔, 화면 언어 영어만 |
| `lo_mods.py` | ① 엔진에 묶을 부품 목록(`native-code.py`)에 변환 전용 그룹 추가 — Calc·Math 내보내기, Visio·MS Works·MWAW·EPUB 필터 제외 ② 뷰어 앱 대신 엔진 `.so`만 링크 ③ ICU 언어 자료 축소 |
| `icu_trim.py` | ICU 데이터 33MB → 14MB: 한국어·영어 외 지역 자료(통화·시간대·언어 이름·단위·정렬 등) 제거. 문자 속성·줄바꿈·인코딩 표는 유지 |
| `stage.py` | 빌드 결과에서 필요한 것만 `android/lokit`으로 (LibreOffice 뷰어 앱의 패키징과 같은 구성이 기준): 부품 등록표(`services.rdb`)를 넣은 부품만으로 줄이고, 설정(`main.xcd`)에서 화면용 설정과 Calc·Math 메뉴 설정 제거, Calc·Base 형식 등록 파일 제외, 글꼴은 Liberation·Carlito·Caladea·OpenSymbol만. 아이콘 묶음과 Writer·Impress가 문서를 열 때 읽는 화면 조각(.ui 8개)은 남김 |
| `fonts.conf` | 함초롬·맑은 고딕·굴림·돋움·바탕·궁서 등 → 휴대폰 기본 Noto CJK 글꼴로 대체 |
| `convert.xcd` | 기본 동아시아 언어 = 한국어 (언어 표시 없는 글자도 한국어 글꼴·줄바꿈) |

엔진은 `assets/unpack` 안의 파일(형식 정보, 글꼴, `fonts.conf`)을 실제 파일로 읽기 때문에,
앱이 처음 실행될 때 `LoEngine`이 이를 앱 데이터 폴더로 풉니다.

암호 기능(NSS)은 남겨서, 암호 걸린 워드·파워포인트를 비밀번호로 엽니다.

### 선택 옵션

```bash
SHRINK_ICU=0 mobile-engine/build.sh      # ICU 축소 끄기 (한글 처리에 문제가 의심될 때 비교용)
LOCALES="en ko" mobile-engine/build.sh   # LibreOffice 지역 데이터도 영어·한국어만 (실험적)
```

`LOCALES`는 LibreOffice 설정 안내에 "매우 실험적"이라고 되어 있어 기본으로 끄고,
샘플 문서 변환 결과를 비교한 뒤 켤지 정합니다.
