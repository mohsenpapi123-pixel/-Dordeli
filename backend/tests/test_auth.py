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


def test_market_endpoints_require_bearer_token_when_configured(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "test-secret")
    monkeypatch.setattr(settings, "environment", "development")

    async def call_next(request):
        return JSONResponse({"ok": True})

    missing = asyncio.run(main.require_api_token(_request(), call_next))
    wrong = asyncio.run(main.require_api_token(_request(authorization="Bearer wrong"), call_next))
    valid = asyncio.run(main.require_api_token(_request(authorization="Bearer test-secret"), call_next))
    post_missing = asyncio.run(main.require_api_token(_request(method="POST"), call_next))
    post_valid = asyncio.run(main.require_api_token(
        _request(method="POST", authorization="Bearer test-secret"), call_next
    ))
    account_missing = asyncio.run(main.require_api_token(
        _request(path="/api/v1/mt5/account"), call_next
    ))
    account_valid = asyncio.run(main.require_api_token(
        _request(path="/api/v1/mt5/account", authorization="Bearer test-secret"), call_next
    ))
    health = asyncio.run(main.require_api_token(_request(path="/health"), call_next))
    assert missing.status_code == 401
    assert wrong.status_code == 401
    assert valid.status_code == 200
    assert post_missing.status_code == 401
    assert post_valid.status_code == 200
    assert account_missing.status_code == 401
    assert account_valid.status_code == 200
    assert health.status_code == 200


def test_production_fails_closed_when_token_is_missing(monkeypatch):
    monkeypatch.setattr(settings, "api_token", "")
    monkeypatch.setattr(settings, "environment", "production")

    async def call_next(request):
        return JSONResponse({"ok": True})

    response = asyncio.run(main.require_api_token(_request(), call_next))
    assert response.status_code == 503
    assert response.body == b'{"detail":"API authentication is not configured"}'
