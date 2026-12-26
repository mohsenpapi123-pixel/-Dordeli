import numpy as np


def ema(values, period: int) -> float:
    arr = np.asarray(values, dtype=float)
    if len(arr) == 0:
        return 0.0
    alpha = 2.0 / (period + 1.0)
    result = arr[0]
    for value in arr[1:]:
        result = alpha * value + (1 - alpha) * result
    return float(result)


def _ema_series(values, period: int) -> np.ndarray:
    arr = np.asarray(values, dtype=float)
    if len(arr) == 0:
        return np.asarray([], dtype=float)
    alpha = 2.0 / (period + 1.0)
    result = np.empty(len(arr), dtype=float)
    result[0] = arr[0]
    for index in range(1, len(arr)):
        result[index] = alpha * arr[index] + (1 - alpha) * result[index - 1]
    return result


def rsi(values, period: int = 14) -> float:
    """Return RSI using Wilder's initial SMA seed and recursive smoothing."""
    if period <= 0:
        raise ValueError("RSI period must be positive.")
    arr = np.asarray(values, dtype=float)
    if len(arr) < period + 1:
        return 50.0
    delta = np.diff(arr)
    gains = np.maximum(delta, 0.0)
    losses = np.maximum(-delta, 0.0)

    avg_gain = float(np.mean(gains[:period]))
    avg_loss = float(np.mean(losses[:period]))
    for index in range(period, len(gains)):
        avg_gain = ((avg_gain * (period - 1)) + float(gains[index])) / period
        avg_loss = ((avg_loss * (period - 1)) + float(losses[index])) / period

    if avg_loss == 0:
        return 100.0 if avg_gain > 0 else 50.0
    if avg_gain == 0:
        return 0.0
    rs = avg_gain / avg_loss
    return float(100.0 - (100.0 / (1.0 + rs)))

def atr(highs, lows, closes, period: int = 14) -> float:
    """Return the latest ATR using Wilder's smoothing."""
    if period <= 0:
        raise ValueError("ATR period must be positive.")
    h, l, c = map(lambda x: np.asarray(x, dtype=float), (highs, lows, closes))
    if len(h) != len(c) or len(l) != len(c):
        raise ValueError("ATR high, low and close arrays must have equal lengths.")
    if len(c) < period + 1:
        return 0.0

    previous = c[:-1]
    true_ranges = np.maximum(
        h[1:] - l[1:],
        np.maximum(np.abs(h[1:] - previous), np.abs(l[1:] - previous)),
    )
    value = float(np.mean(true_ranges[:period]))
    for current in true_ranges[period:]:
        value = ((value * (period - 1)) + float(current)) / period
    return value

def macd(values, fast: int = 12, slow: int = 26, signal: int = 9) -> tuple[float, float, float]:
    """Return the latest MACD line, signal line and histogram."""
    if fast <= 0 or slow <= fast or signal <= 0:
        raise ValueError("MACD periods must satisfy 0 < fast < slow and signal > 0.")
    arr = np.asarray(values, dtype=float)
    if len(arr) < slow + signal:
        return 0.0, 0.0, 0.0
    line = _ema_series(arr, fast) - _ema_series(arr, slow)
    signal_line = _ema_series(line, signal)
    latest_line = float(line[-1])
    latest_signal = float(signal_line[-1])
    return latest_line, latest_signal, latest_line - latest_signal


def adx(highs, lows, closes, period: int = 14) -> tuple[float, float, float]:
    """Return latest ADX, +DI and -DI using Wilder smoothing."""
    h, l, c = map(lambda x: np.asarray(x, dtype=float), (highs, lows, closes))
    if period <= 0:
        raise ValueError("ADX period must be positive.")
    if len(c) < period * 2 + 1 or len(h) != len(c) or len(l) != len(c):
        return 0.0, 0.0, 0.0

    previous_close = c[:-1]
    true_range = np.maximum(
        h[1:] - l[1:],
        np.maximum(np.abs(h[1:] - previous_close), np.abs(l[1:] - previous_close)),
    )
    up_move = np.diff(h)
    down_move = -np.diff(l)
    plus_dm = np.where((up_move > down_move) & (up_move > 0), up_move, 0.0)
    minus_dm = np.where((down_move > up_move) & (down_move > 0), down_move, 0.0)

    smoothed_tr = float(np.sum(true_range[:period]))
    smoothed_plus = float(np.sum(plus_dm[:period]))
    smoothed_minus = float(np.sum(minus_dm[:period]))
    dx_values = []
    latest_plus_di = latest_minus_di = 0.0

    for index in range(period, len(true_range)):
        smoothed_tr = smoothed_tr - smoothed_tr / period + float(true_range[index])
        smoothed_plus = smoothed_plus - smoothed_plus / period + float(plus_dm[index])
        smoothed_minus = smoothed_minus - smoothed_minus / period + float(minus_dm[index])
        if smoothed_tr <= 0:
            plus_di = minus_di = 0.0
        else:
            plus_di = 100.0 * smoothed_plus / smoothed_tr
            minus_di = 100.0 * smoothed_minus / smoothed_tr
        denominator = plus_di + minus_di
        dx_values.append(100.0 * abs(plus_di - minus_di) / denominator if denominator else 0.0)
        latest_plus_di, latest_minus_di = plus_di, minus_di

    if len(dx_values) < period:
        return 0.0, latest_plus_di, latest_minus_di
    adx_value = float(np.mean(dx_values[:period]))
    for value in dx_values[period:]:
        adx_value = ((adx_value * (period - 1)) + value) / period
    return adx_value, latest_plus_di, latest_minus_di
