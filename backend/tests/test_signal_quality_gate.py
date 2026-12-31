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


def test_fresh_live_data_is_eligible_only_when_action_is_buy_or_sell(monkeypatch):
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

    assert result.signal_eligible is (result.action in {"buy", "sell"})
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

    assert calls == ["1h", "15m", "15m", "1h", "4h", "1d"]
    assert result.higher_timeframe == "4h"
    assert result.higher_timeframe_action in {"buy", "sell", "hold"}
    assert result.timeframe_alignment in {"aligned", "conflict", "neutral"}
    assert len(result.multi_timeframe) == 5
    assert result.higher_timeframe == "4h"


def test_stale_higher_timeframe_is_excluded_without_blocking_base_data_eligibility(monkeypatch):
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
    assert result.timeframe_alignment == "neutral"
    assert result.stop_loss is None
    assert result.take_profit_1 is None



def test_missing_nearest_higher_frame_does_not_discard_other_fresh_frames(monkeypatch):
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
    assert result.timeframe_alignment == "neutral"
    assert result.higher_timeframe == "4h"
    assert result.stop_loss is None


def test_every_market_and_timeframe_uses_the_same_orbit_strategy_without_pair_overrides(monkeypatch):
    calls = []

    def candles(symbol, timeframe, limit):
        calls.append((symbol, timeframe, limit))
        return get_demo_candles(symbol, timeframe, limit)

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "get_candles", candles)
    monkeypatch.setattr(main, "assess_data_age", lambda *args: _freshness("recent"))

    # Daily crypto previously had a special EMA strategy override. It now
    # reaches the same production ORBIT BOS-Retest engine as every other pair.
    result = main.signal("BTCUSDT", "1d")

    assert calls == [("BTCUSDT", "1d", 300), ("BTCUSDT", "15m", 150), ("BTCUSDT", "15m", 150), ("BTCUSDT", "1h", 150), ("BTCUSDT", "4h", 150), ("BTCUSDT", "1d", 150)]
    assert result.probability_basis == "orbit_rule_confluence_uncalibrated"
    assert any("استراتژی واحد ORBIT" in reason for reason in result.reasons)
    assert not any("استراتژی پژوهشی موقت" in reason for reason in result.reasons)



def test_biquote_closed_market_blocks_signal_even_if_candle_age_looks_recent(monkeypatch):
    quote = {
        "market_state": "closed", "quote_stale": True,
        "quote_age_seconds": 7200, "provider_symbol": "XAUUSD",
    }
    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "provider_for", lambda symbol: "BIQUOTE_CFD")
    monkeypatch.setattr(main, "get_biquote_market_state", lambda symbol: quote)
    monkeypatch.setattr(
        main, "get_candles",
        lambda symbol, timeframe, limit: get_demo_candles("XAUUSD", timeframe, limit),
    )
    monkeypatch.setattr(main, "assess_data_age", lambda *args, **kwargs: _freshness("recent"))

    result = main.signal("XAUUSD", "1h")

    assert result.action == "hold"
    assert result.signal_eligible is False
    assert result.freshness_status == "closed"
    assert result.market_state == "closed"
    assert result.quote_age_seconds == 7200
    assert result.stop_loss is None
    assert any("بسته‌بودن بازار" in reason for reason in result.reasons)


def test_biquote_stale_open_quote_blocks_signal(monkeypatch):
    quote = {
        "market_state": "open", "quote_stale": True,
        "quote_age_seconds": 601, "provider_symbol": "XAUUSD",
    }
    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "provider_for", lambda symbol: "BIQUOTE_CFD")
    monkeypatch.setattr(main, "get_biquote_market_state", lambda symbol: quote)
    monkeypatch.setattr(
        main, "get_candles",
        lambda symbol, timeframe, limit: get_demo_candles("XAUUSD", timeframe, limit),
    )
    monkeypatch.setattr(main, "assess_data_age", lambda *args, **kwargs: _freshness("recent"))

    result = main.signal("XAUUSD", "1h")

    assert result.action == "hold"
    assert result.signal_eligible is False
    assert result.freshness_status == "old"
    assert result.market_state == "open"
    assert result.quote_stale is True
    assert result.quote_age_seconds == 601
    assert result.stop_loss is None
    assert any("مظنه" in reason and "قدیمی" in reason for reason in result.reasons)
