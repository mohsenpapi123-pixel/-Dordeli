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
