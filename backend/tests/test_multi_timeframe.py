from datetime import datetime, timezone

from app.hybrid_engine import (
    apply_higher_timeframe_confirmation,
    higher_timeframe_for,
)
from app.models import Signal


def _signal(action: str, timeframe: str) -> Signal:
    entry = 100.0
    stop = 99.0 if action == "buy" else 101.0 if action == "sell" else None
    target = 101.0 if action == "buy" else 99.0 if action == "sell" else None
    return Signal(
        symbol="BTCUSDT",
        market="crypto",
        timeframe=timeframe,
        action=action,
        directional_action=action if action in {"buy", "sell"} else "buy",
        score=80,
        entry=entry,
        stop_loss=stop,
        take_profit_1=target,
        take_profit_2=None if target is None else (102.0 if action == "buy" else 98.0),
        reasons=[],
        risk_reward=1.0 if stop is not None else None,
        adx_value=25.0 if action != "hold" else 10.0,
        trend_direction="bullish" if action == "buy" else "bearish" if action == "sell" else "mixed",
        market_regime="trending" if action != "hold" else "ranging",
        created_at=datetime.now(timezone.utc),
    )


def test_higher_timeframe_mapping_uses_only_validated_intraday_pairs():
    assert higher_timeframe_for("1m") == "5m"
    assert higher_timeframe_for("5m") == "15m"
    assert higher_timeframe_for("15m") == "1h"
    assert higher_timeframe_for("1h") == "4h"
    # Daily Yahoo futures bars are session-based and not yet safe as a fixed-boundary filter.
    assert higher_timeframe_for("4h") is None
    assert higher_timeframe_for("1d") is None


def test_conflicting_higher_timeframe_blocks_entry_and_clears_risk_levels():
    base = _signal("buy", "1h")
    higher = _signal("sell", "4h")

    result = apply_higher_timeframe_confirmation(base, higher)

    assert result.action == "hold"
    assert result.directional_action == "buy"
    assert result.timeframe_alignment == "conflict"
    assert result.higher_timeframe == "4h"
    assert result.higher_timeframe_action == "sell"
    assert result.stop_loss is None
    assert result.take_profit_1 is None
    assert result.take_profit_2 is None
    assert result.risk_reward is None


def test_aligned_higher_timeframe_confirms_base_direction():
    result = apply_higher_timeframe_confirmation(
        _signal("buy", "1h"), _signal("buy", "4h")
    )

    assert result.action == "buy"
    assert result.timeframe_alignment == "aligned"
    assert result.higher_timeframe_action == "buy"


def test_neutral_higher_timeframe_keeps_base_setup_and_discloses_missing_confirmation():
    result = apply_higher_timeframe_confirmation(
        _signal("buy", "1h"), _signal("hold", "4h")
    )

    assert result.action == "buy"
    assert result.timeframe_alignment == "neutral"
    assert result.higher_timeframe_action == "hold"
    assert result.stop_loss == 99.0
    assert result.take_profit_1 == 101.0
    assert any("هشدار چندبازه‌ای" in reason for reason in result.reasons)



def test_ranging_higher_timeframe_keeps_base_setup_with_warning():
    base = _signal("buy", "1h")
    higher = _signal("buy", "4h")
    higher.market_regime = "ranging"
    higher.adx_value = 14.5

    result = apply_higher_timeframe_confirmation(base, higher)

    assert result.action == "buy"
    assert result.timeframe_alignment == "neutral"
    assert result.stop_loss == 99.0
    assert result.take_profit_1 == 101.0
    assert result.higher_timeframe_adx == 14.5
