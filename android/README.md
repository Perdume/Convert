# 문서 변환기 — 안드로이드 앱 (APK)

서버 없이 **휴대폰 안에서** 한글·워드·파워포인트·PDF를 변환하는 앱입니다.

- 문서 엔진은 LibreOffice를 줄여 빌드한 [Converter-Core](https://github.com/Perdume/Converter-Core)입니다.
  앱(약 34MB)에는 들어 있지 않고, 처음 실행할 때 **엔진 다운로드**를 눌러 한 번 받습니다
  (내려받기 약 62MB, 설치 후 약 174MB). PDF와 사진 변환은 엔진 없이도 됩니다.
- 변환은 모두 기기 안에서 하고 파일은 밖으로 보내지 않습니다. 인터넷은 엔진을 받을 때만 씁니다.
- 64비트 ARM 기기 전용입니다 (요즘 휴대폰 대부분).

## 할 수 있는 변환

| 원본 \ 결과 | PDF | 워드(DOCX) | 파워포인트(PPTX) | 한글(HWPX) | 이미지(ZIP) | 텍스트 |
|---|---|---|---|---|---|---|
| 한글 (HWP, HWPX) | ✅ | ✅ 편집 가능 | 🖼 | 🖼 | ✅ | ✅ |
| 워드·ODT·RTF·HTML·TXT | ✅ | ✅ 편집 가능 | 🖼 | 🖼 | ✅ | ✅ |
| 파워포인트 (PPT·PPTX·ODP) | ✅ | 🖼 | ✅ 편집 가능 | 🖼 | ✅ | — |
| 그림 문서 (ODG·SVG) | ✅ | 🖼 | 🖼 | 🖼 | ✅ | — |
| PDF | — | 🖼 | 🖼 | 🖼 | ✅ | ✅ |
| 사진 (JPG·PNG·GIF·BMP·WebP·HEIC) | ✅ | 🖼 | 🖼 | 🖼 | ✅ | — |

🖼 = 페이지를 그림으로 배치 (모양은 같고 글자 편집은 안 됨)

- 형식은 확장자가 아니라 파일 내용으로 판별합니다. 서식 파일(HWT, DOTX, POTX, OTT 등)도 됩니다.
- 한국어 윈도우 메모장 파일(CP949)도 글자가 깨지지 않게 바꿔서 넘깁니다.
- 암호 걸린 PDF·워드·파워포인트: 변환할 때 비밀번호를 물어봅니다.
- 여러 파일을 한 번에 고를 수 있고, 카카오톡·메일에서 **공유 → 문서 변환기**로 보낼 수 있습니다.
- 결과는 **다운로드/문서변환기** 폴더에 저장되고, 바로 열기·공유할 수 있습니다.
- 안 되는 것: 엑셀(엔진에서 뺌), 한셀·한쇼(공개된 변환 방법이 없음).

### 한글(HWPX)

LibreOffice는 HWPX를 읽지 못해서, 앱이 HWPX를 ODT로 바꾼 뒤 엔진에 넘깁니다 (`hwpx_odt.py`).
글자·문단 모양, 번호, 표(병합·테두리·배경), 그림, 글상자, 머리말·꼬리말, 각주가 옮겨집니다.
도형(선·다각형), 수식, 다단, 차트는 아직 옮기지 못합니다. 한글에서 보는 모양과 조금 다를 수 있습니다.

## 구조

```
android/
  app/     화면(MainActivity), 변환 순서(Converter), 엔진 서비스(EngineService, 별도 프로세스 :engine)
           src/main/python/ — convert_py.py(HWP→ODT, 페이지 이미지→PPTX/DOCX/HWPX), hwpx_odt.py(HWPX→ODT)
           wheels/ — pyhwp (PyPI에 소스 묶음만 있어 미리 만든 wheel)
  lokit/   엔진 연결부: LibreOfficeKit(org.libreoffice.kit), LoEngine, EnginePack(엔진 내려받기·검증·불러오기)
  ci/      워크플로, APK 검사 스크립트
```

### 엔진을 받는 방법

`EnginePack.CURRENT`에 이 앱 빌드가 쓰는 엔진의 주소, 크기, SHA-256이 적혀 있습니다.
앱은 받은 파일과 압축을 푼 파일의 SHA-256이 모두 이 값과 같을 때만 엔진으로 씁니다.
엔진을 새 버전으로 바꾸려면 Converter-Core에서 새 엔진 팩을 만들고 이 값을 고쳐 앱을 다시 빌드합니다.

엔진은 별도 프로세스에서 돌아서, 어떤 문서 때문에 엔진이 멈춰도 화면은 살아 있고
"엔진이 멈췄다"는 안내 후 다음 파일로 넘어갑니다.

## APK 만들기

```bash
cd android && ./gradlew assembleRelease
```

결과: `android/app/build/outputs/apk/release/app-release.apk`. 빌드하는 컴퓨터에 Python 3.12가 있어야 합니다(Chaquopy).
GitHub에서는 `android/ci/build-apk.yml` 워크플로로 빌드합니다.

릴리스 서명: `android/keystore.properties`(storeFile, storePassword, keyAlias, keyPassword)
또는 환경 변수 `KEYSTORE_FILE` 등을 두면 그 키로 서명하고, 없으면 디버그 키로 서명합니다.
키는 저장소에 올리지 마세요.

## 라이선스

- 엔진(LibreOffice): MPL-2.0 — [Converter-Core](https://github.com/Perdume/Converter-Core). 연결부에서 바꾼 부분은 `lokit/src/main/java/org/libreoffice/kit/`에 `[convert-engine]`으로 표시
- pyhwp: AGPL-3.0 — 앱을 배포할 때 소스(이 저장소)를 함께 공개해야 합니다
- PdfBox-Android: Apache-2.0, Chaquopy: MIT
