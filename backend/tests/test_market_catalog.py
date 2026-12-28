from app import market_catalog
from app.config import settings


def test_live_catalog_does_not_merge_mt5_inventory(monkeypatch):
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
    market_catalog.clear_catalog_cache()
    result = market_catalog.get_market_catalog(force_refresh=True)
    items = {item["symbol"]: item for item in result["items"]}

    assert result["mode"] == "LIVE"
    assert items["BTCUSDT"]["provider"] == "BINANCE_PUBLIC"
    assert items["XAUUSD"]["provider"] == "BIQUOTE_CFD"
    assert items["US30"]["provider"] == "BIQUOTE_CFD"
    assert items["NAS100"]["provider"] == "BIQUOTE_CFD"
    assert items["XAUUSD"]["analysis_supported"] is True
    assert items["EURUSD"]["provider"] == "TWELVE_DATA"
    assert items["EURUSD"]["analysis_supported"] is False
    assert all("broker_symbol" not in item for item in items.values())
    assert not any("AMarkets" in warning for warning in result["warnings"])
    market_catalog.clear_catalog_cache()
