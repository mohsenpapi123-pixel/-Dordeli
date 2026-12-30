from datetime import datetime, timedelta, timezone

from app.hybrid_engine import analyze
from app.models import Candle


def _flat_history(count=300):
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    return [
        Candle(timestamp=start + timedelta(hours=i), open=100.0, high=101.0,
               low=99.0, close=100.0, volume=0.0)
        for i in range(count)
    ]


def test_production_engine_uses_orbit_rule_confluence_and_requires_setup():
    signal = analyze("EURUSD", "1h", _flat_history())
    assert signal.action == "hold"
    assert signal.probability_basis == "orbit_rule_confluence_uncalibrated"
    assert signal.probability_up_pct + signal.probability_down_pct == 100
    assert any("BOS" in reason for reason in signal.reasons)
    assert any("ADX14" in reason for reason in signal.reasons)
