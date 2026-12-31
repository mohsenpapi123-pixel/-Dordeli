from datetime import datetime, timedelta, timezone

import pytest

from app.models import Candle
from app.orbit_strategy import analyze_orbit, _directional_percentages



@pytest.mark.parametrize(
    ("buy_points", "sell_points", "expected"),
    [
        (80, 60, (60, 40)),
        (60, 80, (40, 60)),
        (75, 75, (50, 50)),
        (100, 0, (100, 0)),
        (0, 100, (0, 100)),
    ],
)
def test_directional_percentages_use_score_difference(buy_points, sell_points, expected):
    assert _directional_percentages(buy_points, sell_points) == expected

def _setup(side):
    start = datetime(2025, 1, 1, tzinfo=timezone.utc)
    rows = []
    # 258 bars establish valid history; the following 40 bars form a fixed range.
    for i in range(258):
        close = 100.0 + i * 0.1
        rows.append(Candle(
            timestamp=start + timedelta(minutes=15 * i),
            open=close - 0.05, high=close + 0.1,
            low=close - 0.1, close=close, volume=10.0,
        ))
    for i in range(40):
        rows.append(Candle(
            timestamp=start + timedelta(minutes=15 * (258 + i)),
            open=125.7, high=126.0, low=125.0, close=125.8, volume=10.0,
        ))
    if side == "buy":
        rows.append(Candle(timestamp=start + timedelta(minutes=15 * 298),
                           open=125.8, high=127.0, low=125.7, close=126.5, volume=10.0))
        rows.append(Candle(timestamp=start + timedelta(minutes=15 * 299),
                           open=126.1, high=126.7, low=125.9, close=126.4, volume=10.0))
    else:
        rows.append(Candle(timestamp=start + timedelta(minutes=15 * 298),
                           open=125.8, high=125.9, low=124.0, close=124.5, volume=10.0))
        rows.append(Candle(timestamp=start + timedelta(minutes=15 * 299),
                           open=124.8, high=125.1, low=124.0, close=124.2, volume=10.0))
    return rows


@pytest.mark.parametrize("side", ["buy", "sell"])
def test_orbit_strategy_requires_bos_retest_ema_and_adx(monkeypatch, side):
    import app.orbit_strategy as strategy

    monkeypatch.setattr(strategy, "ema", lambda values, period: (130.0 if period == 50 else 120.0) if side == "buy" else (110.0 if period == 50 else 130.0))
    monkeypatch.setattr(strategy, "adx", lambda *args: (30.0, 35.0, 10.0))
    monkeypatch.setattr(strategy, "atr", lambda *args: 1.0)

    result = analyze_orbit("XAUUSD", "15m", _setup(side))

    assert result.action == side
    assert result.score == 100
    assert any("EMA200=" in reason for reason in result.reasons)
    assert result.probability_basis == "orbit_rule_confluence_uncalibrated"
    assert result.probability_up_pct + result.probability_down_pct == 100
    assert result.stop_loss is not None
    assert result.take_profit_1 is not None
    assert result.take_profit_2 is not None
    assert result.take_profit_3 is not None
    if side == "buy":
        assert result.entry < result.take_profit_1 < result.take_profit_2 < result.take_profit_3
    else:
        assert result.entry > result.take_profit_1 > result.take_profit_2 > result.take_profit_3


def test_orbit_strategy_does_not_enter_without_immediate_retest(monkeypatch):
    import app.orbit_strategy as strategy

    rows = _setup("buy")
    rows[-1].low = 126.1  # Never revisits the broken resistance at 126.0.
    monkeypatch.setattr(strategy, "ema", lambda values, period: 130.0 if period == 50 else 120.0)
    monkeypatch.setattr(strategy, "adx", lambda *args: (30.0, 35.0, 10.0))
    monkeypatch.setattr(strategy, "atr", lambda *args: 1.0)

    result = analyze_orbit("XAUUSD", "15m", rows)

    assert result.action == "hold"
    assert result.stop_loss is None
    assert result.take_profit_1 is None
    assert result.take_profit_3 is None


def test_orbit_strategy_uses_ema100_fallback_with_short_provider_history(monkeypatch):
    import app.orbit_strategy as strategy

    periods = []
    def tracked_ema(values, period):
        periods.append(period)
        return 130.0 if period == 50 else 120.0

    monkeypatch.setattr(strategy, "ema", tracked_ema)
    monkeypatch.setattr(strategy, "adx", lambda *args: (30.0, 35.0, 10.0))
    monkeypatch.setattr(strategy, "atr", lambda *args: 1.0)

    # 150 candles represent the shorter H4 history returned by the live CFD feed.
    result = analyze_orbit("XAUUSD", "4h", _setup("buy")[-150:])

    assert result.action == "buy"
    assert periods == [50, 100]
    assert any("EMA100=" in reason for reason in result.reasons)


def test_orbit_strategy_requires_at_least_100_closed_candles():
    with pytest.raises(ValueError, match="At least 100 closed candles"):
        analyze_orbit("XAUUSD", "15m", _setup("buy")[:99])
