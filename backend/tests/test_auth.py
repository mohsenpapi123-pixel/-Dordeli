import asyncio
from types import SimpleNamespace
from fastapi.responses import JSONResponse

from app import main
from app.config import settings


def _request(path="/api/v1/markets", authorization="", method="GET"):
    return SimpleNamespace(
        url=SimpleNamespace(path=path),
        method=method,
        headers={"authorization": authorization},
    )


def test_public_read_only_analysis_does_not_require_app_token(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "private-test-secret")
    monkeypatch.setattr(settings, "environment", "production")

    async def call_next(request):
        return JSONResponse({"ok": True})

    for path in (
        "/api/v1/markets",
        "/api/v1/market-status/XAUUSD",
        "/api/v1/candles/XAUUSD",
        "/api/v1/signals/XAUUSD",
    ):
        response = asyncio.run(main.require_api_token(_request(path=path), call_next))
        assert response.status_code == 200


def test_private_endpoints_still_require_bearer_token(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "private-test-secret")
    monkeypatch.setattr(settings, "environment", "development")

    async def call_next(request):
        return JSONResponse({"ok": True})

    missing = asyncio.run(main.require_api_token(
        _request(path="/api/v1/mt5/account"), call_next
    ))
    wrong = asyncio.run(main.require_api_token(
        _request(path="/api/v1/mt5/account", authorization="Bearer wrong"), call_next
    ))
    valid = asyncio.run(main.require_api_token(
        _request(path="/api/v1/mt5/account", authorization="Bearer private-test-secret"), call_next
    ))
    explanation = asyncio.run(main.require_api_token(
        _request(path="/api/v1/signals/XAUUSD/explanation"), call_next
    ))
    assert missing.status_code == 401
    assert wrong.status_code == 401
    assert valid.status_code == 200
    assert explanation.status_code == 401


def test_production_without_token_keeps_analysis_public_but_fails_private_closed(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "")
    monkeypatch.setattr(settings, "environment", "production")

    async def call_next(request):
        return JSONResponse({"ok": True})

    public = asyncio.run(main.require_api_token(_request(path="/api/v1/signals/XAUUSD"), call_next))
    private = asyncio.run(main.require_api_token(_request(path="/api/v1/mt5/account"), call_next))
    assert public.status_code == 200
    assert private.status_code == 503


def test_health_reports_public_analysis_and_private_auth_separately(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "private-test-secret")
    monkeypatch.setattr(settings, "environment", "production")
    response = main.health()
    assert response["auth_required"] is False
    assert response["private_auth_required"] is True


def test_non_get_requests_are_never_public(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "private-test-secret")
    monkeypatch.setattr(settings, "environment", "development")

    async def call_next(request):
        return JSONResponse({"ok": True})

    response = asyncio.run(main.require_api_token(
        _request(path="/api/v1/markets", method="POST"), call_next
    ))
    assert response.status_code == 401
