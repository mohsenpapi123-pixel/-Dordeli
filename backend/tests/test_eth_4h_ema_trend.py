from types import SimpleNamespace

from app.market_data import get_demo_candles


def _base_signal():
    return SimpleNamespace(
        action="sell",
        directional_action="sell",
        entry=99.0,
        stop_loss=101.0,
        take_profit_1=97.0,
        take_profit_2=95.0,
        score=60,
        risk_reward=1.0,
        reasons=[],
        probability_up_pct=40,
        probability_down_pct=60,
        timeframe_alignment="not_applicable",
    )


def _wire_live_signal(monkeypatch, candidate):
    from app import main

    candles = get_demo_candles("ETHUSDT", "4h", 250)
    calls = []
    candle_requests = []
    def fetch_candles(*args):
        candle_requests.append(args)
        return candles
    monkeypatch.setattr(main, "get_candles", fetch_candles)
    monkeypatch.setattr(main, "analyze", lambda *args: _base_signal())

    def research_signal(strategy, symbol, timeframe, history):
        calls.append((strategy, symbol, timeframe))
        return candidate

    monkeypatch.setattr(main, "_strategy_signal", research_signal)
    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(
        main, "assess_data_age",
        lambda *args: {
            "freshness_status": "recent",
            "data_age_seconds": 0,
            "freshness_threshold_seconds": 14400,
        },
    )
    monkeypatch.setattr(main, "market_for", lambda symbol: "crypto")
    return main, calls, candle_requests


def test_ethusdt_4h_uses_forward_validated_ema_trend(monkeypatch):
    candidate = SimpleNamespace(
        action="buy",
        entry=100.0,
        stop_loss=98.0,
        take_profit_1=103.0,
        take_profit_2=105.0,
        score=74,
    )
    main, calls, candle_requests = _wire_live_signal(monkeypatch, candidate)

    result = main.signal("ETHUSDT", "4h")

    assert calls == [("ema_trend", "ETHUSDT", "4h")]
    assert candle_requests == [("ETHUSDT", "4h", 1000)]
    assert result.action == "buy"
    assert result.directional_action == "buy"
    assert result.entry == 100.0
    assert result.stop_loss == 98.0
    assert result.take_profit_1 == 103.0
    assert result.take_profit_2 == 105.0
    assert result.signal_eligible is True


def test_ethusdt_4h_research_no_entry_blocks_baseline_fallback(monkeypatch):
    candidate = SimpleNamespace(
        action="hold",
        entry=100.0,
        stop_loss=None,
        take_profit_1=None,
        take_profit_2=None,
        score=0,
    )
    main, calls, candle_requests = _wire_live_signal(monkeypatch, candidate)

    result = main.signal("ETHUSDT", "4h")

    assert calls == [("ema_trend", "ETHUSDT", "4h")]
    assert candle_requests == [("ETHUSDT", "4h", 1000)]
    assert result.action == "hold"
    assert result.directional_action is None
    assert result.stop_loss is None
    assert result.take_profit_1 is None
    assert result.take_profit_2 is None
