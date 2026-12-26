from app import market_catalog, mt5_feed
from app.config import settings


def test_live_catalog_merges_broker_inventory_without_changing_cloud_price_provider(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(settings, "twelve_data_api_key", "")
    monkeypatch.setattr(
        market_catalog,
        "_fetch_json",
        lambda url: {
            "symbols": [{
                "symbol": "BTCUSDT",
                "status": "TRADING",
                "isSpotTradingAllowed": True,
                "baseAsset": "BTC",
                "quoteAsset": "USDT",
            }]
        },
    )
    monkeypatch.setattr(mt5_feed, "get_catalog", lambda: [
        {
            "symbol": "XAUUSD",
            "display_symbol": "GOLD.a",
            "broker_symbol": "GOLD.a",
            "market": "commodities",
            "provider": "AMARKETS_MT5",
            "analysis_supported": True,
            "trade_status": "full",
            "visible": True,
            "selected": True,
            "catalog_complete": True,
        },
        {
            "symbol": "EURUSD.a",
            "display_symbol": "EURUSD.a",
            "market": "forex",
            "provider": "AMARKETS_MT5",
            "analysis_supported": False,
            "trade_status": "full",
            "visible": True,
            "selected": True,
            "catalog_complete": True,
        },
    ])
    market_catalog.clear_catalog_cache()
    result = market_catalog.get_market_catalog(force_refresh=True)
    items = {item["symbol"]: item for item in result["items"]}

    assert result["mode"] == "LIVE"
    assert items["BTCUSDT"]["provider"] == "BINANCE_PUBLIC"
    assert items["XAUUSD"]["provider"] == "YAHOO_FINANCE_FUTURES_PROXY"
    assert items["XAUUSD"]["broker_symbol"] == "GOLD.a"
    assert items["XAUUSD"]["analysis_supported"] is True
    assert items["EURUSD.a"]["provider"] == "AMARKETS_MT5_CATALOG_ONLY"
    assert items["EURUSD.a"]["analysis_supported"] is False
    assert items["EURUSD.a"]["paper_supported"] is False
    assert any("فهرست نمادهای ترمینال AMarkets" in warning for warning in result["warnings"])
    market_catalog.clear_catalog_cache()
