"""Walk-forward evaluation of the displayed directional estimates.

This module evaluates the existing fixed heuristic; it does not fit or alter it.
Each prediction sees only candles up to its forecast origin.
"""
from math import isclose, isfinite, log, sqrt

from .hybrid_engine import analyze, _validate_candles


MIN_HISTORY = 200
MIN_EVALUATION_SAMPLES = 200


def _wilson_interval(successes: int, count: int, z: float = 1.96) -> dict[str, float] | None:
    """Return a two-sided 95% Wilson interval for a binomial observed rate."""
    if count <= 0:
        return None
    rate = successes / count
    z2 = z * z
    denominator = 1.0 + z2 / count
    center = (rate + z2 / (2.0 * count)) / denominator
    margin = z * sqrt(rate * (1.0 - rate) / count + z2 / (4.0 * count * count)) / denominator
    return {
        "lower": round(max(0.0, center - margin) * 100.0, 2),
        "upper": round(min(1.0, center + margin) * 100.0, 2),
    }


def evaluate_directional_estimates(symbol, timeframe, candles, *, horizon_bars=1,
                                   signal_fn=None):
    if isinstance(horizon_bars, bool) or not isinstance(horizon_bars, int) or not 1 <= horizon_bars <= 20:
        raise ValueError("horizon_bars must be an integer between 1 and 20.")
    if len(candles) < MIN_HISTORY + horizon_bars:
        raise ValueError(
            f"At least {MIN_HISTORY + horizon_bars} candles are required "
            "for directional-estimate evaluation."
        )
    # Validate the entire window, including future target candles that are never
    # passed to the signal engine as history.
    _validate_candles(candles, timeframe)

    evaluator = signal_fn or analyze
    observations = []
    forecast_count = 0
    neutral_market_count = 0
    neutral_forecast_count = 0
    # Walk forward: no candle after the forecast origin is passed to the signal engine.
    # Advancing by the forecast horizon prevents overlapping target windows.
    for index in range(MIN_HISTORY - 1, len(candles) - horizon_bars, horizon_bars):
        signal = evaluator(symbol, timeframe, candles[:index + 1])
        current_close = float(candles[index].close)
        future_close = float(candles[index + horizon_bars].close)
        raw_probability = float(signal.probability_up_pct)
        if not isfinite(raw_probability) or not 0.0 <= raw_probability <= 100.0:
            raise ValueError("Signal probability_up_pct must be finite and between 0 and 100.")
        probability_up = raw_probability / 100.0
        forecast_count += 1
        if probability_up == 0.5:
            # Count neutral forecasts independently of whether the eventual market outcome is flat.
            neutral_forecast_count += 1
        if isclose(future_close, current_close, rel_tol=1e-12, abs_tol=0.0):
            # A flat close has no directional outcome; do not mislabel it as a loss/down move.
            neutral_market_count += 1
            continue
        actual_up = 1 if future_close > current_close else 0
        observations.append((probability_up, actual_up))

    if not observations:
        # A valid history can contain only flat target moves. Return an explicit
        # empty diagnostic instead of turning this data condition into HTTP 400.
        return {
            "symbol": symbol,
            "timeframe": timeframe,
            "horizon_bars": horizon_bars,
            "evaluation_method": "walk_forward_non_overlapping_targets",
            "forecast_count": forecast_count,
            "sample_count": 0,
            "neutral_market_count": neutral_market_count,
            "neutral_forecast_count": neutral_forecast_count,
            "mean_predicted_up_pct": None,
            "observed_up_pct": None,
            "directional_accuracy_pct": None,
            "brier_score": None,
            "brier_score_50_50_baseline": 0.25,
            "brier_skill_vs_50_50": None,
            "log_loss": None,
            "calibration_bins": [],
            "observed_up_ci_95_pct": None,
            "evaluation_start": candles[MIN_HISTORY - 1].timestamp.isoformat(),
            "evaluation_end": candles[-1].timestamp.isoformat(),
            "sample_status": "no_directional_outcomes",
            "calibration_applied": False,
            "note": (
                "No directional close-to-close outcomes were available in this evaluation window. "
                "All forecasts are counted, but neutral market outcomes are excluded from directional "
                "metrics. A larger or different historical window is required."
            ),
        }

    count = len(observations)
    brier = sum((probability - outcome) ** 2
                for probability, outcome in observations) / count
    log_loss = sum(
        -(outcome * log(max(1e-6, min(1 - 1e-6, probability))) +
          (1 - outcome) * log(max(1e-6, min(1 - 1e-6, 1 - probability))))
        for probability, outcome in observations
    ) / count
    # A 50/50 forecast is directionally neutral and receives half credit rather
    # than being arbitrarily classified as an upward prediction.
    accuracy = sum(
        0.5 if probability == 0.5 else
        float((probability > 0.5) == bool(outcome))
        for probability, outcome in observations
    ) / count
    mean_predicted = sum(p for p, _ in observations) / count
    actual_rate = sum(y for _, y in observations) / count

    bins = []
    for lower, upper in ((0.25, 0.40), (0.40, 0.60), (0.60, 0.76)):
        selected = [(p, y) for p, y in observations if lower <= p < upper]
        bins.append({
            "lower_probability_pct": int(lower * 100),
            "upper_probability_pct": int(upper * 100),
            "sample_count": len(selected),
            "mean_predicted_up_pct": round(
                sum(p for p, _ in selected) / len(selected) * 100, 2
            ) if selected else None,
            "observed_up_pct": round(
                sum(y for _, y in selected) / len(selected) * 100, 2
            ) if selected else None,
            "observed_up_ci_95_pct": _wilson_interval(
                sum(y for _, y in selected), len(selected)
            ),
        })

    return {
        "symbol": symbol,
        "timeframe": timeframe,
        "horizon_bars": horizon_bars,
        "evaluation_method": "walk_forward_non_overlapping_targets",
        "forecast_count": forecast_count,
        "sample_count": count,
        "neutral_market_count": neutral_market_count,
        "neutral_forecast_count": neutral_forecast_count,
        "mean_predicted_up_pct": round(mean_predicted * 100, 2),
        "observed_up_pct": round(actual_rate * 100, 2),
        "observed_up_ci_95_pct": _wilson_interval(
            sum(y for _, y in observations), count
        ),
        "evaluation_start": candles[MIN_HISTORY - 1].timestamp.isoformat(),
        "evaluation_end": candles[-1].timestamp.isoformat(),
        "directional_accuracy_pct": round(accuracy * 100, 2),
        "brier_score": round(brier, 6),
        "brier_score_50_50_baseline": 0.25,
        "brier_skill_vs_50_50": round(1 - brier / 0.25, 6),
        "log_loss": round(log_loss, 6),
        "calibration_bins": bins,
        "sample_status": "minimum_sample_reached" if count >= MIN_EVALUATION_SAMPLES
                         else "insufficient_sample",
        "calibration_applied": False,
        "note": (
            "Research diagnostic only. This report does not recalibrate or change "
            "the displayed estimates. Rolling indicator windows remain dependent; "
            "unchanged close-to-close outcomes are excluded from directional scores, and 50/50 forecasts "
            "receive half credit for directional accuracy. A larger, multi-period out-of-sample dataset "
            "is required before fitting or publishing calibrated probabilities."
        ),
    }
