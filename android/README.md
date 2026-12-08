# 문서 변환기 — 안드로이드 앱 (APK)

서버 없이 **휴대폰 안에서** 한글·워드·파워포인트·PDF를 변환하는 앱입니다.
변환 엔진으로 LibreOffice를 안드로이드용으로 줄여서 빌드해 넣었고(`mobile-engine/`),
HWP는 서버와 같은 pyhwp로 읽습니다. 인터넷 권한이 없어 파일이 밖으로 나가지 않습니다.

## 할 수 있는 변환

| 원본 \ 결과 | PDF | 워드(DOCX) | 파워포인트(PPTX) | 한글(HWPX) | 이미지(ZIP) | 텍스트 |
|---|---|---|---|---|---|---|
| 한글(HWP) | ✅ | ✅ 편집 가능 | 🖼 | 🖼 | ✅ | ✅ |
| 워드·ODT·RTF·TXT | ✅ | ✅ 편집 가능 | 🖼 | 🖼 | ✅ | ✅ |
| 파워포인트(PPT·PPTX·ODP) | ✅ | 🖼 | ✅ 편집 가능 | 🖼 | ✅ | — |
| PDF | — | 🖼 | 🖼 | 🖼 | ✅ | ✅ |
| 사진(JPG·PNG) | ✅ | 🖼 | 🖼 | 🖼 | ✅ | — |

🖼 = 페이지를 그림으로 배치 (모양은 같고 글자 편집은 안 됨, 서버와 같은 방식)

- 암호 걸린 PDF·워드·파워포인트: 변환할 때 비밀번호를 물어봅니다.
- 여러 파일을 한 번에 고를 수 있고, 카카오톡·메일에서 **공유 → 문서 변환기**로 보낼 수 있습니다.
- 결과는 **다운로드/문서변환기** 폴더에 저장되고, 바로 열기·공유할 수 있습니다.
- 엑셀(스프레드시트)은 엔진을 작게 만들려고 뺐습니다.

## 구조

```
android/
  app/     화면(MainActivity), 변환 순서(Converter), 엔진 서비스(EngineService, 별도 프로세스 :engine)
           src/main/python/convert_py.py — HWP→ODT, 페이지 이미지→PPTX/DOCX/HWPX (Chaquopy)
           wheels/ — pyhwp (PyPI에 소스 묶음만 있어 미리 만든 wheel)
  lokit/   LibreOfficeKit 연결부 (org.libreoffice.kit, LoEngine)
           jniLibs/·assets/ 는 엔진 빌드 결과로 채워짐 (저장소에는 없음)
mobile-engine/  LibreOffice 안드로이드 빌드 설정·변형·패키징 스크립트
```

엔진은 별도 프로세스에서 돌아서, 어떤 문서 때문에 LibreOffice가 멈춰도 화면은 살아 있고
"엔진이 멈췄다"는 안내 후 다음 파일로 넘어갑니다.

## APK 만들기

엔진(LibreOffice)을 넣으려면 LibreOffice를 한 번 빌드해야 합니다 → [`mobile-engine/README.md`](../mobile-engine/README.md)

```bash
mobile-engine/build.sh              # 엔진 빌드 + APK
mobile-engine/build.sh --apk-only   # 엔진은 그대로 두고 앱만 다시
```

결과: `android/app/build/outputs/apk/release/app-release.apk`

엔진 없이 앱만 빌드할 수도 있습니다(`cd android && ./gradlew assembleDebug`). 이때 앱은
"문서 엔진 없이 빌드되었다"고 안내하고 PDF·사진 변환만 합니다.

릴리스 서명: `android/keystore.properties`(storeFile, storePassword, keyAlias, keyPassword)
또는 환경 변수 `KEYSTORE_FILE` 등을 두면 그 키로 서명하고, 없으면 디버그 키로 서명합니다.
키는 저장소에 올리지 마세요.

## 라이선스

- LibreOffice: MPL-2.0 — 바꾼 부분은 `mobile-engine/lo_mods.py`, `lokit/src/main/java/org/libreoffice/kit/`(표시: `[convert-engine]`)
- pyhwp: AGPL-3.0 — 앱을 배포할 때 소스(이 저장소)를 함께 공개해야 합니다
- PdfBox-Android: Apache-2.0, Chaquopy: MIT
