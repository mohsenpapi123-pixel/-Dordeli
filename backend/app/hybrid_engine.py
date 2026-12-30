import math
from datetime import datetime, timezone

from .indicators import ema, rsi, atr, macd, adx
from .models import Signal
from .market_data import market_for, data_mode


# Biquote can occasionally return only 105–115 closed H4 bars after
# excluding the forming candle. A 100-period long EMA is still calculable
# with 100 bars; a 120-bar gate unnecessarily disables H4 and dependent M15/H1
# signals. Frames with >=250 bars retain the full EMA200 calculation.
MIN_ANALYSIS_CANDLES = 100
FULL_EMA_WARMUP_CANDLES = 250

HIGHER_TIMEFRAME_MAP = {
    "1m": "5m",
    "5m": "15m",
    "15m": "1h",
    "1h": "4h",
    # Yahoo futures daily bars are exchange-session based. Until their
    # completion boundary is validated, do not use them as a higher-TF filter.
    "4h": None,
    "1d": None,
}


def higher_timeframe_for(timeframe: str) -> str | None:
    if timeframe not in HIGHER_TIMEFRAME_MAP:
        raise ValueError(f"Unsupported timeframe: {timeframe}")
    return HIGHER_TIMEFRAME_MAP[timeframe]


def apply_higher_timeframe_confirmation(base_signal: Signal, higher_signal: Signal) -> Signal:
    """Use higher timeframe as a confidence filter; neutral is disclosed, conflict blocks entry."""
    base_signal.higher_timeframe = higher_signal.timeframe
    base_signal.higher_timeframe_action = higher_signal.action
    base_signal.higher_timeframe_trend = higher_signal.trend_direction
    base_signal.higher_timeframe_adx = higher_signal.adx_value

    if base_signal.action not in {"buy", "sell"}:
        base_signal.timeframe_alignment = "neutral"
        base_signal.reasons.append(
            f"تایم‌فریم بالاتر {higher_signal.timeframe} بررسی شد؛ سیگنال پایه جهت قابل معامله ندارد."
        )
        return base_signal

    if higher_signal.market_regime != "trending":
        base_signal.timeframe_alignment = "neutral"
        # A neutral higher timeframe is not a contradiction. Keep the base
        # setup and its calculated risk levels, but disclose the missing confirmation.
        base_signal.reasons.append(
            f"هشدار چندبازه‌ای: روند تایم‌فریم بالاتر {higher_signal.timeframe} "
            f"خنثی است (ADX={higher_signal.adx_value:.1f})؛ جهت پایه حفظ شده اما تأیید کامل نیست."
        )
    elif higher_signal.action in {"buy", "sell"} and higher_signal.action != base_signal.action:
        base_signal.timeframe_alignment = "conflict"
        base_signal.action = "hold"
        base_signal.stop_loss = None
        base_signal.take_profit_1 = None
        base_signal.take_profit_2 = None
        base_signal.risk_reward = None
        base_signal.reasons.append(
            f"فیلتر چندبازه‌ای فعال شد: جهت تایم‌فریم بالاتر "
            f"{higher_signal.timeframe} خلاف جهت است؛ ورود جدید رد شد."
        )
    elif (
        higher_signal.action == base_signal.action
        and higher_signal.trend_direction == ("bullish" if base_signal.action == "buy" else "bearish")
    ):
        base_signal.timeframe_alignment = "aligned"
        base_signal.reasons.append(
            f"تأیید چندبازه‌ای: جهت {base_signal.action} در تایم‌فریم بالاتر "
            f"{higher_signal.timeframe} نیز همسو است و ADX={higher_signal.adx_value:.1f}."
        )
    else:
        base_signal.timeframe_alignment = "neutral"
        # Direction is not contradicted, but the higher-timeframe trend is not
        # strong enough to count as confirmation. Preserve the base setup with a warning.
        base_signal.reasons.append(
            f"هشدار چندبازه‌ای: جهت یا قدرت روند در تایم‌فریم بالاتر {higher_signal.timeframe} "
            "به اندازه کافی تأیید نشد؛ این مورد ریسک تحلیل را افزایش می‌دهد."
        )
    return base_signal



def _validate_candles(candles, timeframe: str) -> None:
    # The live provider may return fewer than 200 closed bars on some frames.
    # The engine switches to EMA100 below FULL_EMA_WARMUP_CANDLES, so 100 is
    # the true minimum needed for its longest indicator on every supported TF.
    minimum = MIN_ANALYSIS_CANDLES
    if len(candles) < minimum:
        raise ValueError(
            f"At least {minimum} closed candles are required for {timeframe} analysis; "
            f"received {len(candles)}."
        )

    previous_timestamp = None
    for candle in candles:
        values = (candle.open, candle.high, candle.low, candle.close, candle.volume)
        if not all(math.isfinite(value) for value in values):
            raise ValueError("Candle values must be finite.")
        if candle.open <= 0 or candle.high <= 0 or candle.low <= 0 or candle.close <= 0:
            raise ValueError("Candle prices must be positive.")
        if candle.volume < 0:
            raise ValueError("Candle volume cannot be negative.")
        if candle.high < max(candle.open, candle.close, candle.low):
            raise ValueError("Candle OHLC values are inconsistent.")
        if candle.low > min(candle.open, candle.close, candle.high):
            raise ValueError("Candle OHLC values are inconsistent.")
        if previous_timestamp is not None and candle.timestamp <= previous_timestamp:
            raise ValueError("Candle timestamps must be strictly increasing.")
        previous_timestamp = candle.timestamp


def analyze(symbol: str, timeframe: str, candles) -> Signal:
    """Production analysis delegates exclusively to the unified ORBIT BOS-Retest rules."""
    from .orbit_strategy import analyze_orbit
    _validate_candles(candles, timeframe)
    return analyze_orbit(symbol, timeframe, candles)
