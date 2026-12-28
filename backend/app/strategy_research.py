"""Research-only comparison of independent rule-based strategies.

This module never changes the production signal engine. Each strategy is evaluated
with the same conservative execution simulator and transaction-cost assumptions.
"""
from types import SimpleNamespace

from .backtest import run_backtest
from .indicators import adx, atr, ema, rsi


STRATEGIES = (
    "baseline_ensemble",
    "ema_trend",
    "rsi_reversion",
    "channel_breakout",
    "trend_pullback",
    "ema_macd_pullback",
    "bollinger_rsi_reentry",
    "donchian_atr_breakout",
    "orbit_structure_retest",
    "orbit_trend_reclaim",
    "adx_range_expansion",
    "keltner_trend_breakout",
)


def _strategy_signal(strategy, symbol, timeframe, history):
    closes = [c.close for c in history]
    highs = [c.high for c in history]
    lows = [c.low for c in history]
    price = closes[-1]
    volatility = atr(highs, lows, closes)
    if volatility <= 0 or price <= 0:
        return SimpleNamespace(action="hold", entry=price, stop_loss=None, score=0)

    side = None
    score = 0
    if strategy == "ema_trend":
        fast, medium, slow = ema(closes, 20), ema(closes, 50), ema(closes, 200)
        strength, plus_di, minus_di = adx(highs, lows, closes)
        if fast > medium > slow and price > fast and strength >= 18 and plus_di > minus_di:
            side, score = 1, 70
        elif fast < medium < slow and price < fast and strength >= 18 and minus_di > plus_di:
            side, score = -1, 70
    elif strategy == "rsi_reversion":
        momentum = rsi(closes)
        strength, _, _ = adx(highs, lows, closes)
        # Only fade extremes in a non-trending regime; avoids blindly
        # counter-trading strong directional markets.
        if strength < 25 and momentum <= 30:
            side, score = 1, 65
        elif strength < 25 and momentum >= 70:
            side, score = -1, 65
    elif strategy == "channel_breakout":
        if len(history) >= 21:
            prior_high = max(c.high for c in history[-21:-1])
            prior_low = min(c.low for c in history[-21:-1])
            strength, _, _ = adx(highs, lows, closes)
            if price > prior_high and strength >= 18:
                side, score = 1, 70
            elif price < prior_low and strength >= 18:
                side, score = -1, 70
    elif strategy == "trend_pullback":
        # M5 hypothesis: aligned EMA trend + ADX/DMI filter + RSI pullback recovery.
        if len(closes) >= 205:
            fast, medium, slow = ema(closes, 20), ema(closes, 50), ema(closes, 200)
            strength, plus_di, minus_di = adx(highs, lows, closes)
            current_rsi = rsi(closes)
            previous_rsi = rsi(closes[:-1])
            prior_high = max(c.high for c in history[-4:-1])
            prior_low = min(c.low for c in history[-4:-1])
            bullish = fast > medium > slow and price > slow and strength >= 20 and plus_di > minus_di
            bearish = fast < medium < slow and price < slow and strength >= 20 and minus_di > plus_di
            if bullish and previous_rsi < 45 <= current_rsi and price > fast and price > prior_high:
                side, score = 1, 75
            elif bearish and previous_rsi > 55 >= current_rsi and price < fast and price < prior_low:
                side, score = -1, 75
    elif strategy == "ema_macd_pullback":
        # Enter on a close reclaiming EMA20 in the direction of the 50/200 trend.
        if len(closes) >= 205:
            fast, medium, slow = ema(closes, 20), ema(closes, 50), ema(closes, 200)
            previous_fast = ema(closes[:-1], 20)
            strength, plus_di, minus_di = adx(highs, lows, closes)
            current_macd = closes[-1] - closes[-2]
            # MACD histogram is used as momentum confirmation, not a second trend vote.
            from .indicators import macd
            _, _, histogram = macd(closes)
            bullish = medium > slow and strength >= 18 and plus_di > minus_di
            bearish = medium < slow and strength >= 18 and minus_di > plus_di
            if bullish and closes[-2] <= previous_fast and price > fast and histogram > 0:
                side, score = 1, 72
            elif bearish and closes[-2] >= previous_fast and price < fast and histogram < 0:
                side, score = -1, 72
    elif strategy == "bollinger_rsi_reentry":
        # Fade a confirmed re-entry from an outer Bollinger band only in a quiet regime.
        if len(closes) >= 30:
            import math
            current_window = closes[-20:]
            previous_window = closes[-21:-1]
            current_mean = sum(current_window) / 20
            previous_mean = sum(previous_window) / 20
            current_sd = math.sqrt(sum((x - current_mean) ** 2 for x in current_window) / 20)
            previous_sd = math.sqrt(sum((x - previous_mean) ** 2 for x in previous_window) / 20)
            current_lower, current_upper = current_mean - 2 * current_sd, current_mean + 2 * current_sd
            previous_lower, previous_upper = previous_mean - 2 * previous_sd, previous_mean + 2 * previous_sd
            current_rsi, previous_rsi = rsi(closes), rsi(closes[:-1])
            strength, _, _ = adx(highs, lows, closes)
            if strength < 22 and closes[-2] <= previous_lower and price > current_lower and previous_rsi < 35 and current_rsi >= 35:
                side, score = 1, 68
            elif strength < 22 and closes[-2] >= previous_upper and price < current_upper and previous_rsi > 65 and current_rsi <= 65:
                side, score = -1, 68
    elif strategy == "donchian_atr_breakout":
        # Breakout of a prior 20-bar channel with directional trend confirmation.
        if len(history) >= 205:
            prior_high = max(c.high for c in history[-21:-1])
            prior_low = min(c.low for c in history[-21:-1])
            medium, slow = ema(closes, 50), ema(closes, 200)
            strength, plus_di, minus_di = adx(highs, lows, closes)
            if price > prior_high and medium > slow and strength >= 18 and plus_di > minus_di:
                side, score = 1, 73
            elif price < prior_low and medium < slow and strength >= 18 and minus_di > plus_di:
                side, score = -1, 73
    elif strategy == "adx_range_expansion":
        # Index-oriented hypothesis: shorter Donchian expansion with a rising
        # ADX regime filter and 50/200 trend alignment. The channel excludes
        # the signal candle to avoid look-ahead.
        if len(history) >= 205:
            prior_high = max(c.high for c in history[-11:-1])
            prior_low = min(c.low for c in history[-11:-1])
            medium, slow = ema(closes, 50), ema(closes, 200)
            strength, plus_di, minus_di = adx(highs, lows, closes)
            prior_strength, _, _ = adx(highs[:-1], lows[:-1], closes[:-1])
            rising_adx = strength >= 18 and strength > prior_strength
            if price > prior_high and medium > slow and rising_adx and plus_di > minus_di:
                side, score = 1, 74
            elif price < prior_low and medium < slow and rising_adx and minus_di > plus_di:
                side, score = -1, 74
    elif strategy == "keltner_trend_breakout":
        # Volatility-channel expansion in the direction of the 50/200 trend.
        # Require a prior close inside the prior Keltner band and a current
        # close outside the current band, plus directional ADX confirmation.
        if len(history) >= 205:
            from .indicators import atr as calc_atr
            medium, slow = ema(closes, 50), ema(closes, 200)
            current_atr = calc_atr(highs, lows, closes)
            previous_atr = calc_atr(highs[:-1], lows[:-1], closes[:-1])
            current_mid, previous_mid = ema(closes, 20), ema(closes[:-1], 20)
            current_upper = current_mid + 1.5 * current_atr
            current_lower = current_mid - 1.5 * current_atr
            previous_upper = previous_mid + 1.5 * previous_atr
            previous_lower = previous_mid - 1.5 * previous_atr
            strength, plus_di, minus_di = adx(highs, lows, closes)
            bullish = medium > slow and strength >= 16 and plus_di > minus_di
            bearish = medium < slow and strength >= 16 and minus_di > plus_di
            if bullish and closes[-2] <= previous_upper and price > current_upper:
                side, score = 1, 74
            elif bearish and closes[-2] >= previous_lower and price < current_lower:
                side, score = -1, 74
    elif strategy == "orbit_structure_retest":
        # ORBIT Structure-Retest (OSR): trend + directional strength +
        # confirmed range break + first controlled retest + rejection close.
        # The breakout must be in completed history; the current candle is
        # only the retest candle, avoiding same-bar breakout/retest lookahead.
        if len(history) >= 230:
            fast, medium, slow = ema(closes, 20), ema(closes, 50), ema(closes, 200)
            prior_fast = ema(closes[:-5], 20)
            strength, plus_di, minus_di = adx(highs, lows, closes)
            momentum = rsi(closes)
            candle_range = max(highs[-1] - lows[-1], price * 1e-9)
            close_location = (price - lows[-1]) / candle_range
            bullish_trend = (
                fast > medium > slow and fast > prior_fast
                and strength >= 18 and strength <= 38
                and plus_di > minus_di and 50 <= momentum <= 68
                and price >= fast and price - fast <= 1.5 * volatility
            )
            bearish_trend = (
                fast < medium < slow and fast < prior_fast
                and strength >= 18 and strength <= 38
                and minus_di > plus_di and 32 <= momentum <= 50
                and price <= fast and fast - price <= 1.5 * volatility
            )
            long_setup = short_setup = False
            # Only the first six completed bars after a 20-bar range break
            # are eligible for a retest. The breakout level is frozen at
            # the prior range, never recalculated using the retest candle.
            for breakout_index in range(max(20, len(history) - 7), len(history) - 1):
                prior = history[breakout_index - 20:breakout_index]
                if len(prior) != 20:
                    continue
                ceiling = max(c.high for c in prior)
                floor = min(c.low for c in prior)
                breakout_close = closes[breakout_index]
                held_after_break = all(
                    closes[k] >= ceiling for k in range(breakout_index + 1, len(history) - 1)
                )
                held_after_break_short = all(
                    closes[k] <= floor for k in range(breakout_index + 1, len(history) - 1)
                )
                if (
                    bullish_trend and breakout_close > ceiling + 0.10 * volatility
                    and held_after_break and lows[-1] <= ceiling + 0.30 * volatility
                    and price > ceiling and close_location >= 0.60
                    and closes[-1] > closes[-2]
                ):
                    long_setup = True
                    break
                if (
                    bearish_trend and breakout_close < floor - 0.10 * volatility
                    and held_after_break_short and highs[-1] >= floor - 0.30 * volatility
                    and price < floor and close_location <= 0.40
                    and closes[-1] < closes[-2]
                ):
                    short_setup = True
                    break
            if long_setup:
                structure_stop = min(lows[-8:]) - 0.15 * volatility
                risk = price - structure_stop
                if 0.60 * volatility <= risk <= 2.0 * volatility:
                    side, score = 1, 76
            elif short_setup:
                structure_stop = max(highs[-8:]) + 0.15 * volatility
                risk = structure_stop - price
                if 0.60 * volatility <= risk <= 2.0 * volatility:
                    side, score = -1, 76
    elif strategy == "orbit_trend_reclaim":
        # ORBIT Trend-Reclaim (OTR): enter a controlled pullback recovery
        # inside an established 50/200 EMA trend. Unlike OSR, it does not
        # require a rare channel-break/retest sequence.
        if len(history) >= 210:
            fast, medium, slow = ema(closes, 20), ema(closes, 50), ema(closes, 200)
            previous_fast = ema(closes[:-1], 20)
            strength, plus_di, minus_di = adx(highs, lows, closes)
            momentum = rsi(closes)
            recent_low = min(lows[-6:-1])
            recent_high = max(highs[-6:-1])
            bullish = (
                medium > slow and price > medium and strength >= 16
                and plus_di > minus_di and 47 <= momentum <= 68
                and recent_low <= fast + 0.35 * volatility
                and closes[-2] <= previous_fast and price > fast
                and price > closes[-2]
            )
            bearish = (
                medium < slow and price < medium and strength >= 16
                and minus_di > plus_di and 32 <= momentum <= 53
                and recent_high >= fast - 0.35 * volatility
                and closes[-2] >= previous_fast and price < fast
                and price < closes[-2]
            )
            if bullish:
                structure_stop = min(lows[-8:]) - 0.15 * volatility
                risk = price - structure_stop
                if 0.50 * volatility <= risk <= 2.50 * volatility:
                    side, score = 1, 74
            elif bearish:
                structure_stop = max(highs[-8:]) + 0.15 * volatility
                risk = structure_stop - price
                if 0.50 * volatility <= risk <= 2.50 * volatility:
                    side, score = -1, 74
    elif strategy == "baseline_ensemble":
        from .hybrid_engine import analyze
        return analyze(symbol, timeframe, history)
    else:
        raise ValueError(f"Unknown strategy: {strategy}")

    if side is None:
        return SimpleNamespace(action="hold", entry=price, stop_loss=None, score=0)
    stop_distance = max(volatility * 1.5, price * 0.001)
    stop = price - side * stop_distance
    if strategy in {"orbit_structure_retest", "orbit_trend_reclaim"}:
        stop = structure_stop
        stop_distance = abs(price - stop)
    tp1_multiple, tp2_multiple = (1.5, 2.5) if strategy in {"trend_pullback", "ema_macd_pullback", "donchian_atr_breakout", "adx_range_expansion", "keltner_trend_breakout", "orbit_structure_retest", "orbit_trend_reclaim"} else (1.0, 2.0)
    tp1 = price + side * stop_distance * tp1_multiple
    tp2 = price + side * stop_distance * tp2_multiple
    return SimpleNamespace(
        action="buy" if side > 0 else "sell", entry=price,
        stop_loss=stop, take_profit_1=tp1, take_profit_2=tp2, score=score,
    )


def compare_strategies(symbol, timeframe, candles, *, spread_bps=2.0,
                       slippage_bps=1.0, commission_bps=1.0, risk_pct=0.5,
                       train_fraction=0.6, strategies=None):
    """Compare fixed, predeclared strategies; report a chronological holdout.

    The test segment includes a 200-candle warm-up context, but signal generation
    is disabled until the first candle strictly inside the holdout window.
    No parameter search is performed on the holdout data.
    """
    if not 0.5 <= train_fraction <= 0.8:
        raise ValueError("train_fraction must be between 0.5 and 0.8.")
    if len(candles) < 500:
        raise ValueError("Strategy research requires at least 500 real candles.")
    split = int(len(candles) * train_fraction)
    if split < 250 or len(candles) - split < 200:
        raise ValueError("Not enough candles for a 200-bar warm-up and holdout evaluation.")

    strategy_names = tuple(strategies or STRATEGIES)
    if "baseline_ensemble" not in strategy_names:
        raise ValueError("Strategy comparison must include baseline_ensemble.")
    unknown = set(strategy_names) - set(STRATEGIES)
    if unknown:
        raise ValueError(f"Unknown strategies: {sorted(unknown)}")

    results = []
    for strategy in strategy_names:
        signal_fn = lambda sym, tf, history, name=strategy: _strategy_signal(name, sym, tf, history)
        full = run_backtest(
            symbol, timeframe, candles[:split], spread_bps=spread_bps,
            slippage_bps=slippage_bps, commission_bps=commission_bps,
            risk_pct=risk_pct, signal_fn=signal_fn,
        )
        holdout_start = candles[split].timestamp
        def holdout_signal(sym, tf, history, name=strategy):
            if history[-1].timestamp < holdout_start:
                return SimpleNamespace(action="hold", entry=history[-1].close, stop_loss=None, score=0)
            return _strategy_signal(name, sym, tf, history)
        holdout = run_backtest(
            symbol, timeframe, candles[split - 200:],
            spread_bps=spread_bps, slippage_bps=slippage_bps,
            commission_bps=commission_bps, risk_pct=risk_pct,
            signal_fn=holdout_signal,
        )
        holdout_length = len(candles) - split
        fold_count = 3 if holdout_length >= 660 else (2 if holdout_length >= 440 else 1)
        fold_size = holdout_length // fold_count
        folds = []
        if fold_size >= 220:
            for fold_index in range(fold_count):
                fold_start_index = split + fold_index * fold_size
                fold_end_index = split + (fold_index + 1) * fold_size if fold_index < fold_count - 1 else len(candles)
                fold_start_time = candles[fold_start_index].timestamp
                fold_history_start = max(0, fold_start_index - 200)

                def fold_signal(sym, tf, history, name=strategy, start=fold_start_time):
                    if history[-1].timestamp < start:
                        return SimpleNamespace(action="hold", entry=history[-1].close, stop_loss=None, score=0)
                    return _strategy_signal(name, sym, tf, history)

                fold_result = run_backtest(
                    symbol, timeframe, candles[fold_history_start:fold_end_index],
                    spread_bps=spread_bps, slippage_bps=slippage_bps,
                    commission_bps=commission_bps, risk_pct=risk_pct,
                    signal_fn=fold_signal,
                )
                folds.append({
                    "fold": fold_index + 1,
                    "start": fold_start_time.isoformat(),
                    "end": candles[fold_end_index - 1].timestamp.isoformat(),
                    **{k: fold_result[k] for k in (
                        "total_trades", "return_pct", "win_rate_pct", "profit_factor",
                        "expectancy_per_trade", "max_drawdown_pct", "average_r_multiple"
                    )},
                })

        results.append({
            "strategy": strategy,
            "training_sample": {k: full[k] for k in (
                "total_trades", "return_pct", "win_rate_pct", "profit_factor",
                "expectancy_per_trade", "max_drawdown_pct", "average_r_multiple"
            )},
            "out_of_sample": {k: holdout[k] for k in (
                "total_trades", "return_pct", "win_rate_pct", "profit_factor",
                "expectancy_per_trade", "max_drawdown_pct", "average_r_multiple"
            )},
            "walk_forward_folds": folds,
        })

    eligible = []
    for item in results:
        folds = item["walk_forward_folds"]
        positive_folds = [
            fold for fold in folds
            if fold["total_trades"] >= 10
            and fold["expectancy_per_trade"] > 0
            and fold["profit_factor"] not in (None, "infinite")
            and fold["profit_factor"] > 1.0
        ]
        training = item["training_sample"]
        holdout = item["out_of_sample"]
        # A candidate must survive the training period AND the untouched holdout,
        # then repeat positive results in at least two later chronological folds.
        # This rejects strategies whose apparent edge exists only in one market regime.
        train_ok = (
            training["total_trades"] >= 30
            and training["expectancy_per_trade"] > 0
            and training["profit_factor"] not in (None, "infinite")
            and training["profit_factor"] > 1.0
        )
        holdout_ok = (
            holdout["total_trades"] >= 30
            and holdout["expectancy_per_trade"] > 0
            and holdout["profit_factor"] not in (None, "infinite")
            and holdout["profit_factor"] > 1.0
        )
        if (train_ok and holdout_ok and sum(f["total_trades"] for f in folds) >= 30
                and len(positive_folds) >= 2 and len(folds) >= 2):
            item["positive_walk_forward_folds"] = len(positive_folds)
            eligible.append(item)
    # A strategy is not "better" merely because it passes absolute thresholds.
    # Require it to beat the existing production baseline on untouched holdout
    # return and profit factor, without increasing holdout drawdown.
    baseline = next(item for item in results if item["strategy"] == "baseline_ensemble")
    baseline_holdout = baseline["out_of_sample"]
    superior_alternatives = []
    for item in eligible:
        if item["strategy"] == "baseline_ensemble":
            continue
        holdout = item["out_of_sample"]
        beats_baseline = (
            holdout["return_pct"] > baseline_holdout["return_pct"]
            and holdout["profit_factor"] not in (None, "infinite")
            and baseline_holdout["profit_factor"] not in (None, "infinite")
            and holdout["profit_factor"] > baseline_holdout["profit_factor"]
            and holdout["max_drawdown_pct"] <= baseline_holdout["max_drawdown_pct"]
        )
        item["beats_baseline_out_of_sample"] = beats_baseline
        if beats_baseline:
            superior_alternatives.append(item)

    superior_alternatives.sort(
        key=lambda item: (
            item["out_of_sample"]["return_pct"],
            item["out_of_sample"]["profit_factor"],
            -item["out_of_sample"]["max_drawdown_pct"],
            item["positive_walk_forward_folds"],
        ), reverse=True
    )
    baseline_eligible = any(
        item["strategy"] == "baseline_ensemble" for item in eligible
    )
    selected_winner = (
        superior_alternatives[0]["strategy"] if superior_alternatives
        else ("baseline_ensemble" if baseline_eligible else None)
    )
    return {
        "symbol": symbol, "timeframe": timeframe,
        "candle_count": len(candles), "train_fraction": train_fraction,
        "train_end": candles[split - 1].timestamp.isoformat(),
        "holdout_start": holdout_start.isoformat(),
        "costs_bps": {
            "spread": spread_bps, "slippage_per_side": slippage_bps,
            "commission_per_side": commission_bps,
        },
        "strategies_tested": list(strategy_names),
        "strategies": results,
        "candidate_winner": selected_winner,
        "baseline_strategy": "baseline_ensemble",
        "superior_alternatives": [item["strategy"] for item in superior_alternatives],
        "winner_rule": "At least 30 trades with positive expectancy and profit factor above 1 in both training and untouched holdout, plus at least 30 walk-forward trades and two chronological folds with 10+ trades, positive expectancy and profit factor above 1 after costs. A replacement must also beat baseline holdout return and profit factor without increasing holdout drawdown.",
        "research_only": True,
        "live_engine_changed": False,
    }
