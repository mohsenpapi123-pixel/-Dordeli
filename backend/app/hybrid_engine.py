import math
from datetime import datetime, timezone

from .indicators import ema, rsi, atr, macd, adx
from .models import Signal
from .market_data import market_for, data_mode


MIN_ANALYSIS_CANDLES = 200


def _validate_candles(candles) -> None:
    if len(candles) < MIN_ANALYSIS_CANDLES:
        raise ValueError(
            f"At least {MIN_ANALYSIS_CANDLES} candles are required for EMA200 analysis."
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
    _validate_candles(candles)

    closes = [c.close for c in candles]
    highs = [c.high for c in candles]
    lows = [c.low for c in candles]
    volumes = [c.volume for c in candles]
    price = closes[-1]

    e20, e50, e200 = ema(closes, 20), ema(closes, 50), ema(closes, 200)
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

    if e20 > e50 > e200 and price > e200:
        bullish += 25
        reasons.append("EMA structure and price location support a bullish trend (20 > 50 > 200; price above EMA200).")
    elif e20 < e50 < e200 and price < e200:
        bearish += 25
        reasons.append("EMA structure and price location support a bearish trend (20 < 50 < 200; price below EMA200).")
    else:
        reasons.append("EMA structure or price location is mixed; trend confirmation is weak.")

    if momentum >= 55:
        bullish += 20
        reasons.append(f"RSI {momentum:.1f} supports positive momentum.")
    elif momentum <= 45:
        bearish += 20
        reasons.append(f"RSI {momentum:.1f} supports negative momentum.")
    else:
        reasons.append(f"RSI {momentum:.1f} is neutral.")

    if macd_line > macd_signal and macd_histogram > 0:
        bullish += 20
        reasons.append("MACD line is above its signal line with a positive histogram.")
    elif macd_line < macd_signal and macd_histogram < 0:
        bearish += 20
        reasons.append("MACD line is below its signal line with a negative histogram.")
    else:
        reasons.append("MACD confirmation is mixed or neutral.")

    if adx_value >= 20 and plus_di > minus_di:
        bullish += 15
        reasons.append(f"ADX {adx_value:.1f} confirms trend strength with +DI above -DI.")
    elif adx_value >= 20 and minus_di > plus_di:
        bearish += 15
        reasons.append(f"ADX {adx_value:.1f} confirms trend strength with -DI above +DI.")
    else:
        reasons.append(f"ADX {adx_value:.1f} does not confirm a strong directional trend.")

    short_return = (closes[-1] / closes[-9] - 1)
    if short_return > 0:
        bullish += 10
        reasons.append(f"Eight-candle price momentum is positive ({short_return * 100:.2f}%).")
    elif short_return < 0:
        bearish += 10
        reasons.append(f"Eight-candle price momentum is negative ({short_return * 100:.2f}%).")
    else:
        reasons.append("Eight-candle price momentum is flat.")

    if not volume_available:
        reasons.append("Volume confirmation is unavailable because the latest or average volume is zero; no volume points were added.")
    elif 0.8 <= volume_ratio <= 2.5:
        if bullish > bearish:
            bullish += 10
        elif bearish > bullish:
            bearish += 10
        reasons.append(f"Volume confirms the prevailing direction (latest/20-candle average: {volume_ratio:.2f}x).")
    else:
        reasons.append(f"Volume confirmation is weak or unusually high (latest/20-candle average: {volume_ratio:.2f}x).")

    direction = "buy" if bullish > bearish else "sell" if bearish > bullish else "hold"
    score = max(bullish, bearish)

    # Directional estimate from the same indicator ensemble, not a calibrated win probability.
    # Keep neutral/mixed markets close to 50/50 and cap the displayed edge.
    net_edge = bullish - bearish
    edge_strength = min(abs(net_edge) * 0.22, 18.0)
    trend_confirmation = min(max(adx_value - 15.0, 0.0), 35.0) / 35.0 * 4.0
    momentum_confirmation = min(abs(momentum - 50.0), 25.0) / 25.0 * 3.0
    directional_edge = min(25.0, edge_strength + trend_confirmation + momentum_confirmation)
    if score < 55 or adx_value < 15:
        directional_edge *= 0.6
    signed_edge = directional_edge if net_edge > 0 else -directional_edge if net_edge < 0 else 0.0
    probability_up = int(round(50.0 + signed_edge))
    probability_up = max(25, min(75, probability_up))
    probability_down = 100 - probability_up

    if score < 55 or momentum > 78 or momentum < 22 or volatility <= 0:
        action = "hold"
        reasons.append("Risk/quality gate rejected an entry; no trade.")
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
        action=action, score=int(min(100, score)), entry=price,
        stop_loss=stop, take_profit_1=tp1, take_profit_2=tp2,
        reasons=reasons, risk_reward=rr, created_at=datetime.now(timezone.utc),
        probability_up_pct=probability_up, probability_down_pct=probability_down,
        probability_basis="indicator_ensemble_uncalibrated",
        demo_data=(data_mode() == "demo")
    )
