"""서비스 설정. 파일 보관·용량·동시성 한도는 전부 여기서 조정한다."""
import os
import shutil
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = Path(os.environ.get("CONVERT_DATA_DIR", str(BASE_DIR / "data")))
JOBS_DIR = DATA_DIR / "jobs"
STATIC_DIR = BASE_DIR / "static"

MAX_UPLOAD_BYTES = 50 * 1024 * 1024      # 업로드 최대 50MB
MAX_PDF_PAGES = 300                       # 이미지 변환 시 페이지 상한 (DoS 방지)
JOB_TTL_SECONDS = 600                     # 미다운로드 결과물 최대 보관 시간
SWEEP_INTERVAL_SECONDS = 30
CONVERT_TIMEOUT_SECONDS = 180
MAX_CONCURRENT_CONVERSIONS = int(os.environ.get("MAX_CONCURRENT_CONVERSIONS", "2"))
RATE_LIMIT_MAX = 10                       # IP당 분당 변환 요청 수
RATE_LIMIT_WINDOW = 60

APP_VERSION = "1.1.0"

# 엔진 모드: 값이 있으면 이 서버는 다른 서비스(커넥터)가 서버끼리 호출하는 변환 엔진으로만 돈다.
# 변환·다운로드 API는 X-Engine-Secret 헤더가 이 값과 같은 요청만 받고, IP 레이트리밋은 적용하지 않는다
# (모든 요청이 호출하는 서비스 한 곳에서 오기 때문). 비워 두면 지금까지와 똑같이 동작한다.
ENGINE_SHARED_SECRET = os.environ.get("ENGINE_SHARED_SECRET") or None

# 입력 형식별로 변환 가능한 출력 형식. 웹 화면과 안드로이드 앱은 /api/info로
# 이 표를 받아 선택지를 그리므로, 변환 경로를 추가할 때는 여기만 고치면 된다.
CONVERSIONS: dict[str, tuple[str, ...]] = {
    "hwp":  ("pdf", "pptx", "docx"),
    "ppt":  ("pdf", "hwpx", "docx"),
    "pptx": ("pdf", "hwpx", "docx"),
    "pdf":  ("pptx", "hwpx", "docx"),
}
INPUT_FORMATS = set(CONVERSIONS)
OUTPUT_FORMATS = {t for targets in CONVERSIONS.values() for t in targets}


def _find_soffice() -> str | None:
    candidates = [os.environ.get("SOFFICE_PATH")]
    candidates += [
        r"C:\Program Files\LibreOffice\program\soffice.exe",
        r"C:\Program Files (x86)\LibreOffice\program\soffice.exe",
        "/usr/bin/soffice",
        "/usr/bin/libreoffice",
        "/opt/libreoffice/program/soffice",
    ]
    for c in candidates:
        if c and Path(c).exists():
            return c
    return shutil.which("soffice")


SOFFICE = _find_soffice()
