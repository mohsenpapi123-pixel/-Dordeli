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
    ("BTCUSDT", "1h"),
    ("BTCUSDT", "4h"),
    ("EURUSD", "1h"),
    ("EURUSD", "4h"),
    ("XAUUSD", "1h"),
    ("USOIL", "1h"),
    ("US30", "1h"),
    ("NAS100", "1h"),
]

results = []
failures = []
for symbol, timeframe in CASES:
    try:
        provider = provider_for(symbol)
        limit = 500 if provider == "YAHOO_FINANCE_FUTURES_PROXY" else 5000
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
        }, ensure_ascii=False))
    except Exception as exc:
        failures.append({"symbol": symbol, "timeframe": timeframe, "error": str(exc)})
        print(json.dumps(failures[-1], ensure_ascii=False))

payload = {
    "research_only": True,
    "live_engine_changed": False,
    "method": "fixed_predeclared_strategies_with_chronological_holdout",
    "costs_bps": {"spread": 2.0, "slippage_per_side": 1.0, "commission_per_side": 1.0},
    "results": results,
    "failures": failures,
}
Path("strategy-research-results.json").write_text(
    json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
)
if not results:
    raise SystemExit("No live-market strategy research case completed successfully.")
