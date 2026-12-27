import asyncio
import httpx

from app import ai_explanation
from app.config import settings


def test_explanation_is_disabled_without_api_key(monkeypatch):
    monkeypatch.setattr(settings, "groq_api_key", "")
    result = asyncio.run(ai_explanation.explain_signal({"action": "buy"}))
    assert result == {"status": "disabled", "provider": None, "explanation": None}


def test_groq_explains_facts_without_changing_signal(monkeypatch):
    monkeypatch.setattr(settings, "groq_api_key", "test-secret")
    monkeypatch.setattr(settings, "groq_model", "openai/gpt-oss-20b")

    class FakeResponse:
        def raise_for_status(self):
            pass

        def json(self):
            return {"choices": [{"message": {"content": "تحلیل فارسی آزمایشی"}}]}

    class FakeClient:
        def __init__(self, *args, **kwargs):
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, *args):
            pass

        async def post(self, url, headers, json):
            assert url == "https://api.groq.com/openai/v1/chat/completions"
            assert json["max_completion_tokens"] >= 1000
            assert json["include_reasoning"] is False
            assert headers["Authorization"] == "Bearer test-secret"
            assert "'probability_up_pct': 63" in json["messages"][1]["content"]
            assert "'stop_loss': 1.08" in json["messages"][1]["content"]
            assert "'take_profit_1': 1.12" in json["messages"][1]["content"]
            system_prompt = json["messages"][0]["content"]
            assert "entire explanation in natural Persian" in system_prompt
            return FakeResponse()

    monkeypatch.setattr(ai_explanation.httpx, "AsyncClient", FakeClient)
    result = asyncio.run(ai_explanation.explain_signal({
        "action": "buy", "probability_up_pct": 63, "probability_down_pct": 37,
        "entry": 1.10, "stop_loss": 1.08, "take_profit_1": 1.12,
        "signal_eligible": True, "freshness_status": "recent",
    }))
    assert result["status"] == "available"
    assert result["explanation"] == "تحلیل فارسی آزمایشی"


def test_groq_failure_degrades_gracefully(monkeypatch):
    monkeypatch.setattr(settings, "groq_api_key", "test-secret")

    class FakeClient:
        def __init__(self, *args, **kwargs):
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, *args):
            pass

        async def post(self, *args, **kwargs):
            raise httpx.TimeoutException("timeout")

    monkeypatch.setattr(ai_explanation.httpx, "AsyncClient", FakeClient)
    result = asyncio.run(ai_explanation.explain_signal({"action": "hold"}))
    assert result["status"] == "unavailable"
    assert result["error_code"] == "timeout"
    assert result["explanation"] is None
