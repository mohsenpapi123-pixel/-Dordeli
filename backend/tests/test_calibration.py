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
    assert report["observed_up_ci_95_pct"]["lower"] < 100.0
    assert report["observed_up_ci_95_pct"]["upper"] == 100.0
    assert report["evaluation_start"] == make_candles()[199].timestamp.isoformat()
    assert report["evaluation_end"] == make_candles()[-1].timestamp.isoformat()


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
    with pytest.raises(ValueError, match="horizon_bars"):
        evaluate_directional_estimates("EURUSD", "1m", make_candles(220), horizon_bars=True)



def test_rejects_malformed_candle_even_when_it_is_only_a_future_target():
    candles = make_candles(202)
    candles[-1].close = float("nan")

    with pytest.raises(ValueError, match="finite"):
        evaluate_directional_estimates(
            "EURUSD", "1m", candles,
            signal_fn=lambda *args: SimpleNamespace(probability_up_pct=60.0),
        )


@pytest.mark.parametrize("probability", [float("nan"), -1.0, 100.1])
def test_rejects_invalid_directional_probability(probability):
    with pytest.raises(ValueError, match="probability_up_pct"):
        evaluate_directional_estimates(
            "EURUSD", "1m", make_candles(201),
            signal_fn=lambda *args: SimpleNamespace(probability_up_pct=probability),
        )


def test_calibration_bins_include_observed_rate_confidence_intervals():
    report = evaluate_directional_estimates(
        "EURUSD", "1m", make_candles(500),
        signal_fn=lambda *args: SimpleNamespace(probability_up_pct=65.0),
    )

    populated = [row for row in report["calibration_bins"] if row["sample_count"]]
    assert populated
    assert all(row["observed_up_ci_95_pct"] is not None for row in populated)



def test_api_does_not_mark_probability_eligible_when_brier_skill_is_negative(monkeypatch):
    from app import main

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "provider_for", lambda symbol: "BINANCE_PUBLIC")
    monkeypatch.setattr(main, "get_candles", lambda *args: make_candles())
    monkeypatch.setattr(
        main,
        "evaluate_directional_estimates",
        lambda *args, **kwargs: {
            "sample_count": 299,
            "sample_status": "minimum_sample_reached",
            "brier_score": 0.27111,
            "brier_skill_vs_50_50": -0.084439,
            "calibration_applied": False,
        },
    )

    report = main.directional_calibration("BTCUSDT", "1h")

    assert report["probability_validation_status"] == "not_better_than_50_50"
    assert report["calibration_eligible"] is False
    assert report["multi_period_validation_required"] is True


def test_api_keeps_calibration_disabled_even_after_positive_single_window(monkeypatch):
    from app import main

    monkeypatch.setattr(main, "data_mode", lambda: "live")
    monkeypatch.setattr(main, "provider_for", lambda symbol: "BINANCE_PUBLIC")
    monkeypatch.setattr(main, "get_candles", lambda *args: make_candles())
    monkeypatch.setattr(
        main,
        "evaluate_directional_estimates",
        lambda *args, **kwargs: {
            "sample_count": 250,
            "sample_status": "minimum_sample_reached",
            "brier_score": 0.20,
            "brier_skill_vs_50_50": 0.20,
            "calibration_applied": False,
        },
    )

    report = main.directional_calibration("BTCUSDT", "1h")

    assert report["probability_validation_status"] == "single_window_positive_not_validated"
    assert report["calibration_eligible"] is False
    assert report["multi_period_validation_required"] is True

def test_walk_forward_forecast_origins_exclude_all_future_target_candles():
    candles = make_candles(207)
    observed = []

    def signal_fn(symbol, timeframe, history):
        origin = history[-1].timestamp
        observed.append((len(history), origin))
        assert history == candles[:len(history)]
        assert origin < candles[len(history)].timestamp
        return SimpleNamespace(probability_up_pct=60.0)

    report = evaluate_directional_estimates(
        "EURUSD", "1m", candles, horizon_bars=2, signal_fn=signal_fn
    )

    assert [length for length, _ in observed] == [200, 202, 204]
    assert [origin for _, origin in observed] == [
        candles[199].timestamp, candles[201].timestamp, candles[203].timestamp
    ]
    assert report["forecast_count"] == 3
    assert report["sample_count"] == 3
    assert report["evaluation_method"] == "walk_forward_non_overlapping_targets"

