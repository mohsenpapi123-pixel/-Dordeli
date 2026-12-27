from datetime import datetime, timedelta, timezone

from app.models import Candle
from app.strategy_research import STRATEGIES, compare_strategies


def candles(count=520):
    start = datetime(2025, 1, 1, tzinfo=timezone.utc)
    rows = []
    previous = 100.0
    for i in range(count):
        # Deterministic oscillating/trending fixture with valid OHLC bounds.
        close = 100 + i * 0.015 + 2.0 * __import__("math").sin(i / 9.0)
        rows.append(Candle(
            timestamp=start + timedelta(hours=i),
            open=previous,
            high=max(previous, close) + 0.25,
            low=min(previous, close) - 0.25,
            close=close,
            volume=100 + (i % 7) * 5,
        ))
        previous = close
    return rows


def test_research_compares_predeclared_strategies_and_keeps_live_engine_unchanged():
    result = compare_strategies(
        "EURUSD", "1h", candles(),
        spread_bps=2, slippage_bps=1, commission_bps=1,
    )
    assert tuple(item["strategy"] for item in result["strategies"]) == STRATEGIES
    assert result["research_only"] is True
    assert result["live_engine_changed"] is False
    assert result["holdout_start"] > result["train_end"]
    assert result["costs_bps"] == {
        "spread": 2, "slippage_per_side": 1, "commission_per_side": 1
    }
    assert result["candidate_winner"] is None or result["candidate_winner"] in STRATEGIES
    assert result["baseline_strategy"] == "baseline_ensemble"
    assert result["candidate_winner"] is None or result["candidate_winner"] == "baseline_ensemble" or result["candidate_winner"] in result["superior_alternatives"]


def test_research_refuses_short_history():
    import pytest
    with pytest.raises(ValueError, match="500 real candles"):
        compare_strategies("EURUSD", "1h", candles(499))



def test_candidate_requires_repeatable_walk_forward_results():
    result = compare_strategies("EURUSD", "1h", candles(1220))
    assert all("walk_forward_folds" in item for item in result["strategies"])
    assert all(len(item["walk_forward_folds"]) == 2 for item in result["strategies"])
    if result["candidate_winner"] is not None:
        winner = next(x for x in result["strategies"] if x["strategy"] == result["candidate_winner"])
        assert winner["positive_walk_forward_folds"] >= 2
        assert sum(x["total_trades"] for x in winner["walk_forward_folds"]) >= 30


def test_orbit_structure_retest_is_registered_and_refuses_flat_market():
    from app.strategy_research import _strategy_signal

    start = datetime(2025, 1, 1, tzinfo=timezone.utc)
    rows = []
    previous = 100.0
    for i in range(260):
        close = 100.0 + (0.02 if i % 2 else -0.02)
        rows.append(Candle(
            timestamp=start + timedelta(hours=i),
            open=previous,
            high=max(previous, close) + 0.05,
            low=min(previous, close) - 0.05,
            close=close,
            volume=100.0,
        ))
        previous = close

    signal = _strategy_signal("orbit_structure_retest", "BTCUSDT", "1h", rows)

    assert "orbit_structure_retest" in STRATEGIES
    assert signal.action == "hold"
    assert signal.stop_loss is None


def test_focused_research_can_compare_orbit_candidate_only_with_baseline():
    result = compare_strategies(
        "BTCUSDT", "1h", candles(),
        strategies=("baseline_ensemble", "orbit_structure_retest"),
    )

    assert result["strategies_tested"] == ["baseline_ensemble", "orbit_structure_retest"]
    assert [item["strategy"] for item in result["strategies"]] == [
        "baseline_ensemble", "orbit_structure_retest"
    ]
    assert result["research_only"] is True
    assert result["live_engine_changed"] is False
