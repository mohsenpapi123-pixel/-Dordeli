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
    _validate_candles(candles, timeframe)

    closes = [c.close for c in candles]
    highs = [c.high for c in candles]
    lows = [c.low for c in candles]
    volumes = [c.volume for c in candles]
    price = closes[-1]

    long_ema_period = 200 if len(closes) >= FULL_EMA_WARMUP_CANDLES else 100
    e20, e50 = ema(closes, 20), ema(closes, 50)
    e_long = ema(closes, long_ema_period)
    momentum = rsi(closes)
    volatility = atr(highs, lows, closes)
    macd_line, macd_signal, macd_histogram = macd(closes)
    adx_value, plus_di, minus_di = adx(highs, lows, closes)
    avg_volume = sum(volumes[-20:]) / 20
    volume_available = avg_volume > 0 and volumes[-1] > 0
    volume_ratio = volumes[-1] / avg_volume if volume_available else None

    # Explainable ensemble. Weights total 100; this score is not a win probability.
    bullish = 0
    bearish = 0
    reasons = []

    if e20 > e50 > e_long and price > e_long:
        bullish += 25
        reasons.append(f"ساختار میانگین‌های نمایی و موقعیت قیمت، روند صعودی را تأیید می‌کند (EMA20 بالاتر از EMA50 و EMA50 بالاتر از EMA{long_ema_period}؛ قیمت بالاتر از EMA{long_ema_period} است).")
    elif e20 < e50 < e_long and price < e_long:
        bearish += 25
        reasons.append(f"ساختار میانگین‌های نمایی و موقعیت قیمت، روند نزولی را تأیید می‌کند (EMA20 پایین‌تر از EMA50 و EMA50 پایین‌تر از EMA{long_ema_period}؛ قیمت پایین‌تر از EMA{long_ema_period} است).")
    else:
        reasons.append("ساختار میانگین‌های نمایی یا موقعیت قیمت یکدست نیست؛ تأیید روند ضعیف است.")

    if momentum >= 55:
        bullish += 20
        reasons.append(f"شاخص قدرت نسبی (RSI) برابر {momentum:.1f} است و از مومنتوم مثبت حمایت می‌کند.")
    elif momentum <= 45:
        bearish += 20
        reasons.append(f"شاخص قدرت نسبی (RSI) برابر {momentum:.1f} است و از مومنتوم منفی حمایت می‌کند.")
    else:
        reasons.append(f"شاخص قدرت نسبی (RSI) برابر {momentum:.1f} و در محدوده خنثی است.")

    if macd_line > macd_signal and macd_histogram > 0:
        bullish += 20
        reasons.append("خط MACD بالاتر از خط سیگنال قرار دارد و هیستوگرام مثبت است.")
    elif macd_line < macd_signal and macd_histogram < 0:
        bearish += 20
        reasons.append("خط MACD پایین‌تر از خط سیگنال قرار دارد و هیستوگرام منفی است.")
    else:
        reasons.append("تأیید اندیکاتور MACD متناقض یا خنثی است.")

    if adx_value >= 20 and plus_di > minus_di:
        bullish += 15
        reasons.append(f"شاخص ADX برابر {adx_value:.1f} قدرت روند را تأیید می‌کند و DI+ بالاتر از DI- است.")
    elif adx_value >= 20 and minus_di > plus_di:
        bearish += 15
        reasons.append(f"شاخص ADX برابر {adx_value:.1f} قدرت روند را تأیید می‌کند و DI- بالاتر از DI+ است.")
    else:
        reasons.append(f"شاخص ADX برابر {adx_value:.1f} قدرت کافی برای تأیید روند جهت‌دار را نشان نمی‌دهد.")

    short_return = (closes[-1] / closes[-9] - 1)
    # Ignore tiny changes that are below a fraction of normal ATR noise.
    momentum_noise_floor = max(0.00005, (volatility / price) * 0.10)
    if short_return > momentum_noise_floor:
        bullish += 10
        reasons.append(f"مومنتوم قیمت در ۸ کندل اخیر مثبت است ({short_return * 100:.2f}٪).")
    elif short_return < -momentum_noise_floor:
        bearish += 10
        reasons.append(f"مومنتوم قیمت در ۸ کندل اخیر منفی است ({short_return * 100:.2f}٪).")
    else:
        reasons.append(
            f"مومنتوم قیمت در ۸ کندل اخیر خنثی و در محدوده نویز است ({short_return * 100:.2f}٪؛ "
            f"آستانه نویز ±{momentum_noise_floor * 100:.3f}٪)."
        )

    if not volume_available:
        reasons.append("تأیید حجم در دسترس نیست؛ حجم کندل آخر یا میانگین حجم صفر است و امتیازی بابت حجم اضافه نشده است.")
    elif 0.8 <= volume_ratio <= 2.5:
        if bullish > bearish:
            bullish += 10
        elif bearish > bullish:
            bearish += 10
        reasons.append(f"حجم معاملات جهت غالب را تأیید می‌کند (حجم آخرین کندل نسبت به میانگین ۲۰ کندل: {volume_ratio:.2f} برابر).")
    else:
        reasons.append(f"تأیید حجم ضعیف یا به‌طور غیرعادی زیاد است (حجم آخرین کندل نسبت به میانگین ۲۰ کندل: {volume_ratio:.2f} برابر).")

    direction = "buy" if bullish > bearish else "sell" if bearish > bullish else "hold"
    score = max(bullish, bearish)

    trend_direction = (
        "bullish" if e20 > e50 > e_long and price > e_long
        else "bearish" if e20 < e50 < e_long and price < e_long
        else "mixed"
    )
    market_regime = "trending" if adx_value >= 20 else "ranging"
    net_edge = bullish - bearish

    # A direction is always selected, but a tie-breaker is explicitly low-confidence.
    # Prefer the EMA trend, then MACD, DI, RSI and finally the last closed-candle move.
    if bullish > bearish:
        directional_action = "buy"
    elif bearish > bullish:
        directional_action = "sell"
    elif trend_direction == "bullish":
        directional_action = "buy"
    elif trend_direction == "bearish":
        directional_action = "sell"
    elif macd_histogram != 0:
        directional_action = "buy" if macd_histogram > 0 else "sell"
    elif plus_di != minus_di:
        directional_action = "buy" if plus_di > minus_di else "sell"
    elif momentum != 50:
        directional_action = "buy" if momentum > 50 else "sell"
    else:
        directional_action = "buy" if closes[-1] >= closes[-2] else "sell"

    # Directional estimate from the same weighted indicator ensemble. This is
    # an uncalibrated analysis estimate, never a measured win probability.
    edge_strength = min(abs(net_edge) * 0.22, 18.0)
    trend_confirmation = min(max(adx_value - 15.0, 0.0), 35.0) / 35.0 * 4.0
    momentum_confirmation = min(abs(momentum - 50.0), 25.0) / 25.0 * 3.0
    directional_edge = min(25.0, edge_strength + trend_confirmation + momentum_confirmation)
    if score < 55 or adx_value < 15 or bullish == bearish:
        directional_edge *= 0.6
    signed_edge = directional_edge if directional_action == "buy" else -directional_edge
    probability_up = int(round(50.0 + signed_edge))
    probability_up = max(25, min(75, probability_up))
    probability_down = 100 - probability_up

    if score < 55 or momentum > 78 or momentum < 22 or volatility <= 0:
        action = "hold"
        reasons.append("فیلتر مدیریت ریسک و کیفیت، ورود را تأیید نکرد؛ فعلاً معامله‌ای پیشنهاد نمی‌شود.")
    else:
        action = direction

    stop_distance = max(volatility * 1.5, price * 0.001)
    if action == "buy":
        stop = price - stop_distance
        tp1, tp2 = price + stop_distance, price + stop_distance * 2
    elif action == "sell":
        stop = price + stop_distance
        tp1, tp2 = price - stop_distance, price - stop_distance * 2
    else:
        stop = tp1 = tp2 = None

    rr = 1.0 if action != "hold" else None
    return Signal(
        symbol=symbol, market=market_for(symbol), timeframe=timeframe,
        action=action, directional_action=directional_action,
        score=int(min(100, score)), entry=price,
        stop_loss=stop, take_profit_1=tp1, take_profit_2=tp2,
        reasons=reasons, risk_reward=rr, created_at=datetime.now(timezone.utc),
        probability_up_pct=probability_up, probability_down_pct=probability_down,
        probability_basis="indicator_ensemble_uncalibrated",
        demo_data=(data_mode() == "demo"),
        adx_value=round(float(adx_value), 2),
        trend_direction=trend_direction,
        market_regime=market_regime,
    )
