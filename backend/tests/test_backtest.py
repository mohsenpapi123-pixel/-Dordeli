from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

import pytest

from app.backtest import run_backtest
from app.models import Candle


def make_candles(count=223, *, mutate=None):
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    rows = []
    for index in range(count):
        row = {
            "timestamp": start + timedelta(minutes=index),
            "open": 100.0,
            "high": 100.5,
            "low": 99.5,
            "close": 100.0,
            "volume": 10.0,
        }
        if mutate:
            mutate(index, row)
        rows.append(Candle(**row))
    return rows


def one_buy_then_hold():
    calls = {"count": 0}

    def signal_fn(symbol, timeframe, history):
        calls["count"] += 1
        if calls["count"] == 1:
            return SimpleNamespace(
                action="buy", entry=100.0, stop_loss=99.0, score=80
            )
        return SimpleNamespace(action="hold", entry=100.0, stop_loss=None, score=0)

    return signal_fn


def test_backtest_enters_at_next_candle_open_not_signal_close():
    candles = make_candles(
        mutate=lambda i, row: row.update(open=101.0, high=101.5, low=100.5, close=101.2) if i == 200 else None
    )
    result = run_backtest(
        "EURUSD", "1m", candles, spread_bps=0, slippage_bps=0,
        commission_bps=0, signal_fn=one_buy_then_hold()
    )
    assert result["total_trades"] == 1
    trade = result["trades"][0]
    assert trade["entry"] == 101.0
    assert trade["entry_time"] == candles[200].timestamp.isoformat()


def test_stop_wins_when_stop_and_target_are_both_touched():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.0, high=102.0, low=98.0, close=100.0)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )
    assert result["total_trades"] == 1
    trade = result["trades"][0]
    assert trade["exit_reason"] == "stop"
    assert trade["exit"] == 100.0 - 1.0
    assert trade["pnl"] < 0


def test_open_position_is_closed_at_last_available_close():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.0, high=100.2, low=99.8, close=100.1)
        elif index == 222:
            row.update(open=100.1, high=100.2, low=100.0, close=100.15)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )
    assert result["total_trades"] == 1
    trade = result["trades"][0]
    assert trade["exit_reason"] == "end_of_data"
    assert trade["exit_time"] == (datetime(2026, 1, 1, tzinfo=timezone.utc) + timedelta(minutes=222)).isoformat()
    assert trade["exit"] == 100.15




@pytest.mark.parametrize(
    "mutate",
    [
        lambda rows: rows.__setitem__(1, rows[1].model_copy(update={"timestamp": rows[0].timestamp})),
        lambda rows: rows.__setitem__(0, rows[0].model_copy(update={"high": 98.0})),
    ],
)
def test_rejects_non_monotonic_or_inconsistent_candles(mutate):
    candles = make_candles()
    mutate(candles)
    with pytest.raises(ValueError):
        run_backtest("EURUSD", "1m", candles, signal_fn=one_buy_then_hold())


def test_backtest_transaction_costs_reduce_flat_market_pnl():
    candles = make_candles()
    frictionless = run_backtest(
        "EURUSD", "1m", candles, spread_bps=0, slippage_bps=0,
        commission_bps=0, signal_fn=one_buy_then_hold()
    )
    with_costs = run_backtest(
        "EURUSD", "1m", candles, spread_bps=2, slippage_bps=1,
        commission_bps=1, signal_fn=one_buy_then_hold()
    )
    assert frictionless["total_trades"] == with_costs["total_trades"] == 1
    assert frictionless["net_pnl"] == 0
    assert with_costs["net_pnl"] < frictionless["net_pnl"]
    assert with_costs["trades"][0]["pnl"] < 0


def test_backtest_position_risk_respects_configured_equity_percentage():
    result = run_backtest(
        "EURUSD", "1m", make_candles(), spread_bps=0, slippage_bps=0,
        commission_bps=0, risk_pct=0.5, signal_fn=one_buy_then_hold()
    )
    trade = result["trades"][0]
    assert trade["risk_amount"] <= 10_000 * 0.5 / 100
    assert trade["quantity"] == pytest.approx(50.0)
    assert result["risk_pct_per_trade"] == 0.5


def test_backtest_api_refuses_synthetic_demo_market_data(monkeypatch):
    from fastapi import HTTPException
    from app import main as main_module

    monkeypatch.setattr(main_module, "data_mode", lambda: "demo")
    monkeypatch.setattr(
        main_module, "get_candles",
        lambda *args, **kwargs: (_ for _ in ()).throw(
            AssertionError("Synthetic backtest must be refused before loading candles")
        ),
    )

    with pytest.raises(HTTPException) as error:
        main_module.backtest(
            "EURUSD", timeframe="1h", limit=250,
            spread_bps=2.0, slippage_bps=1.0,
            commission_bps=1.0, risk_pct=0.5,
        )

    assert error.value.status_code == 503
    assert "synthetic demo candles" in error.value.detail.lower()

def test_final_candle_stop_is_processed_before_end_of_data_close():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.0, high=100.2, low=99.8, close=100.1)
        elif index == 222:
            row.update(open=100.0, high=100.2, low=98.5, close=100.0)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )

    assert result["total_trades"] == 1
    assert result["trades"][0]["exit_reason"] == "stop"
    assert result["trades"][0]["exit"] == 99.0


def test_final_candle_target_is_processed_before_end_of_data_close():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.0, high=100.2, low=99.8, close=100.1)
        elif index == 222:
            row.update(open=100.0, high=101.5, low=99.5, close=100.5)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )

    assert result["total_trades"] == 1
    assert result["trades"][0]["exit_reason"] == "target"
    assert result["trades"][0]["exit"] == 101.0

def test_position_sizing_includes_spread_slippage_and_round_trip_commission():
    result = run_backtest(
        "EURUSD", "1m", make_candles(),
        spread_bps=2, slippage_bps=1, commission_bps=1,
        risk_pct=0.5, signal_fn=one_buy_then_hold()
    )
    trade = result["trades"][0]
    assert trade["risk_amount"] <= 50.0
    assert trade["quantity"] < 50.0



def test_drawdown_tracks_unrealized_equity_high_water_mark():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.0, high=100.2, low=99.8, close=100.1)
        elif index == 201:
            row.update(open=100.0, high=100.8, low=99.5, close=100.0)
        elif index == 202:
            row.update(open=100.0, high=100.2, low=99.2, close=99.5)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )

    # A 50-unit position rises to 100.8 (equity 10,040), then marks
    # adversely at 99.2 (equity 9,960); drawdown must use the floating peak.
    assert result["max_drawdown_pct"] == pytest.approx(
        (10_040.0 - 9_960.0) / 10_040.0 * 100.0, abs=0.0001
    )



def test_stop_first_exit_does_not_count_later_favorable_extreme_in_drawdown():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.0, high=100.2, low=99.8, close=100.1)
        elif index == 201:
            # Both levels are touched; stop-first means the later high
            # cannot establish a favorable intrabar equity peak.
            row.update(open=100.0, high=102.0, low=98.0, close=100.0)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )

    assert result["total_trades"] == 1
    assert result["trades"][0]["exit_reason"] == "stop"
    assert result["max_drawdown_pct"] == pytest.approx(0.5994, abs=0.0001)

def test_gap_entry_does_not_shift_signal_anchored_stop_and_target():
    def mutate(index, row):
        if index == 200:
            row.update(open=100.5, high=101.5, low=98.5, close=100.0)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=one_buy_then_hold()
    )

    trade = result["trades"][0]
    assert trade["entry"] == 100.5
    # Signal close was 100 with a 99 stop. The gap must not move it to 99.5.
    assert trade["exit_reason"] == "stop"
    assert trade["exit"] == 99.0

def test_signal_evaluator_never_receives_the_next_or_future_candle():
    candles = make_candles()
    observed_origins = []

    def signal_fn(symbol, timeframe, history):
        observed_origins.append(history[-1].timestamp)
        assert history[-1].timestamp < candles[len(history)].timestamp
        return SimpleNamespace(action="hold", entry=100.0, stop_loss=None, score=0)

    result = run_backtest(
        "EURUSD", "1m", candles,
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=signal_fn,
    )

    assert result["total_trades"] == 0
    assert observed_origins
    assert observed_origins[0] == candles[199].timestamp
    assert observed_origins[-1] == candles[-2].timestamp



def test_backtest_scales_out_half_at_tp1_and_closes_remainder_at_tp2():
    def mutate(index, row):
        if index == 201:
            row.update(open=100.0, high=101.2, low=99.8, close=101.0)
        elif index == 202:
            row.update(open=101.0, high=102.2, low=100.8, close=102.0)

    calls = {"count": 0}

    def staged_signal(symbol, timeframe, history):
        calls["count"] += 1
        if calls["count"] == 1:
            return SimpleNamespace(
                action="buy", entry=100.0, stop_loss=99.0,
                take_profit_1=101.0, take_profit_2=102.0, score=80,
            )
        return SimpleNamespace(action="hold", entry=100.0, stop_loss=None, score=0)

    result = run_backtest(
        "EURUSD", "1m", make_candles(mutate=mutate),
        spread_bps=0, slippage_bps=0, commission_bps=0,
        signal_fn=staged_signal,
    )

    assert result["total_trades"] == 2
    assert [trade["exit_reason"] for trade in result["trades"]] == ["target_1", "target"]
    assert [trade["quantity"] for trade in result["trades"]] == pytest.approx([25.0, 25.0])
    assert [trade["exit"] for trade in result["trades"]] == [101.0, 102.0]
    assert result["net_pnl"] == pytest.approx(75.0)
