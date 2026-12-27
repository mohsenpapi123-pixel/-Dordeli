"""Focused live-data validation for ORBIT Structure-Retest (OSR).

Only the existing baseline and the new OSR candidate are compared. This is
research-only; it never changes the live signal engine.
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from app.market_data import get_candles, provider_for
from app.strategy_research import compare_strategies

CASES = [
    ("BTCUSDT", "1h"), ("ETHUSDT", "1h"), ("SOLUSDT", "1h"),
    ("BNBUSDT", "1h"), ("EURUSD", "1h"), ("XAUUSD", "1h"),
    ("USOIL", "1h"), ("US30", "1h"), ("NAS100", "1h"),
    ("BTCUSDT", "1d"), ("ETHUSDT", "1d"), ("EURUSD", "1d"),
]
STRATEGIES = ("baseline_ensemble", "orbit_structure_retest", "orbit_trend_reclaim")
OUTPUT = Path("orbit-structure-retest-research.json")
results, failures = [], []


def summarize(report):
    return {
        "candidate_winner": report["candidate_winner"],
        "strategies": {
            item["strategy"]: {
                "training_sample": item["training_sample"],
                "out_of_sample": item["out_of_sample"],
                "walk_forward_folds": item["walk_forward_folds"],
                "positive_walk_forward_folds": item.get("positive_walk_forward_folds", 0),
                "beats_baseline_out_of_sample": item.get("beats_baseline_out_of_sample", False),
            }
            for item in report["strategies"]
        },
    }


def save():
    OUTPUT.write_text(json.dumps({
        "research_only": True,
        "live_engine_changed": False,
        "candidates": ["orbit_structure_retest", "orbit_trend_reclaim"],
        "method": "baseline_vs_predeclared_OSR_with_chronological_holdout",
        "base_costs_bps": {"spread": 2.0, "slippage_per_side": 1.0, "commission_per_side": 1.0},
        "completed_cases": len(results) + len(failures),
        "total_cases": len(CASES),
        "results": results,
        "failures": failures,
    }, ensure_ascii=False, indent=2), encoding="utf-8")


for symbol, timeframe in CASES:
    try:
        candles = get_candles(symbol, timeframe, 2500)
        base = compare_strategies(
            symbol, timeframe, candles,
            spread_bps=2.0, slippage_bps=1.0, commission_bps=1.0,
            risk_pct=0.5, train_fraction=0.6, strategies=STRATEGIES,
        )
        item = {
            "symbol": symbol, "timeframe": timeframe,
            "provider": provider_for(symbol),
            "candle_count": len(candles),
            "first_candle": candles[0].timestamp.isoformat(),
            "last_candle": candles[-1].timestamp.isoformat(),
            **summarize(base),
        }
        if base["candidate_winner"] == "orbit_structure_retest":
            stress_results = {}
            for multiplier in (1.5, 2.0):
                stressed = compare_strategies(
                    symbol, timeframe, candles,
                    spread_bps=2.0 * multiplier,
                    slippage_bps=1.0 * multiplier,
                    commission_bps=1.0 * multiplier,
                    risk_pct=0.5, train_fraction=0.6, strategies=STRATEGIES,
                )
                stress_results[f"{multiplier}x"] = summarize(stressed)
            item["cost_stress"] = stress_results
            item["passed_both_cost_stresses"] = all(
                stress_results[level]["candidate_winner"] == "orbit_structure_retest"
                for level in ("1.5x", "2.0x")
            )
        else:
            item["passed_both_cost_stresses"] = False
        results.append(item)
        print(json.dumps({
            "symbol": symbol, "timeframe": timeframe,
            "candles": len(candles),
            "winner": item["candidate_winner"],
            "oos": {name: item["strategies"][name]["out_of_sample"] for name in ("orbit_structure_retest", "orbit_trend_reclaim")},
            "cost_stress_pass": item["passed_both_cost_stresses"],
        }, ensure_ascii=False), flush=True)
        save()
    except Exception as exc:
        failures.append({"symbol": symbol, "timeframe": timeframe, "error": str(exc)})
        print(json.dumps(failures[-1], ensure_ascii=False), flush=True)
        save()

save()
if not results:
    raise SystemExit("No live-data OSR research cases completed.")
