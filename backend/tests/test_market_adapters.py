from app.market_data import adapter_for, provider_for, provider_policy_for
from app.config import settings


def test_adapter_registry_routes_each_market_family():
    assert adapter_for("BTCUSDT").provider_id == "BINANCE_PUBLIC"
    assert adapter_for("EURUSD").provider_id == "TWELVE_DATA"
    assert adapter_for("XAUUSD").provider_id == "BIQUOTE_CFD"
    assert adapter_for("US30").provider_id == "BIQUOTE_CFD"
    assert adapter_for("NAS100").provider_id == "BIQUOTE_CFD"
    assert adapter_for("USOIL").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"


def test_provider_policy_exposes_restrictions_without_claiming_rights(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "live")

    biquote = provider_policy_for("XAUUSD")
    assert biquote["usage_scope"] == "free_use_subject_to_provider_terms"
    assert biquote["commercial_redistribution"] is None

    yahoo = provider_policy_for("USOIL")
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



def test_twelve_data_daily_date_only_and_timestamp_formats(monkeypatch):
    from app import market_data
    from datetime import timezone

    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(settings, "twelve_data_api_key", "test-key")
    payload = {"values": [
        {"datetime": "2008-03-19", "open": "1.5", "high": "1.6",
         "low": "1.4", "close": "1.55", "volume": "0"},
        {"datetime": "2008-03-20 00:00:00", "open": "1.55", "high": "1.7",
         "low": "1.5", "close": "1.65", "volume": "0"},
        {"datetime": "2008-03-21T00:00:00Z", "open": "1.65", "high": "1.8",
         "low": "1.6", "close": "1.75", "volume": "0"},
    ]}
    monkeypatch.setattr(market_data, "_get_json", lambda _url: payload)

    rows = market_data._twelve_data_candles("EURUSD", "1d", 5000)

    assert len(rows) == 3
    assert rows[0].timestamp.isoformat() == "2008-03-19T00:00:00+00:00"
    assert all(row.timestamp.tzinfo == timezone.utc for row in rows)



def test_biquote_requests_are_clamped_to_documented_rolling_window(monkeypatch):
    from datetime import datetime, timedelta, timezone
    from app import market_data
    from app.models import Candle

    monkeypatch.setattr(settings, "market_data_mode", "live")
    market_data.clear_candle_cache()
    captured = {}

    def fake_biquote(symbol, timeframe, limit):
        captured.update(symbol=symbol, timeframe=timeframe, limit=limit)
        now = datetime.now(timezone.utc).replace(minute=0, second=0, microsecond=0)
        return [
            Candle(timestamp=now - timedelta(hours=limit - i),
                   open=100.0, high=102.0, low=99.0, close=101.0, volume=10.0)
            for i in range(limit)
        ]

    monkeypatch.setattr(market_data, "_biquote_candles", fake_biquote)
    rows = market_data.get_candles("XAUUSD", "1h", 250)

    assert captured == {"symbol": "XAUUSD", "timeframe": "1h", "limit": 168}
    assert len(rows) == 168
    market_data.clear_candle_cache()
