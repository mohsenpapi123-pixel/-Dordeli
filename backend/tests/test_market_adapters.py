from app.market_data import adapter_for, provider_for, provider_policy_for
from app.config import settings


def test_adapter_registry_routes_each_market_family():
    assert adapter_for("BTCUSDT").provider_id == "BINANCE_PUBLIC"
    assert adapter_for("EURUSD").provider_id == "TWELVE_DATA"
    assert adapter_for("XAUUSD").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"
    assert adapter_for("US30").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"
    assert adapter_for("NAS100").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"


def test_provider_policy_exposes_restrictions_without_claiming_rights(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "live")

    yahoo = provider_policy_for("XAUUSD")
    assert yahoo["usage_scope"] == "personal_use_restrictions"
    assert yahoo["commercial_redistribution"] is False

    twelve = provider_policy_for("EURUSD")
    assert twelve["usage_scope"] == "plan_dependent"
    assert twelve["commercial_redistribution"] is None

    binance = provider_policy_for("BTCUSDT")
    assert binance["usage_scope"] == "exchange_terms_apply"
    assert binance["commercial_redistribution"] is None


def test_demo_provider_policy_is_explicit(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "demo")
    policy = provider_policy_for("BTCUSDT")
    assert policy["provider_id"] == "SYNTHETIC_DEMO"
    assert policy["commercial_redistribution"] is False



def test_binance_history_paginates_and_returns_unique_chronological_rows(monkeypatch):
    from urllib.parse import urlparse, parse_qs
    from app import market_data

    calls = []

    def fake_get_json(url):
        params = parse_qs(urlparse(url).query)
        calls.append(params)
        end_time = int(params["endTime"][0]) if "endTime" in params else None
        if end_time is None:
            start = 1000
            count = 1000
        else:
            start = 900
            count = 100
        return [
            [i * 60_000, "100", "102", "99", "101", "10"]
            for i in range(start, start + count)
        ]

    monkeypatch.setattr(market_data, "_get_json", fake_get_json)
    rows = market_data._binance_candles("BTCUSDT", "1m", 1100)

    assert len(calls) == 2
    assert len(rows) == 1100
    assert rows[0].timestamp.timestamp() == 900 * 60
    assert rows[-1].timestamp.timestamp() == 1999 * 60
    assert all(rows[i].timestamp < rows[i + 1].timestamp for i in range(len(rows) - 1))


def test_binance_history_rejects_limits_above_safe_page_cap():
    import pytest
    from app.market_data import _binance_candles

    with pytest.raises(ValueError, match="between 50 and 5000"):
        _binance_candles("BTCUSDT", "1h", 5001)



def test_twelve_data_history_requests_up_to_5000_rows(monkeypatch):
    from urllib.parse import urlparse, parse_qs
    from datetime import datetime, timedelta, timezone
    from app import market_data

    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(settings, "twelve_data_api_key", "test-key")
    market_data.clear_candle_cache()
    captured = {}

    def fake_get_json(url):
        captured.update(parse_qs(urlparse(url).query))
        return {"values": [
            {"datetime": (datetime(2026, 1, 1, tzinfo=timezone.utc) + timedelta(hours=i)).strftime("%Y-%m-%d %H:%M:%S"),
             "open": "1.1", "high": "1.2", "low": "1.0", "close": "1.15", "volume": "10"}
            for i in range(5000)
        ]}

    monkeypatch.setattr(market_data, "_get_json", fake_get_json)
    rows = market_data.get_candles("EURUSD", "1h", 5000)

    assert captured["outputsize"] == ["5000"]
    assert len(rows) == 5000
