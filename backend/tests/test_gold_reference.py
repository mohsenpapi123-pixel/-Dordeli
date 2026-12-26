from datetime import datetime, timezone

import pytest

from app import market_data
from app.market_data import MarketDataUnavailable


def test_gold_spot_reference_parses_delayed_quote_and_marks_reference_only(monkeypatch):
    market_data.clear_reference_price_cache()
    payload = {
        "symbols": [{
            "symbol": "XAU", "quote_currency": "USD", "unit": "troy_ounce",
            "contract_type": "spot", "price": "4321.50", "is_stale": False,
            "computed_at": "2026-12-20T12:00:00Z",
        }],
        "delayed_minutes": 15,
    }
    monkeypatch.setattr(market_data, "_get_json", lambda url: payload)
    result = market_data.get_gold_spot_reference()

    assert result["price"] == 4321.5
    assert result["symbol"] == "XAUUSD"
    assert result["delayed_minutes"] == 15
    assert result["is_reference_only"] is True
    assert result["source"] == "Goldprice.dev"
    assert result["attribution_url"] == "https://goldprice.dev"
    assert result["computed_at"] == datetime(2026, 12, 20, 12, 0, tzinfo=timezone.utc)


def test_gold_spot_reference_cache_avoids_repeated_provider_calls(monkeypatch):
    market_data.clear_reference_price_cache()
    calls = []
    payload = {
        "symbols": [{
            "symbol": "XAU", "quote_currency": "USD", "unit": "troy_ounce",
            "contract_type": "spot", "price": "4300.00", "is_stale": False,
            "computed_at": "2026-12-20T12:00:00+00:00",
        }],
        "delayed_minutes": 15,
    }

    def fake_get_json(url):
        calls.append(url)
        return payload

    monkeypatch.setattr(market_data, "_get_json", fake_get_json)
    first = market_data.get_gold_spot_reference()
    second = market_data.get_gold_spot_reference()

    assert first == second
    assert len(calls) == 1
    assert calls[0].startswith("https://api.goldprice.dev/v1/prices?")


def test_gold_spot_reference_rejects_invalid_price(monkeypatch):
    market_data.clear_reference_price_cache()
    monkeypatch.setattr(market_data, "_get_json", lambda url: {
        "symbols": [{
            "symbol": "XAU", "price": "NaN",
            "computed_at": "2026-12-20T12:00:00Z",
        }],
    })
    with pytest.raises(MarketDataUnavailable, match="response invalid"):
        market_data.get_gold_spot_reference()
    market_data.clear_reference_price_cache()
