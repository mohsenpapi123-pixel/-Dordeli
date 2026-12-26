from app.market_catalog import get_market_catalog
from app.config import settings


def test_amarkets_mt5_catalog_only_lists_supported_broker_symbols(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "amarkets_mt5")
    result = get_market_catalog(force_refresh=True)
    assert result["mode"] == "AMARKETS_MT5"
    assert {item["symbol"] for item in result["items"]} == {"XAUUSD", "US30", "NAS100"}
    assert all(item["provider"] == "AMARKETS_MT5" for item in result["items"])
    assert all(item["analysis_supported"] for item in result["items"])
    assert all(not item["paper_supported"] for item in result["items"])


def test_amarkets_catalog_prefers_fresh_terminal_instruments(monkeypatch):
    from app import mt5_feed
    from datetime import datetime, timezone
    monkeypatch.setattr(settings, "market_data_mode", "amarkets_mt5")
    mt5_feed.clear()
    payload = {
        "provider": "AMARKETS_MT5", "server": "AMarkets-Demo",
        "received_at": datetime.now(timezone.utc).isoformat(),
        "instruments": [{"symbol": "EURUSD.a", "market": "forex"}],
        "markets": {"XAUUSD": {"broker_symbol": "GOLD.a", "tick": {
            "bid": 4300.0, "ask": 4300.2, "time": datetime.now(timezone.utc).isoformat()
        }, "candles": {}}},
    }
    mt5_feed.ingest(payload)
    result = get_market_catalog(force_refresh=True)
    assert [item["symbol"] for item in result["items"]] == ["EURUSD.a", "XAUUSD"]
    assert result["items"][0]["analysis_supported"] is False
    # The canonical analysis row must retain the exact broker symbol mapping.
    assert result["items"][1]["analysis_supported"] is True
    assert result["items"][1]["broker_symbol"] == "GOLD.a"
    assert result["items"][1]["status"] == "analysis_mapping"
    mt5_feed.clear()


def test_mt5_catalog_market_classification_uses_currency_metadata_when_path_is_missing():
    from app.mt5_feed import _classify_catalog_market

    assert _classify_catalog_market({
        "symbol": "EURUSD.a", "market": "other",
        "base_asset": "EUR", "quote_asset": "USD",
    }) == "forex"
    assert _classify_catalog_market({
        "symbol": "GOLD.a", "market": "other",
        "base_asset": "XAU", "quote_asset": "USD",
    }) == "commodities"
    assert _classify_catalog_market({
        "symbol": "BTCUSD", "market": "other",
        "description": "Bitcoin against US Dollar",
    }) == "crypto"
    assert _classify_catalog_market({
        "symbol": "US500", "market": "other",
        "path": "Indices\\US Shares",
    }) == "indices"
