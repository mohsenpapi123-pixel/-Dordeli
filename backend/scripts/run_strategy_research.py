"""Run the predeclared strategy comparison on live historical candles.

This is research-only: it does not change or call the production signal endpoint.
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.market_data import get_candles, provider_for, MarketDataUnavailable
from app.strategy_research import compare_strategies

MARKET_DATA_MODE = "live"
CASES = [
    # Expand crypto coverage beyond BTC to test whether an edge generalizes.
    ("ETHUSDT", "5m"),
    ("SOLUSDT", "5m"),
    ("BNBUSDT", "5m"),
    # Short-term execution hypothesis
    ("BTCUSDT", "5m"),
    ("EURUSD", "5m"),
    ("XAUUSD", "5m"),
    ("USOIL", "5m"),
    ("US30", "5m"),
    ("NAS100", "5m"),
    # Cross-timeframe robustness check; these are independent datasets,
    # not extra tuning opportunities on the original M5 holdout.
    ("ETHUSDT", "15m"),
    ("SOLUSDT", "15m"),
    ("BNBUSDT", "15m"),
    ("BTCUSDT", "15m"),
    ("EURUSD", "15m"),
    ("XAUUSD", "15m"),
    ("USOIL", "15m"),
    ("US30", "15m"),
    ("NAS100", "15m"),
    ("ETHUSDT", "1h"),
    ("SOLUSDT", "1h"),
    ("BNBUSDT", "1h"),
    ("BTCUSDT", "1h"),
    ("EURUSD", "1h"),
    ("XAUUSD", "1h"),
    ("USOIL", "1h"),
    ("US30", "1h"),
    ("NAS100", "1h"),
    # Longer-horizon robustness check: Yahoo daily futures history spans up to 2y.
    ("ETHUSDT", "1d"),
    ("SOLUSDT", "1d"),
    ("BNBUSDT", "1d"),
    ("BTCUSDT", "1d"),
    ("EURUSD", "1d"),
    ("XAUUSD", "1d"),
    ("USOIL", "1d"),
    ("US30", "1d"),
    ("NAS100", "1d"),
]

results = []
failures = []
output_path = Path("strategy-research-results.json")


def save_checkpoint():
    """Persist completed cases immediately so long research runs remain inspectable."""
    payload = {
        "research_only": True,
        "live_engine_changed": False,
        "method": "fixed_predeclared_strategies_with_chronological_holdout",
        "costs_bps": {"spread": 2.0, "slippage_per_side": 1.0, "commission_per_side": 1.0},
        "completed_cases": len(results) + len(failures),
        "total_cases": len(CASES),
        "results": results,
        "failures": failures,
    }
    output_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")


for symbol, timeframe in CASES:
    try:
        provider = provider_for(symbol)
        limit = 5000
        candles = get_candles(symbol, timeframe, limit)
        report = compare_strategies(
            symbol,
            timeframe,
            candles,
            spread_bps=2.0,
            slippage_bps=1.0,
            commission_bps=1.0,
            risk_pct=0.5,
            train_fraction=0.6,
        )
        report["provider"] = provider
        report["first_candle"] = candles[0].timestamp.isoformat()
        report["last_candle"] = candles[-1].timestamp.isoformat()

        # Cost-sensitivity checks for every apparent replacement candidate.
        # These use the same fixed rules and candles; no parameter retuning.
        winner = report.get("candidate_winner")
        if winner and winner != "baseline_ensemble":
            stress = {}
            for multiplier in (1.5, 2.0):
                stressed = compare_strategies(
                    symbol,
                    timeframe,
                    candles,
                    spread_bps=2.0 * multiplier,
                    slippage_bps=1.0 * multiplier,
                    commission_bps=1.0 * multiplier,
                    risk_pct=0.5,
                    train_fraction=0.6,
                )
                selected = next(
                    item for item in stressed["strategies"]
                    if item["strategy"] == winner
                )
                baseline = next(
                    item for item in stressed["strategies"]
                    if item["strategy"] == "baseline_ensemble"
                )
                stress[str(multiplier) + "x"] = {
                    "costs_bps": stressed["costs_bps"],
                    "candidate": {
                        "strategy": winner,
                        "training_sample": selected["training_sample"],
                        "out_of_sample": selected["out_of_sample"],
                        "walk_forward_folds": selected["walk_forward_folds"],
                    },
                    "baseline": {
                        "training_sample": baseline["training_sample"],
                        "out_of_sample": baseline["out_of_sample"],
                        "walk_forward_folds": baseline["walk_forward_folds"],
                    },
                }
            report["cost_stress_tests"] = stress

        results.append(report)
        print(json.dumps({
            "symbol": symbol,
            "timeframe": timeframe,
            "provider": provider,
            "candles": len(candles),
            "candidate_winner": report["candidate_winner"],
            "out_of_sample": {
                item["strategy"]: item["out_of_sample"]
                for item in report["strategies"]
            },
        }, ensure_ascii=False), flush=True)
        save_checkpoint()
    except Exception as exc:
        failures.append({"symbol": symbol, "timeframe": timeframe, "error": str(exc)})
        print(json.dumps(failures[-1], ensure_ascii=False), flush=True)
        save_checkpoint()

payload = {
    "research_only": True,
    "live_engine_changed": False,
    "method": "fixed_predeclared_strategies_with_chronological_holdout",
    "costs_bps": {"spread": 2.0, "slippage_per_side": 1.0, "commission_per_side": 1.0},
    "results": results,
    "failures": failures,
}
output_path.write_text(
    json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
)
if not results:
    raise SystemExit("No live-market strategy research case completed successfully.")
