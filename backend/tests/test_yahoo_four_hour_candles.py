from datetime import datetime, timedelta, timezone

from app.market_data import _aggregate_hourly_to_four_hour_candles
from app.models import Candle


def _hourly_candle(timestamp, value):
    return Candle(timestamp=timestamp, open=value, high=value + 2,
                  low=value - 1, close=value + 1, volume=value * 10)


def test_four_hour_aggregation_uses_utc_boundaries_and_complete_buckets():
    start = datetime(2026, 12, 20, 0, tzinfo=timezone.utc)
    rows = []
    # Three complete 4h buckets; deliberately reverse source order.
    for bucket in range(3):
        for hour in range(4):
            value = 100 + bucket * 10 + hour
            rows.append(_hourly_candle(start + timedelta(hours=bucket * 4 + hour), value))
    rows.reverse()

    result = _aggregate_hourly_to_four_hour_candles(
        rows, now=datetime(2026, 12, 20, 16, 30, tzinfo=timezone.utc)
    )

    assert len(result) == 3
    assert [item.timestamp for item in result] == [
        start, start + timedelta(hours=4), start + timedelta(hours=8)
    ]
    first = result[0]
    assert first.open == 100
    assert first.high == 105
    assert first.low == 99
    assert first.close == 104
    assert first.volume == sum((100 + hour) * 10 for hour in range(4))


def test_four_hour_aggregation_drops_incomplete_and_missing_hour_buckets():
    start = datetime(2026, 12, 20, 0, tzinfo=timezone.utc)
    rows = []
    # A missing 02:00 bar invalidates the first bucket.
    for hour in (0, 1, 3):
        rows.append(_hourly_candle(start + timedelta(hours=hour), 100 + hour))
    # A complete bucket at 04:00 should be retained.
    for hour in range(4, 8):
        rows.append(_hourly_candle(start + timedelta(hours=hour), 100 + hour))
    # A completed bucket with only three hours must be discarded.
    for hour in range(8, 11):
        rows.append(_hourly_candle(start + timedelta(hours=hour), 100 + hour))
    # Even a complete-looking current bucket is not yet closed.
    for hour in range(12, 16):
        rows.append(_hourly_candle(start + timedelta(hours=hour), 100 + hour))

    result = _aggregate_hourly_to_four_hour_candles(
        rows, now=datetime(2026, 12, 20, 15, 30, tzinfo=timezone.utc)
    )

    assert len(result) == 1
    assert result[0].timestamp == start + timedelta(hours=4)
