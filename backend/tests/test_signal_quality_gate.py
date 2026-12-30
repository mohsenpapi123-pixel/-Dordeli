from app import main
from app.market_data import get_demo_candles


def _freshness(status="recent"):
    return {
        "freshness_status": status,
        "data_age_seconds": 120,
        "freshness_threshold_seconds": 1800,
    }


def test_demo_mode_never_returns_actionable_signal(monkeypatch):
    monkeypatch.setattr(main, "data_mode", lambda: "demo")
    monkeypatch.setattr(main, "get_candles", lambda *args: get_demo_candles("BTCUSDT", "1h", 250))
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness())

    result = main.signal("BTCUSDT", "1h")

    assert result.action == "hold"
    assert result.signal_eligible is False
    assert result.freshness_status == "demo"
    assert result.probability_up_pct == 50
    assert result.probability_down_pct == 50
    assert result.stop_loss is None
    assert result.take_profit_1 is None
    assert result.take_profit_2 is None


def test_stale_live_data_never_returns_actionable_signal(monkeypatch):
    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "get_candles", lambda *args: get_demo_candles("BTCUSDT", "1h", 250))
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("old"))

    result = main.signal("BTCUSDT", "1h")

    assert result.action == "hold"
    assert result.signal_eligible is False
    assert result.freshness_status == "old"
    assert result.probability_up_pct == 50
    assert result.probability_down_pct == 50
    assert result.stop_loss is None
    assert result.risk_reward is None


def test_fresh_live_data_is_marked_eligible_but_probability_is_disclosed_as_uncalibrated(monkeypatch):
    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "get_candles", lambda *args: get_demo_candles("BTCUSDT", "1h", 250))
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))

    def aligned(base, higher):
        base.higher_timeframe = higher.timeframe
        base.higher_timeframe_action = base.action
        base.higher_timeframe_trend = "bullish" if base.action == "buy" else "bearish"
        base.higher_timeframe_adx = 25.0
        base.timeframe_alignment = "aligned"
        return base

    monkeypatch.setattr(main, "apply_higher_timeframe_confirmation", aligned)

    result = main.signal("BTCUSDT", "1h")

    assert result.signal_eligible is True
    assert result.freshness_status == "recent"
    assert result.probability_basis == "orbit_rule_confluence_uncalibrated"
    assert result.probability_up_pct + result.probability_down_pct == 100
    assert any("کالیبره‌نشده" in reason for reason in result.reasons)



def test_live_signal_fetches_and_reports_higher_timeframe_confirmation(monkeypatch):
    from app import main
    from app.market_data import get_demo_candles

    calls = []

    def candles(symbol, timeframe, limit):
        calls.append(timeframe)
        return get_demo_candles(symbol, timeframe, limit)

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "get_candles", candles)
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))

    result = main.signal("BTCUSDT", "1h")

    assert calls == ["1h", "4h"]
    assert result.higher_timeframe == "4h"
    assert result.higher_timeframe_action in {"buy", "sell", "hold"}
    assert result.timeframe_alignment in {"aligned", "conflict", "neutral"}


def test_stale_higher_timeframe_blocks_live_signal(monkeypatch):
    from app import main
    from app.market_data import get_demo_candles

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(
        main, "get_candles",
        lambda symbol, timeframe, limit: get_demo_candles(symbol, timeframe, limit),
    )
    monkeypatch.setattr(
        main, "assess_data_age",
        lambda candle, timeframe, market: _freshness("old" if timeframe == "4h" else "recent"),
    )

    result = main.signal("BTCUSDT", "1h")

    assert result.action == "hold"
    assert result.signal_eligible is False
    assert result.timeframe_alignment == "unavailable"
    assert result.stop_loss is None
    assert result.take_profit_1 is None



def test_missing_higher_timeframe_data_fails_closed(monkeypatch):
    from app import main
    from app.market_data import MarketDataUnavailable, get_demo_candles

    def candles(symbol, timeframe, limit):
        if timeframe == "4h":
            raise MarketDataUnavailable("higher timeframe feed unavailable")
        return get_demo_candles(symbol, timeframe, limit)

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "get_candles", candles)
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))

    result = main.signal("BTCUSDT", "1h")

    assert result.action == "hold"
    assert result.signal_eligible is False
    assert result.timeframe_alignment == "unavailable"
    assert result.higher_timeframe == "4h"
    assert result.stop_loss is None


def test_provisional_research_strategy_overrides_only_its_validated_market_timeframe(monkeypatch):
    from types import SimpleNamespace
    from app import main
    from app.market_data import get_demo_candles

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(
        main, "get_candles",
        lambda symbol, timeframe, limit: get_demo_candles(symbol, timeframe, min(limit, 500)),
    )
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))
    monkeypatch.setattr(
        main, "_strategy_signal",
        lambda *args: SimpleNamespace(
            action="buy", entry=123.0, stop_loss=120.0,
            take_profit_1=127.5, take_profit_2=130.5, score=73,
        ),
    )

    result = main.signal("BTCUSDT", "1d")

    assert result.action == "buy"
    assert result.entry == 123.0
    assert result.stop_loss == 120.0
    assert result.take_profit_1 == 127.5
    assert result.take_profit_2 == 130.5
    assert result.risk_reward == 1.5
    assert any("استراتژی پژوهشی موقت ema_trend" in reason for reason in result.reasons)


def test_provisional_research_strategy_does_not_run_on_unvalidated_pairs(monkeypatch):
    from app import main
    from app.market_data import get_demo_candles

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(
        main, "get_candles",
        lambda symbol, timeframe, limit: get_demo_candles(symbol, timeframe, limit),
    )
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))

    def unexpected_strategy(*args):
        raise AssertionError("Research strategy must not run outside its exact allowlist.")

    monkeypatch.setattr(main, "_strategy_signal", unexpected_strategy)

    result = main.signal("BTCUSDT", "1h")

    assert result.action in {"buy", "sell", "hold"}
    assert not any("استراتژی پژوهشی موقت" in reason for reason in result.reasons)


def test_research_pair_blocks_baseline_entry_when_selected_strategy_has_no_setup(monkeypatch):
    from types import SimpleNamespace
    from app import main
    from app.market_data import get_demo_candles

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(
        main, "get_candles",
        lambda symbol, timeframe, limit: get_demo_candles(symbol, timeframe, min(limit, 500)),
    )
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))
    monkeypatch.setattr(
        main, "_strategy_signal",
        lambda *args: SimpleNamespace(
            action="hold", entry=123.0, stop_loss=None,
            take_profit_1=None, take_profit_2=None, score=0,
        ),
    )

    result = main.signal("BTCUSDT", "1d")

    assert result.action == "hold"
    assert result.stop_loss is None
    assert result.take_profit_1 is None
    assert result.take_profit_2 is None
    assert result.risk_reward is None
    assert result.score == 0
    assert any("ورود پایه نیز در این ترکیب غیرفعال شد" in reason for reason in result.reasons)
