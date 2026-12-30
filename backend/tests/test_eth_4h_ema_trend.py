from app import main
from app.market_data import get_demo_candles


def test_ethusdt_4h_uses_the_unified_orbit_strategy_without_ema_override(monkeypatch):
    candle_requests = []

    def fetch_candles(symbol, timeframe, limit):
        candle_requests.append((symbol, timeframe, limit))
        return get_demo_candles(symbol, timeframe, limit)

    monkeypatch.setattr(main, "get_candles", fetch_candles)
    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(
        main, "assess_data_age",
        lambda *args: {
            "freshness_status": "recent",
            "data_age_seconds": 0,
            "freshness_threshold_seconds": 14400,
        },
    )

    result = main.signal("ETHUSDT", "4h")

    assert candle_requests == [("ETHUSDT", "4h", 300), ("ETHUSDT", "15m", 150), ("ETHUSDT", "15m", 150), ("ETHUSDT", "1h", 150), ("ETHUSDT", "4h", 150), ("ETHUSDT", "1d", 150)]
    assert result.probability_basis == "orbit_rule_confluence_uncalibrated"
    assert any("استراتژی واحد ORBIT" in reason for reason in result.reasons)
    assert not any("استراتژی پژوهشی موقت" in reason for reason in result.reasons)
