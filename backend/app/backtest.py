"""Research-only historical simulator. Fills occur no earlier than the next bar."""
from dataclasses import dataclass
from datetime import timedelta
from math import isfinite
from .hybrid_engine import (
    analyze,
    apply_higher_timeframe_confirmation,
    higher_timeframe_for,
    _validate_candles,
)
from .market_data import TIMEFRAME_MINUTES


@dataclass
class Trade:
    side: str
    entry_time: str
    exit_time: str
    entry: float
    exit: float
    quantity: float
    pnl: float
    exit_reason: str
    signal_score: int
    risk_amount: float
    r_multiple: float


def _make_multi_timeframe_evaluator(symbol, timeframe, higher_timeframe, higher_candles):
    if higher_timeframe != higher_timeframe_for(timeframe):
        raise ValueError("higher_timeframe does not match the configured timeframe mapping.")
    if higher_timeframe is None or higher_candles is None:
        raise ValueError("Higher-timeframe candles are required for multi-timeframe backtesting.")
    if len(higher_candles) < 200:
        raise ValueError("At least 200 higher-timeframe candles are required for multi-timeframe backtesting.")
    _validate_candles(higher_candles, higher_timeframe)

    base_duration = timedelta(minutes=TIMEFRAME_MINUTES[timeframe])
    higher_duration = timedelta(minutes=TIMEFRAME_MINUTES[higher_timeframe])

    def evaluate(requested_symbol, requested_timeframe, history):
        base_signal = analyze(requested_symbol, requested_timeframe, history)
        signal_close_time = history[-1].timestamp + base_duration
        # A higher-timeframe candle is visible only after its full close boundary
        # has passed. This prevents using a still-forming higher bar as a filter.
        closed_higher = [
            candle for candle in higher_candles
            if candle.timestamp + higher_duration <= signal_close_time
        ]
        if len(closed_higher) < 200:
            base_signal.action = "hold"
            base_signal.stop_loss = None
            base_signal.take_profit_1 = None
            base_signal.take_profit_2 = None
            base_signal.risk_reward = None
            base_signal.timeframe_alignment = "unavailable"
            base_signal.higher_timeframe = higher_timeframe
            base_signal.reasons.append(
                f"تاریخچه بسته‌شده کافی برای تایم‌فریم بالاتر {higher_timeframe} وجود ندارد؛ ورود متوقف شد."
            )
            return base_signal

        higher_signal = analyze(
            requested_symbol, higher_timeframe, closed_higher[-250:]
        )
        return apply_higher_timeframe_confirmation(base_signal, higher_signal)

    return evaluate


def run_backtest(symbol, timeframe, candles, *, spread_bps=2.0,
                 slippage_bps=1.0, commission_bps=1.0, risk_pct=0.5,
                 signal_fn=None, higher_timeframe=None, higher_timeframe_candles=None):
    if len(candles) < 220:
        raise ValueError("Backtest requires at least 220 candles.")
    for name, value in (("spread_bps", spread_bps),
                        ("slippage_bps", slippage_bps),
                        ("commission_bps", commission_bps)):
        if not 0 <= value <= 100:
            raise ValueError(f"{name} must be between 0 and 100 bps.")
    if not 0.1 <= risk_pct <= 1.0:
        raise ValueError("risk_pct must be between 0.1 and 1.0 percent.")

    previous_timestamp = None
    for candle in candles:
        values = (candle.open, candle.high, candle.low, candle.close, candle.volume)
        if not all(isfinite(float(value)) for value in values):
            raise ValueError("Candles must contain only finite numeric values.")
        if min(candle.open, candle.high, candle.low, candle.close) <= 0 or candle.volume < 0:
            raise ValueError("Candle prices must be positive and volume cannot be negative.")
        if candle.high < max(candle.open, candle.close, candle.low) or candle.low > min(candle.open, candle.close, candle.high):
            raise ValueError("Candle OHLC values are inconsistent.")
        if previous_timestamp is not None and candle.timestamp <= previous_timestamp:
            raise ValueError("Candle timestamps must be strictly increasing.")
        previous_timestamp = candle.timestamp

    if (higher_timeframe is None) != (higher_timeframe_candles is None):
        raise ValueError("higher_timeframe and higher_timeframe_candles must be supplied together.")
    if higher_timeframe is not None and signal_fn is not None:
        raise ValueError("Custom signal_fn cannot be combined with the built-in multi-timeframe filter.")
    evaluator = (
        _make_multi_timeframe_evaluator(
            symbol, timeframe, higher_timeframe, higher_timeframe_candles
        )
        if higher_timeframe is not None
        else signal_fn or analyze
    )
    equity, peak, max_dd = 10_000.0, 10_000.0, 0.0
    trades, position = [], None
    equity_curve = [{"timestamp": candles[0].timestamp.isoformat(), "equity": 10_000.0, "pnl": 0.0}]
    half_spread = spread_bps / 20_000.0
    slip, commission = slippage_bps / 10_000.0, commission_bps / 10_000.0

    def fill(price, side, opening):
        direction = side if opening else -side
        return price * (1.0 + direction * (half_spread + slip))

    for index in range(199, len(candles)):
        bar = candles[index]
        if position is None:
            # The final candle may close an existing position, but cannot create
            # a new one because there is no subsequent candle for a realistic fill.
            if index >= len(candles) - 1:
                continue
            # A rolling 1,000-bar context preserves ample warm-up for EMA200
            # while avoiding quadratic list-copy and indicator work on long histories.
            # The simulator still evaluates every bar in chronological order.
            history_start = max(0, index + 1 - 1000)
            signal = evaluator(symbol, timeframe, candles[history_start:index + 1])
            if signal.action not in ("buy", "sell") or signal.stop_loss is None:
                continue
            side = 1 if signal.action == "buy" else -1
            next_bar = candles[index + 1]
            entry = fill(next_bar.open, side, True)
            distance = abs(signal.entry - signal.stop_loss)
            if distance <= 0 or entry <= 0 or equity <= 0:
                continue
            # Keep protective levels anchored to the signal candle. A gap at
            # the next open changes actual risk; it must not shift the stop
            # and target along with the fill price.
            stop = float(signal.stop_loss)
            fallback_target = float(signal.entry) + side * distance
            raw_tp1 = getattr(signal, "take_profit_1", None)
            raw_tp2 = getattr(signal, "take_profit_2", None)
            # Use the signal engine's actual staged targets when both are valid.
            # Custom test/evaluator signals without TP fields retain the legacy 1R target.
            valid_staged_targets = (
                raw_tp1 is not None and raw_tp2 is not None
                and side * (float(raw_tp1) - stop) > 0
                and side * (float(raw_tp2) - float(raw_tp1)) > 0
            )
            target = float(raw_tp1) if valid_staged_targets else fallback_target
            target_2 = float(raw_tp2) if valid_staged_targets else None
            if side * (entry - stop) <= 0:
                continue
            # Size against the estimated all-in loss at the stop, not price
            # distance alone. Entry/exit spread and slippage are already in
            # fill(); commission is charged on both notionals.
            estimated_stop_fill = fill(stop, side, False)
            risk_per_unit = (
                max(0.0, side * (entry - estimated_stop_fill))
                + (entry + estimated_stop_fill) * commission
            )
            if risk_per_unit <= 0:
                continue
            risk_budget = equity * risk_pct / 100.0
            qty = min(risk_budget / risk_per_unit, equity / entry)
            if qty <= 0:
                continue
            position = {"side": side, "entry": entry, "stop": stop,
                        "target": target, "target_2": target_2, "tp1_done": False,
                        "quantity": qty, "initial_quantity": qty,
                        "time": next_bar.timestamp.isoformat(),
                        "score": int(signal.score), "risk_amount": risk_per_unit * qty,
                        "initial_risk_amount": risk_per_unit * qty,
                        "realized_pnl": 0.0, "realized_exit_value": 0.0,
                        "exit_reasons": []}
            continue

        side = position["side"]
        # Resolve exits before intrabar marking. If the stop is hit (including
        # a candle touching both stop and target), the stop-first execution
        # assumption means later/favorable extremes must not inflate the peak.
        exit_price, reason = None, None
        if side == 1 and bar.open <= position["stop"]:
            exit_price, reason = fill(bar.open, side, False), "stop_gap"
        elif side == -1 and bar.open >= position["stop"]:
            exit_price, reason = fill(bar.open, side, False), "stop_gap"
        elif side == 1 and bar.open >= position["target"]:
            exit_price, reason = fill(bar.open, side, False), "target_gap"
        elif side == -1 and bar.open <= position["target"]:
            exit_price, reason = fill(bar.open, side, False), "target_gap"
        else:
            stop_hit = bar.low <= position["stop"] if side == 1 else bar.high >= position["stop"]
            target_hit = bar.high >= position["target"] if side == 1 else bar.low <= position["target"]
            # OHLC cannot reveal intrabar order: assume the adverse stop first.
            if stop_hit:
                exit_price, reason = fill(position["stop"], side, False), "stop"
            elif target_hit:
                exit_price, reason = fill(position["target"], side, False), "target"

        if exit_price is None:
            # OHLC does not reveal intrabar ordering. Use the adverse mark
            # against the previously established peak first, then update the
            # high-water mark from the favorable extreme for future candles.
            entry_notional = position["entry"] * position["quantity"]
            adverse_price = bar.low if side == 1 else bar.high
            adverse_fill = fill(adverse_price, side, False)
            adverse_notional = adverse_fill * position["quantity"]
            adverse_gross = side * (adverse_fill - position["entry"]) * position["quantity"]
            adverse_fees = (entry_notional + adverse_notional) * commission
            marked_equity = equity + adverse_gross - adverse_fees
            max_dd = max(max_dd, (peak - marked_equity) / peak * 100.0 if peak else 0.0)

            favorable_price = bar.high if side == 1 else bar.low
            favorable_fill = fill(favorable_price, side, False)
            favorable_notional = favorable_fill * position["quantity"]
            favorable_gross = side * (favorable_fill - position["entry"]) * position["quantity"]
            favorable_fees = (entry_notional + favorable_notional) * commission
            favorable_equity = equity + favorable_gross - favorable_fees
            peak = max(peak, favorable_equity)

        if exit_price is not None:
            # TP1 realizes half the position; the remainder is managed toward TP2.
            # Stop-first handling above remains conservative when both levels touch.
            if reason in {"target", "target_gap"} and position["target_2"] is not None and not position["tp1_done"]:
                partial_qty = position["quantity"] * 0.5
                entry_notional = position["entry"] * partial_qty
                exit_notional = exit_price * partial_qty
                gross = side * (exit_price - position["entry"]) * partial_qty
                pnl = gross - (entry_notional + exit_notional) * commission
                partial_risk = position["risk_amount"] * 0.5
                equity += pnl
                position["realized_pnl"] += pnl
                position["realized_exit_value"] += exit_price * partial_qty
                position["exit_reasons"].append("target_1")
                equity_curve.append({"timestamp": bar.timestamp.isoformat(),
                                     "equity": round(equity, 4), "pnl": round(pnl, 4)})
                position["quantity"] -= partial_qty
                position["risk_amount"] -= partial_risk
                position["target"] = position["target_2"]
                position["tp1_done"] = True
                peak = max(peak, equity)
                max_dd = max(max_dd, (peak - equity) / peak * 100.0 if peak else 0.0)
                continue

            entry_notional = position["entry"] * position["quantity"]
            exit_notional = exit_price * position["quantity"]
            gross = side * (exit_price - position["entry"]) * position["quantity"]
            pnl = gross - (entry_notional + exit_notional) * commission
            equity += pnl
            total_pnl = position["realized_pnl"] + pnl
            total_exit_value = position["realized_exit_value"] + exit_price * position["quantity"]
            total_quantity = position["initial_quantity"]
            average_exit = total_exit_value / total_quantity if total_quantity else exit_price
            final_reason = (
                "target_2" if reason in {"target", "target_gap"} and position["tp1_done"]
                else reason
            )
            exit_reasons = position["exit_reasons"] + [final_reason]
            trades.append(Trade("long" if side == 1 else "short",
                position["time"], bar.timestamp.isoformat(), position["entry"],
                average_exit, total_quantity, total_pnl, "+".join(exit_reasons), position["score"],
                position["initial_risk_amount"],
                total_pnl / position["initial_risk_amount"] if position["initial_risk_amount"] else 0.0))
            equity_curve.append({"timestamp": bar.timestamp.isoformat(),
                                 "equity": round(equity, 4), "pnl": round(pnl, 4)})
            position = None
            peak = max(peak, equity)
            max_dd = max(max_dd, (peak - equity) / peak * 100.0 if peak else 0.0)

    if position is not None:
        last, side = candles[-1], position["side"]
        exit_price = fill(last.close, side, False)
        gross = side * (exit_price - position["entry"]) * position["quantity"]
        fees = (position["entry"] + exit_price) * position["quantity"] * commission
        pnl = gross - fees
        equity += pnl
        total_pnl = position["realized_pnl"] + pnl
        total_exit_value = position["realized_exit_value"] + exit_price * position["quantity"]
        total_quantity = position["initial_quantity"]
        average_exit = total_exit_value / total_quantity if total_quantity else exit_price
        exit_reasons = position["exit_reasons"] + ["end_of_data"]
        trades.append(Trade("long" if side == 1 else "short",
            position["time"], last.timestamp.isoformat(), position["entry"],
            average_exit, total_quantity, total_pnl, "+".join(exit_reasons), position["score"],
            position["initial_risk_amount"],
            total_pnl / position["initial_risk_amount"] if position["initial_risk_amount"] else 0.0))
        equity_curve.append({"timestamp": last.timestamp.isoformat(),
                             "equity": round(equity, 4), "pnl": round(pnl, 4)})
        peak = max(peak, equity)
        max_dd = max(max_dd, (peak - equity) / peak * 100.0 if peak else 0.0)

    wins = [t.pnl for t in trades if t.pnl > 0]
    losses = [t.pnl for t in trades if t.pnl < 0]
    gross_profit, gross_loss = sum(wins), abs(sum(losses))
    net = equity - 10_000.0
    return {
        "symbol": symbol, "timeframe": timeframe, "starting_equity": 10_000.0,
        "ending_equity": round(equity, 4), "net_pnl": round(net, 4),
        "return_pct": round(net / 10_000.0 * 100.0, 4), "total_trades": len(trades),
        "win_rate_pct": round(len(wins) / len(trades) * 100, 2) if trades else 0.0,
        "profit_factor": round(gross_profit / gross_loss, 4) if gross_loss else (None if not gross_profit else "infinite"),
        "average_win": round(gross_profit / len(wins), 4) if wins else 0.0,
        "average_loss": round(sum(losses) / len(losses), 4) if losses else 0.0,
        "expectancy_per_trade": round(net / len(trades), 4) if trades else 0.0,
        "max_drawdown_pct": round(max_dd, 4),
        "gross_profit": round(gross_profit, 4),
        "gross_loss": round(gross_loss, 4),
        "average_r_multiple": round(sum(t.r_multiple for t in trades) / len(trades), 4) if trades else 0.0,
        "equity_curve": equity_curve,
        "costs_bps": {"spread": spread_bps, "slippage_per_side": slippage_bps,
                      "commission_per_side": commission_bps},
        "risk_pct_per_trade": risk_pct,
        "higher_timeframe": higher_timeframe,
        "multi_timeframe_filter": "enabled" if higher_timeframe is not None else "not_applicable",
        "execution_assumptions": [
            "Signal uses only data through its signal candle; entry is next candle open.",
        ] + ([
            "Higher-timeframe confirmation uses only higher bars fully closed by the base signal candle close."
        ] if higher_timeframe is not None else []) + [
            "Spread and slippage worsen entry and exit fills; commission applies both ways.",
            "If stop and target are both touched in one candle, stop is assumed first.",
            "When valid TP1 and TP2 are supplied, 50% exits at TP1 and the remaining 50% exits at TP2; otherwise the legacy 1R target is used.",
            "An open position closes at the final available candle close.",
            "Equity is in quote currency; FX conversion, swaps, financing and market impact are not modeled.",
            "Maximum drawdown includes conservative intrabar mark-to-market using candle low for longs and high for shorts, with estimated exit costs.",
            "This OHLC simulation is not a guarantee of executable historical prices."
        ],
        "trades": [t.__dict__ for t in trades]
    }
