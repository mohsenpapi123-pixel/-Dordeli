import pytest
from datetime import datetime, timedelta, timezone

from app.market_data import assess_data_age
from app.models import Candle


def _candle(timestamp):
    return Candle(timestamp=timestamp, open=100.0, high=101.0, low=99.0,
                  close=100.0, volume=10.0)


def test_market_data_age_uses_candle_close_time_for_intraday():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(hours=1, minutes=15))
    result = assess_data_age(candle, "1h", "crypto", now=now)
    # The candle closed 15 minutes ago, not 75 minutes ago.
    assert result["data_age_seconds"] == 15 * 60
    assert result["freshness_status"] == "recent"


def test_market_data_age_flags_old_crypto_candle():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(hours=6))
    result = assess_data_age(candle, "1h", "crypto", now=now)
    assert result["freshness_status"] == "old"
    assert result["data_age_seconds"] == 5 * 60 * 60


def test_market_data_age_uses_broader_threshold_for_session_markets():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(hours=5))
    result = assess_data_age(candle, "1h", "forex", now=now)
    assert result["freshness_status"] == "recent"
    assert result["freshness_threshold_seconds"] == 8 * 60 * 60


def test_daily_market_data_age_does_not_add_fixed_24h_session():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(days=2))
    result = assess_data_age(candle, "1d", "indices", now=now)
    assert result["data_age_seconds"] == 2 * 24 * 60 * 60
    assert result["freshness_status"] == "recent"


def test_market_data_age_rejects_unknown_timeframe():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    with pytest.raises(ValueError, match="Unsupported timeframe"):
        assess_data_age(_candle(now), "3m", "crypto")



def test_biquote_open_market_uses_tight_intraday_freshness_thresholds():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(minutes=8))
    result = assess_data_age(
        candle, "5m", "indices", now=now,
        provider_id="BIQUOTE_CFD", market_state="open",
    )
    # The candle closed 3 minutes ago; open-session limit is 7 minutes.
    assert result["data_age_seconds"] == 3 * 60
    assert result["freshness_threshold_seconds"] == 7 * 60
    assert result["freshness_status"] == "recent"


def test_biquote_open_one_minute_data_expires_after_two_minutes():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(minutes=4))
    result = assess_data_age(
        candle, "1m", "indices", now=now,
        provider_id="BIQUOTE_CFD", market_state="open",
    )
    assert result["data_age_seconds"] == 3 * 60
    assert result["freshness_threshold_seconds"] == 120
    assert result["freshness_status"] == "old"


def test_biquote_closed_market_keeps_session_aware_general_thresholds():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    candle = _candle(now - timedelta(hours=5))
    result = assess_data_age(
        candle, "1h", "indices", now=now,
        provider_id="BIQUOTE_CFD", market_state="closed",
    )
    assert result["freshness_threshold_seconds"] == 8 * 60 * 60
    assert result["freshness_status"] == "recent"



def test_biquote_market_state_reads_provider_status_and_maps_index_symbol(monkeypatch):
    from app import market_data

    market_data._BIQUOTE_STATUS_CACHE.clear()
    seen = []
    def fake_get_json(url):
        seen.append(url)
        return {"marketState": "open", "stale": False, "quoteAgeSeconds": 12.2}
    monkeypatch.setattr(market_data, "_get_json", fake_get_json)
    result = market_data.get_biquote_market_state("NAS100")
    assert result["market_state"] == "open"
    assert result["quote_stale"] is False
    assert result["quote_age_seconds"] == 13
    assert result["provider_symbol"] == "USTEC"
    assert seen == ["https://biquote.io/api/USTEC"]


def test_biquote_market_state_distinguishes_closed_market(monkeypatch):
    from app import market_data

    market_data._BIQUOTE_STATUS_CACHE.clear()
    monkeypatch.setattr(
        market_data, "_get_json",
        lambda url: {"marketState": "closed", "stale": True, "quoteAgeSeconds": 7200},
    )
    result = market_data.get_biquote_market_state("XAUUSD")
    assert result["market_state"] == "closed"
    assert result["quote_stale"] is True
    assert result["quote_age_seconds"] == 7200


def test_biquote_market_state_fails_closed_on_unknown_provider_payload(monkeypatch):
    from app import market_data

    market_data._BIQUOTE_STATUS_CACHE.clear()
    monkeypatch.setattr(
        market_data, "_get_json",
        lambda url: {"marketState": "unknown", "stale": False, "quoteAgeSeconds": 1},
    )
    with pytest.raises(market_data.MarketDataUnavailable, match="unverified"):
        market_data.get_biquote_market_state("US30")


@pytest.mark.parametrize("symbol,market", [
    ("XAUUSD", "commodities"),
    ("US30", "indices"),
    ("NAS100", "indices"),
])
@pytest.mark.parametrize("timeframe,threshold", [
    ("1m", 120),
    ("5m", 7 * 60),
    ("15m", 20 * 60),
    ("1h", 3 * 3600),
    ("4h", 12 * 3600),
    ("1d", 36 * 3600),
])
def test_all_orbit_biquote_symbol_timeframe_pairs_have_open_session_limits(
    symbol, market, timeframe, threshold
):
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    duration = {"1m": 1, "5m": 5, "15m": 15, "1h": 60,
                "4h": 240, "1d": 0}[timeframe]
    candle = _candle(now - timedelta(minutes=duration, seconds=60))
    result = assess_data_age(
        candle, timeframe, market, now=now,
        provider_id="BIQUOTE_CFD", market_state="open",
    )
    assert result["freshness_threshold_seconds"] == threshold
    assert result["data_age_seconds"] == 60
    assert result["freshness_status"] == "recent"



def test_provider_json_retries_one_transient_network_failure(monkeypatch):
    from urllib.error import URLError
    from app import market_data

    calls = []
    class FakeResponse:
        def __enter__(self):
            return self
        def __exit__(self, *args):
            return False
        def read(self):
            return b'{"ok": true}'

    def flaky_urlopen(request, timeout):
        calls.append(request.full_url)
        if len(calls) == 1:
            raise URLError("temporary network reset")
        return FakeResponse()

    monkeypatch.setattr(market_data, "urlopen", flaky_urlopen)
    monkeypatch.setattr(market_data.time, "sleep", lambda seconds: None)
    assert market_data._get_json("https://example.test/market") == {"ok": True}
    assert len(calls) == 2


def test_provider_json_does_not_retry_permanent_http_client_errors(monkeypatch):
    from urllib.error import HTTPError
    from app import market_data

    calls = []
    def missing_urlopen(request, timeout):
        calls.append(request.full_url)
        raise HTTPError(request.full_url, 404, "not found", {}, None)

    monkeypatch.setattr(market_data, "urlopen", missing_urlopen)
    with pytest.raises(market_data.MarketDataUnavailable, match="HTTP 404"):
        market_data._get_json("https://example.test/missing")
    assert len(calls) == 1
