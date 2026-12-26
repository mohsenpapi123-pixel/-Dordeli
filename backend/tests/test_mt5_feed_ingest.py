from datetime import datetime, timedelta, timezone
import hashlib

from app import mt5_feed


def _payload(rows):
    now = datetime.now(timezone.utc)
    return {
        "provider": "AMARKETS_MT5",
        "received_at": now.isoformat(),
        "server": "AMarkets-Demo",
        "account_fingerprint": hashlib.sha256(b"test-account").hexdigest(),
        "markets": {
            "XAUUSD": {
                "broker_symbol": "GOLD.a",
                "tick": {"bid": 2000.0, "ask": 2000.2, "time": now.isoformat()},
                "candles": {"1m": rows},
            }
        },
    }


def _candle(stamp, close):
    return {
        "timestamp": stamp.isoformat(),
        "open": close - 0.1,
        "high": close + 0.2,
        "low": close - 0.2,
        "close": close,
        "volume": 10,
    }


def test_mt5_ingest_sorts_candles_and_keeps_latest_duplicate():
    mt5_feed.clear()
    now = datetime.now(timezone.utc).replace(second=0, microsecond=0) - timedelta(minutes=2)
    rows = [
        _candle(now - timedelta(minutes=index), 2000 + index)
        for index in range(50)
    ]
    duplicate_time = now - timedelta(minutes=10)
    rows.extend([
        _candle(duplicate_time, 2100.0),
        _candle(duplicate_time, 2101.0),
    ])
    ordered_rows = list(reversed(rows))
    ordered_rows.append(_candle(duplicate_time, 2101.0))
    result = mt5_feed.ingest(_payload(ordered_rows))
    candles = mt5_feed.get_candles("XAUUSD", "1m", 500)

    stamps = [item.timestamp for item in candles]
    assert result["accepted_symbols"] == ["XAUUSD"]
    assert stamps == sorted(stamps)
    assert len(stamps) == len(set(stamps))
    selected = next(item for item in candles if item.timestamp == duplicate_time)
    assert selected.close == 2101.0
    mt5_feed.clear()
