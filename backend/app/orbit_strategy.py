"""ORBIT's production strategy: 40-bar BOS, one-bar retest, EMA50/EMA200 (EMA100 fallback) and ADX14.

All calculations use completed candles only. The reported percentages are rule-confluence
scores, not calibrated probabilities of profit or win rates.
"""
from datetime import datetime, timezone

from .indicators import adx, atr, ema
from .market_data import data_mode, market_for
from .models import Signal


MIN_CANDLES = 100
FULL_EMA_WARMUP_CANDLES = 250
LOOKBACK = 40
ADX_MINIMUM = 25.0


def _directional_percentages(buy_points: int, sell_points: int) -> tuple[int, int]:
    """Map the BUY-vs-SELL rule-score difference to a balanced 0–100 directional estimate."""
    difference = max(-100, min(100, buy_points - sell_points))
    probability_up = max(0, min(100, 50 + int(round(difference / 2))))
    return probability_up, 100 - probability_up


def analyze_orbit(symbol: str, timeframe: str, candles) -> Signal:
    if len(candles) < MIN_CANDLES:
        raise ValueError(
            f"At least {MIN_CANDLES} closed candles are required for ORBIT BOS-Retest "
            f"analysis on {timeframe}; received {len(candles)}."
        )

    opens = [float(c.open) for c in candles]
    highs = [float(c.high) for c in candles]
    lows = [float(c.low) for c in candles]
    closes = [float(c.close) for c in candles]
    price = closes[-1]
    volatility = atr(highs, lows, closes, 14)
    ema50 = ema(closes, 50)
    # Use the full EMA200 only when enough history exists to warm it up.
    # Short provider windows (notably Biquote H4) use the documented EMA100
    # fallback rather than presenting a poorly warmed EMA200 as reliable.
    long_ema_period = 200 if len(closes) >= FULL_EMA_WARMUP_CANDLES else 100
    long_ema = ema(closes, long_ema_period)
    adx_value, plus_di, minus_di = adx(highs, lows, closes, 14)

    # The penultimate candle is the BOS candle. The last candle is the
    # immediately following retest/confirmation candle. The 40-bar range
    # excludes both candles, preventing look-ahead and moving-level errors.
    prior_highs = highs[-(LOOKBACK + 2):-2]
    prior_lows = lows[-(LOOKBACK + 2):-2]
    resistance = max(prior_highs)
    support = min(prior_lows)
    breakout_close = closes[-2]
    confirmation_open = opens[-1]
    confirmation_close = closes[-1]

    buy_bos = breakout_close > resistance
    sell_bos = breakout_close < support
    buy_retest = lows[-1] <= resistance and confirmation_close > resistance
    sell_retest = highs[-1] >= support and confirmation_close < support
    bullish_candle = confirmation_close > confirmation_open
    bearish_candle = confirmation_close < confirmation_open
    buy_ema = ema50 > long_ema and confirmation_close > long_ema
    sell_ema = ema50 < long_ema and confirmation_close < long_ema
    strong_trend = adx_value >= ADX_MINIMUM

    buy_points = (
        (25 if buy_bos else 0)
        + (25 if buy_retest else 0)
        + (10 if bullish_candle else 0)
        + (25 if buy_ema else 0)
        + (15 if strong_trend else 0)
    )
    sell_points = (
        (25 if sell_bos else 0)
        + (25 if sell_retest else 0)
        + (10 if bearish_candle else 0)
        + (25 if sell_ema else 0)
        + (15 if strong_trend else 0)
    )

    action = "buy" if buy_points == 100 else "sell" if sell_points == 100 else "hold"
    # Use the difference between both sides, not the winning side's raw score.
    # A near tie must stay near 50/50 instead of displaying a misleading 80–90%.
    probability_up, probability_down = _directional_percentages(buy_points, sell_points)
    score = max(buy_points, sell_points)

    reasons = [
        f"استراتژی واحد ORBIT روی {timeframe}: شکست سقف/کف ۴۰ کندل بسته‌شده قبل از کندل شکست.",
        f"BOS خرید: {'تأیید شد' if buy_bos else 'تأیید نشد'}؛ BOS فروش: {'تأیید شد' if sell_bos else 'تأیید نشد'}.",
        f"پولبک کندل بلافاصله بعد از شکست: BUY {'تأیید شد' if buy_retest else 'تأیید نشد'}؛ SELL {'تأیید شد' if sell_retest else 'تأیید نشد'}.",
        f"کندل تأیید: {'صعودی' if bullish_candle else 'غیرصعودی'} / {'نزولی' if bearish_candle else 'غیرنزولی'}.",
        f"EMA50={ema50:.6f} و EMA{long_ema_period}={long_ema:.6f}؛ فیلتر BUY {'معتبر' if buy_ema else 'نامعتبر'} و فیلتر SELL {'معتبر' if sell_ema else 'نامعتبر'}.",
        f"ADX14={adx_value:.2f}؛ حداقل لازم 25 است ({'تأیید شد' if strong_trend else 'تأیید نشد'}).",
        f"امتیاز همگرایی قواعد: BUY={buy_points}/100، SELL={sell_points}/100؛ این اعداد احتمال برد نیستند.",
    ]
    if action == "hold":
        reasons.append("همه شروط ورود هم‌زمان برقرار نیستند؛ سیگنال ورود صادر نشد.")
    else:
        reasons.append(
            f"تمام شروط {action.upper()} برقرار است. قیمت ورود مرجع، بسته‌شدن کندل تأیید است؛ "
            "اجرای نظری در شروع کندل بعدی انجام می‌شود."
        )

    stop = tp1 = tp2 = tp3 = rr = None
    if action in {"buy", "sell"} and volatility > 0:
        distance = max(volatility * 1.5, price * 0.001)
        if action == "buy":
            stop, tp1, tp2, tp3 = price - distance, price + distance, price + 2 * distance, price + 3 * distance
        else:
            stop, tp1, tp2, tp3 = price + distance, price - distance, price - 2 * distance, price - 3 * distance
        rr = 1.0

    trend = "bullish" if ema50 > long_ema else "bearish" if ema50 < long_ema else "mixed"
    return Signal(
        symbol=symbol,
        market=market_for(symbol),
        timeframe=timeframe,
        action=action,
        directional_action=("buy" if buy_points > sell_points else "sell" if sell_points > buy_points else None),
        score=int(score),
        entry=price,
        stop_loss=stop,
        take_profit_1=tp1,
        take_profit_2=tp2,
        take_profit_3=tp3,
        reasons=reasons,
        risk_reward=rr,
        probability_up_pct=probability_up,
        probability_down_pct=probability_down,
        probability_basis="orbit_rule_confluence_uncalibrated",
        created_at=datetime.now(timezone.utc),
        demo_data=(data_mode() == "demo"),
        adx_value=round(float(adx_value), 2),
        trend_direction=trend,
        market_regime="trending" if strong_trend else "ranging",
    )
