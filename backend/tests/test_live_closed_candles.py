from datetime import datetime, timezone

from app.market_data import _exclude_forming_intraday_candles
from app.models import Candle


def _candle(timestamp, value=1.0):
    return Candle(timestamp=timestamp, open=value, high=value + 1,
                  low=value - 1, close=value, volume=10)


def test_intraday_filter_excludes_currently_forming_bar_and_keeps_closed_bars():
    now = datetime(2026, 12, 20, 12, 37, tzinfo=timezone.utc)
    rows = [
        _candle(datetime(2026, 12, 20, 11, 45, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 12, 00, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 12, 15, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 12, 30, tzinfo=timezone.utc)),
    ]

    result = _exclude_forming_intraday_candles(rows, "15m", now=now)

    assert [item.timestamp for item in result] == [
        datetime(2026, 12, 20, 11, 45, tzinfo=timezone.utc),
        datetime(2026, 12, 20, 12, 00, tzinfo=timezone.utc),
        datetime(2026, 12, 20, 12, 15, tzinfo=timezone.utc),
    ]


def test_intraday_filter_keeps_exactly_closed_hourly_and_four_hour_bars():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    hourly = [
        _candle(datetime(2026, 12, 20, 10, 0, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 11, 0, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)),
    ]
    four_hour = [
        _candle(datetime(2026, 12, 20, 4, 0, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 8, 0, tzinfo=timezone.utc)),
        _candle(datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)),
    ]

    assert len(_exclude_forming_intraday_candles(hourly, "1h", now)) == 2
    assert len(_exclude_forming_intraday_candles(four_hour, "4h", now)) == 2


def test_intraday_filter_does_not_apply_fixed_utc_boundary_to_daily_bars():
    now = datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)
    daily = [_candle(datetime(2026, 12, 20, 0, 0, tzinfo=timezone.utc))]

    assert _exclude_forming_intraday_candles(daily, "1d", now) == daily
