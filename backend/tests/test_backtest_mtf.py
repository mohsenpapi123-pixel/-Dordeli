from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

import pytest

from app.models import Candle


def _candles(count, start, step_minutes, *, special=None):
    rows = []
    for index in range(count):
        timestamp = start + timedelta(minutes=index * step_minutes)
        row = dict(
            timestamp=timestamp,
            open=100.0,
            high=100.5,
            low=99.5,
            close=100.0,
            volume=10.0,
        )
        if special and index in special:
            row.update(special[index])
        rows.append(Candle(**row))
    return rows


def _signal(action, timeframe):
    return SimpleNamespace(
        symbol="BTCUSDT",
        market="crypto",
        timeframe=timeframe,
        action=action,
        score=80 if action == "buy" else 0,
        entry=100.0,
        stop_loss=99.0 if action == "buy" else None,
        take_profit_1=101.0 if action == "buy" else None,
        take_profit_2=102.0 if action == "buy" else None,
        reasons=[],
        risk_reward=1.0 if action == "buy" else None,
        adx_value=25.0,
        trend_direction="bullish",
        market_regime="trending",
        higher_timeframe=None,
        higher_timeframe_action=None,
        higher_timeframe_trend=None,
        higher_timeframe_adx=None,
        timeframe_alignment="not_applicable",
    )


def test_multitimeframe_backtest_never_uses_an_unclosed_higher_bar(monkeypatch):
    from app import backtest as backtest_module

    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    base = _candles(
        230, start, 60,
        special={200: {"open": 100.0, "high": 102.0, "low": 99.5, "close": 100.5}},
    )
    higher = _candles(500, start - timedelta(hours=1000), 240)
    seen_boundaries = []
    current_base_signal_close = [None]

    def fake_analyze(symbol, timeframe, history):
        if timeframe == "1h":
            current_base_signal_close[0] = history[-1].timestamp + timedelta(hours=1)
            return _signal("buy" if len(history) == 200 else "hold", timeframe)
        latest_higher_close = history[-1].timestamp + timedelta(hours=4)
        seen_boundaries.append((latest_higher_close, current_base_signal_close[0]))
        return _signal("buy", timeframe)

    monkeypatch.setattr(backtest_module, "analyze", fake_analyze)

    report = backtest_module.run_backtest(
        "BTCUSDT", "1h", base,
        spread_bps=0, slippage_bps=0, commission_bps=0,
        higher_timeframe="4h", higher_timeframe_candles=higher,
    )

    assert report["higher_timeframe"] == "4h"
    assert report["multi_timeframe_filter"] == "enabled"
    assert report["total_trades"] == 1
    # TP1 is realized on the touch candle; TP2 is not assumed to execute
    # in that same candle, so the remaining half is closed at end of data.
    assert report["trades"][0]["exit_reason"] == "target_1+end_of_data"
    assert report["trades"][0]["quantity"] == pytest.approx(50.0)
    assert report["trades"][0]["exit"] == pytest.approx(100.5)
    assert report["trades"][0]["pnl"] == pytest.approx(25.0)
    assert seen_boundaries
    assert all(higher_close <= signal_close for higher_close, signal_close in seen_boundaries)


def test_multitimeframe_backtest_requires_matching_higher_history():
    from app.backtest import run_backtest

    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    base = _candles(230, start, 60)

    with pytest.raises(ValueError, match="supplied together"):
        run_backtest("BTCUSDT", "1h", base, higher_timeframe="4h")


def test_backtest_api_fetches_higher_history_for_intraday_signal(monkeypatch):
    from app import main

    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    base = _candles(230, start, 60)
    higher = _candles(250, start - timedelta(hours=1000), 240)
    calls = []
    captured = {}

    def get_candles(symbol, timeframe, limit):
        calls.append((symbol, timeframe, limit))
        return base if timeframe == "1h" else higher

    def fake_backtest(symbol, timeframe, history, **kwargs):
        captured.update(kwargs)
        return {"total_trades": 0}

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "get_candles", get_candles)
    monkeypatch.setattr(main, "run_backtest", fake_backtest)
    monkeypatch.setattr(main, "provider_for", lambda symbol: "BINANCE_PUBLIC")

    report = main.backtest(
        "BTCUSDT", "1h", 230, 0.0, 0.0, 0.0, 0.5
    )

    assert calls == [("BTCUSDT", "1h", 230), ("BTCUSDT", "4h", 500)]
    assert captured["higher_timeframe"] == "4h"
    assert captured["higher_timeframe_candles"] is higher
    assert report["higher_timeframe_provider"] == "BINANCE_PUBLIC"
