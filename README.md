# 문서 변환기 (HWP · PPT · PDF)

한글(HWP), 파워포인트(PPT/PPTX), PDF를 서로 변환하는 웹서비스입니다.
**업로드 → 변환 → 다운로드** 후 파일은 서버에서 완전히 삭제됩니다.

## 지원 변환

| 입력 \ 출력 | PDF | PPTX | 한글(HWPX) | 워드(DOCX) |
|---|---|---|---|---|
| **HWP** | ✅ | ✅ | — | ✅ |
| **PPT / PPTX** | ✅ | — | ✅ | ✅ |
| **PDF** | — | ✅ | ✅ | ✅ |

- **HWP → DOCX**: 한컴오피스가 없어도 MS 워드·구글 문서(Docs)에서 열고 편집할 수
  있습니다. 문서를 해석해 변환하므로 복잡한 서식은 일부 달라질 수 있습니다.
- HWP → PDF는 문서를 해석해 변환하므로 원본 서식과 일부 차이가 있을 수 있습니다.
- PDF/PPT → 다른 형식 변환은 **페이지를 고해상도 이미지로 배치**하는 방식이라
  화면 모양은 원본과 동일하지만 텍스트 편집은 제한됩니다.
- 한글 출력은 HWPX 형식(한글 2014 이상에서 열림)으로 저장됩니다.
- 모든 변환은 서버 내부에서만 처리되며 **외부 API로 파일을 전송하지 않습니다.**

## 보안 설계

1. **변환 후 파일 삭제**
   - 업로드 원본: 변환이 끝나는 즉시 삭제
   - 변환 결과물: 1회 다운로드 직후 즉시 삭제, 미다운로드 시 10분 뒤 자동 삭제
   - 삭제 시 파일을 0으로 덮어쓴 뒤 제거 (복구 방지 최선 노력)
   - 서버 재시작 시 잔여 파일 전체 정리
2. **업로드 검증**
   - 확장자가 아닌 **매직 바이트(파일 내용)** 로 실제 형식 검증 → 확장자 위조 차단
   - 용량 제한(50MB), 페이지 수 제한, 빈 파일 거부
   - 파일은 무작위 이름의 격리 폴더에 저장 — 원본 파일명은 디스크에 사용하지 않음
3. **접근 통제**
   - 다운로드는 추측 불가능한 1회용 토큰(43자 무작위)으로만 가능
   - IP당 분당 10회 레이트리밋, 동시 변환 2건 제한, 변환 타임아웃 180초
4. **웹 보안 헤더**
   - CSP, X-Frame-Options, nosniff, no-referrer, API 응답 no-store
   - API 문서(/docs) 비공개, 디렉터리 목록 노출 없음

## 실행 방법

### Render 원클릭 배포 (무료)

[![Deploy to Render](https://render.com/images/deploy-to-render-button.svg)](https://render.com/deploy?repo=https://github.com/Perdume/Convert)

1. 위 버튼 클릭 → GitHub 계정으로 Render 로그인
2. 서비스 이름 확인 후 **Apply** → 빌드가 끝나면 `https://<이름>.onrender.com` 주소로 접속

> 무료 플랜은 15분간 요청이 없으면 잠들었다가 첫 접속 시 30초~1분 정도 걸려 깨어납니다.

### Windows (로컬)

사전 설치: [Python 3.12+](https://www.python.org/downloads/), [LibreOffice](https://www.libreoffice.org/download/)

```bat
run.bat
```

브라우저에서 http://127.0.0.1:8000 접속.

### Docker (서버 배포 권장)

```bash
docker build -t converter .
docker run -p 8000:8000 converter
```

> 실서비스로 공개할 때는 반드시 리버스 프록시(nginx, Caddy 등) 뒤에서
> **HTTPS**로 서비스하세요. 전송 구간 암호화까지 되어야 보안이 완성됩니다.

## 환경 변수

| 변수 | 기본값 | 설명 |
|---|---|---|
| `SOFFICE_PATH` | 자동 탐지 | LibreOffice 실행 파일 경로 |
| `CONVERT_DATA_DIR` | `./data` | 임시 작업 폴더 (자동 정리됨) |
| `ENGINE_SHARED_SECRET` | 없음 | 값을 주면 엔진 모드로 동작 (아래 참고) |

### 엔진 모드

다른 서비스가 서버끼리 호출하는 변환 엔진으로만 쓸 때 켭니다.

- `ENGINE_SHARED_SECRET`에 길고 무작위인 값을 넣습니다.
- 변환(`/api/convert`)과 다운로드(`/api/download/{token}`)는 `X-Engine-Secret` 헤더가 그 값과 같은 요청만 받습니다. 다르면 401입니다.
- IP당 레이트리밋은 적용하지 않습니다. 모든 요청이 호출하는 서비스 한 곳에서 오기 때문입니다. 사용량 제한은 호출하는 쪽에서 합니다.
- 웹 화면(`/`)은 내지 않고 상태 확인용 JSON만 돌려줍니다.
- 값을 비워 두면 지금까지와 똑같이 동작합니다.

## 기술 구성

- **FastAPI + Uvicorn** — 웹 서버
- **LibreOffice (headless)** — PPT/ODT → PDF 변환
- **pyhwp** — HWP 5.0 문서 해석 (HWP → ODT)
- **PyMuPDF + python-pptx** — PDF → PPTX (페이지 이미지 배치)
- **python-hwpx** — HWPX 문서 생성 (한컴오피스 불필요)


## 편의 기능 (v1.1)

- **서버 API**: `GET /api/info`(버전·준비 상태·지원 변환표), 요청 과다 시 `Retry-After` 헤더, 지원하지 않는 변환 조합에 대한 친절한 오류 메시지.
- **웹 UI**: 업로드 진행률, 마지막으로 고른 변환 형식 기억, `Ctrl+V` 붙여넣기, 429 발생 시 자동 대기 후 재시도, 다크 모드, 모바일 레이아웃.
- **안드로이드 앱** (`android/`): 여러 파일 한꺼번에 변환, 카카오톡·메일 "공유 → 문서 변환기", 내용으로 형식 판별(확장자 없는 파일 OK), 결과를 `다운로드/문서변환기`에 저장 후 열기·공유.

## 안드로이드 앱 (APK)

`android/` 폴더의 앱은 **서버 없이 휴대폰 안에서** 변환합니다. LibreOffice를 안드로이드용으로
줄여 빌드한 엔진(`mobile-engine/`)과 pyhwp를 앱에 넣었고, 인터넷 권한이 없습니다.

- 앱 설명·지원 변환표: [`android/README.md`](android/README.md)
- 엔진 빌드 방법·LibreOffice에서 바꾼 부분: [`mobile-engine/README.md`](mobile-engine/README.md)
- GitHub에서 빌드: `android/ci/build-engine-apk.yml`을 `.github/workflows/`로 옮긴 뒤 Actions → "Build APK with LibreOffice engine". 완성된 APK는 Releases에 올라갑니다.

앱에 들어가는 pyhwp는 AGPL-3.0, LibreOffice는 MPL-2.0입니다 (이 저장소의 코드는 MIT).
