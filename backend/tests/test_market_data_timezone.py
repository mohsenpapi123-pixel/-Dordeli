from datetime import timezone
from urllib.parse import parse_qs, urlparse

from app import market_data
from app.config import settings


def test_twelve_data_intraday_requests_utc_and_parses_utc_timestamps(monkeypatch):
    monkeypatch.setattr(settings, "twelve_data_api_key", "test-key")
    requested = {}

    def fake_get_json(url):
        requested["url"] = url
        return {
            "values": [{
                "datetime": "2026-12-20 12:00:00",
                "open": "1.1000",
                "high": "1.1010",
                "low": "1.0990",
                "close": "1.1005",
                "volume": "0",
            }]
        }

    monkeypatch.setattr(market_data, "_get_json", fake_get_json)

    candles = market_data._twelve_data_candles("EURUSD", "1h", 50)

    query = parse_qs(urlparse(requested["url"]).query)
    assert query["timezone"] == ["UTC"]
    assert query["symbol"] == ["EUR/USD"]
    assert len(candles) == 1
    assert candles[0].timestamp.tzinfo == timezone.utc
    assert candles[0].timestamp.isoformat() == "2026-12-20T12:00:00+00:00"
