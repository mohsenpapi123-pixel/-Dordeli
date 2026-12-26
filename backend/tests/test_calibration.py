from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

import pytest

from app.calibration import evaluate_directional_estimates
from app.models import Candle


def make_candles(count=500, *, close_fn=None):
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    rows = []
    for index in range(count):
        close = close_fn(index) if close_fn else 100.0 + index * 0.01
        rows.append(Candle(
            timestamp=start + timedelta(minutes=index),
            open=close, high=close + 0.1, low=close - 0.1,
            close=close, volume=10.0,
        ))
    return rows


def test_walk_forward_uses_only_history_before_forecast_and_reports_bins():
    seen_lengths = []

    def signal_fn(symbol, timeframe, history):
        seen_lengths.append(len(history))
        return SimpleNamespace(probability_up_pct=65.0)

    report = evaluate_directional_estimates(
        "EURUSD", "1m", make_candles(), signal_fn=signal_fn
    )

    assert seen_lengths[0] == 200
    assert seen_lengths == sorted(seen_lengths)
    assert report["evaluation_method"] == "walk_forward_non_overlapping_targets"
    assert report["sample_count"] == 300
    assert report["sample_status"] == "minimum_sample_reached"
    assert report["calibration_applied"] is False
    assert report["calibration_bins"][-1]["sample_count"] == 300
    assert report["calibration_bins"][-1]["mean_predicted_up_pct"] == 65.0
    assert report["calibration_bins"][-1]["observed_up_pct"] == 100.0


def test_flat_market_returns_empty_directional_metrics():
    report = evaluate_directional_estimates(
        "EURUSD", "1m",
        make_candles(close_fn=lambda _: 100.0),
        signal_fn=lambda *args: SimpleNamespace(probability_up_pct=50.0),
    )

    assert report["sample_count"] == 0
    assert report["sample_status"] == "no_directional_outcomes"
    assert report["calibration_bins"] == []
    assert report["brier_score"] is None
    assert report["neutral_market_count"] == report["forecast_count"]


def test_rejects_invalid_horizon_and_insufficient_history():
    with pytest.raises(ValueError):
        evaluate_directional_estimates("EURUSD", "1m", make_candles(220), horizon_bars=0)
    with pytest.raises(ValueError):
        evaluate_directional_estimates("EURUSD", "1m", make_candles(200))
