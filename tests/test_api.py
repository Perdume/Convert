"""API 동작 테스트.

실행: pip install pytest httpx && pytest -q
LibreOffice가 없는 환경에서는 LibreOffice가 필요한 변환 테스트만 건너뛴다.
"""
import io
import os
import tempfile

import pytest

os.environ.setdefault("CONVERT_DATA_DIR", tempfile.mkdtemp(prefix="convert-test-"))

import pymupdf as fitz  # noqa: E402
from fastapi.testclient import TestClient  # noqa: E402
from pptx import Presentation  # noqa: E402
from pptx.util import Inches  # noqa: E402

from app import config, main  # noqa: E402

needs_soffice = pytest.mark.skipif(config.SOFFICE is None, reason="LibreOffice 미설치")


@pytest.fixture()
def client():
    main.rate_limiter._hits.clear()
    with TestClient(main.app) as c:
        yield c


def make_pdf(pages: int = 2) -> bytes:
    doc = fitz.open()
    for i in range(pages):
        page = doc.new_page(width=595, height=842)
        page.insert_text((72, 100), f"Page {i + 1}", fontsize=24)
    data = doc.tobytes()
    doc.close()
    return data


def make_pptx() -> bytes:
    pres = Presentation()
    slide = pres.slides.add_slide(pres.slide_layouts[5])
    slide.shapes.title.text = "Hello"
    slide.shapes.add_textbox(Inches(1), Inches(2), Inches(4), Inches(1)).text = "test"
    buf = io.BytesIO()
    pres.save(buf)
    return buf.getvalue()


def test_info_lists_conversions(client):
    r = client.get("/api/info")
    assert r.status_code == 200
    body = r.json()
    assert body["service"] == "convert"
    assert body["max_upload_mb"] == 50
    assert body["conversions"]["pdf"] == ["pptx", "hwpx", "docx"]
    assert set(body["conversions"]) == {"hwp", "ppt", "pptx", "pdf"}
    assert r.headers["cache-control"] == "no-store"


def test_rejects_unsupported_pair_before_converting(client):
    r = client.post("/api/convert", data={"target": "pdf"},
                    files={"file": ("a.pdf", make_pdf(), "application/pdf")})
    assert r.status_code == 400
    assert "PPTX, HWPX, DOCX" in r.json()["detail"]


def test_rejects_extension_mismatch(client):
    r = client.post("/api/convert", data={"target": "pptx"},
                    files={"file": ("a.pdf", make_pptx(), "application/pdf")})
    assert r.status_code == 400


def test_rate_limit_sends_retry_after(client):
    for _ in range(config.RATE_LIMIT_MAX):
        client.post("/api/convert", data={"target": "pdf"},
                    files={"file": ("a.txt", b"x", "text/plain")})
    r = client.post("/api/convert", data={"target": "pdf"},
                    files={"file": ("a.txt", b"x", "text/plain")})
    assert r.status_code == 429
    wait = int(r.headers["retry-after"])
    assert 1 <= wait <= config.RATE_LIMIT_WINDOW


def test_pdf_to_pptx_and_one_time_download(client):
    r = client.post("/api/convert", data={"target": "pptx"},
                    files={"file": ("보고서.pdf", make_pdf(3), "application/pdf")})
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["filename"] == "보고서.pptx"

    d = client.get(f"/api/download/{body['token']}")
    assert d.status_code == 200
    assert len(Presentation(io.BytesIO(d.content)).slides) == 3

    # 1회용 토큰: 두 번째 다운로드는 불가
    assert client.get(f"/api/download/{body['token']}").status_code == 404


@needs_soffice
def test_pptx_to_pdf(client):
    r = client.post("/api/convert", data={"target": "pdf"},
                    files={"file": ("slides.pptx", make_pptx(), "application/octet-stream")})
    assert r.status_code == 200, r.text
    d = client.get(f"/api/download/{r.json()['token']}")
    assert d.content.startswith(b"%PDF-")


# ---------- 엔진 모드 (ENGINE_SHARED_SECRET) ----------

SECRET = "s3cret"
AUTH = {"X-Engine-Secret": SECRET}


@pytest.fixture()
def engine(client, monkeypatch):
    monkeypatch.setattr(config, "ENGINE_SHARED_SECRET", SECRET, raising=False)
    return client


def test_engine_mode_rejects_missing_or_wrong_secret(engine):
    r = engine.post("/api/convert", data={"target": "pptx"},
                    files={"file": ("a.pdf", make_pdf(), "application/pdf")})
    assert r.status_code == 401
    r = engine.post("/api/convert", data={"target": "pptx"},
                    files={"file": ("a.pdf", make_pdf(), "application/pdf")},
                    headers={"X-Engine-Secret": "wrong"})
    assert r.status_code == 401


def test_engine_mode_skips_ip_rate_limit(engine):
    # 모든 요청이 커넥터 한 곳에서 오므로 IP 제한을 걸면 서비스 전체가 막힌다
    for _ in range(config.RATE_LIMIT_MAX + 1):
        r = engine.post("/api/convert", data={"target": "pdf"},
                        files={"file": ("a.txt", b"x", "text/plain")}, headers=AUTH)
        assert r.status_code == 400


def test_engine_mode_download_requires_secret(engine):
    r = engine.post("/api/convert", data={"target": "pptx"},
                    files={"file": ("a.pdf", make_pdf(1), "application/pdf")}, headers=AUTH)
    assert r.status_code == 200, r.text
    token = r.json()["token"]

    # 비밀 없는 요청은 거부되고, 1회용 다운로드를 써 버리지도 않는다
    assert engine.get(f"/api/download/{token}").status_code == 401
    assert engine.get(f"/api/download/{token}", headers=AUTH).status_code == 200


def test_engine_mode_root_is_json(engine):
    r = engine.get("/")
    assert r.status_code == 200
    assert r.json() == {"service": "convert", "mode": "engine"}


def test_info_reports_mode(client, monkeypatch):
    assert client.get("/api/info").json()["mode"] == "web"
    monkeypatch.setattr(config, "ENGINE_SHARED_SECRET", SECRET, raising=False)
    assert client.get("/api/info").json()["mode"] == "engine"


def test_web_mode_root_serves_the_page(client):
    r = client.get("/")
    assert r.status_code == 200
    assert "text/html" in r.headers["content-type"]
