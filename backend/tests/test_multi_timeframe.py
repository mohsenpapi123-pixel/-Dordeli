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
        symbol="BTCUSDT", market="crypto", timeframe=timeframe, action=action,
        directional_action=action if action in {"buy", "sell"} else "buy",
        score=80, entry=entry, stop_loss=stop, take_profit_1=target,
        take_profit_2=None if target is None else (102.0 if action == "buy" else 98.0),
        reasons=[], risk_reward=1.0 if stop is not None else None,
        adx_value=25.0 if action != "hold" else 10.0,
        trend_direction="bullish" if action == "buy" else "bearish" if action == "sell" else "mixed",
        market_regime="trending" if action != "hold" else "ranging",
        created_at=datetime.now(timezone.utc),
    )


def test_legacy_higher_timeframe_mapping_remains_valid_for_supported_pairs():
    assert higher_timeframe_for("1m") == "5m"
    assert higher_timeframe_for("5m") == "15m"
    assert higher_timeframe_for("15m") == "1h"
    assert higher_timeframe_for("1h") == "4h"
    assert higher_timeframe_for("4h") is None
    assert higher_timeframe_for("1d") is None


def test_conflicting_single_higher_timeframe_helper_still_blocks_entry():
    result = apply_higher_timeframe_confirmation(_signal("buy", "1h"), _signal("sell", "4h"))
    assert result.action == "hold"
    assert result.directional_action == "buy"
    assert result.timeframe_alignment == "conflict"
    assert result.higher_timeframe == "4h"
    assert result.stop_loss is None
    assert result.take_profit_1 is None
    assert result.take_profit_2 is None
    assert result.risk_reward is None


def test_aligned_single_higher_timeframe_helper_confirms_base_direction():
    result = apply_higher_timeframe_confirmation(_signal("buy", "1h"), _signal("buy", "4h"))
    assert result.action == "buy"
    assert result.timeframe_alignment == "aligned"


def test_neutral_single_higher_timeframe_helper_keeps_base_setup():
    result = apply_higher_timeframe_confirmation(_signal("buy", "1h"), _signal("hold", "4h"))
    assert result.action == "buy"
    assert result.timeframe_alignment == "neutral"
    assert result.stop_loss == 99.0
    assert any("هشدار چندبازه‌ای" in reason for reason in result.reasons)


def test_five_frame_stack_is_exactly_requested_order():
    from app.main import _MTF_ORDER, _TREND_FRAMES
    assert _MTF_ORDER == ("15m", "30m", "1h", "4h", "1d")
    assert tuple(frame for frame, _ in _TREND_FRAMES) == _MTF_ORDER


def test_signal_model_carries_multi_timeframe_results():
    signal = _signal("buy", "15m")
    assert signal.multi_timeframe == []
