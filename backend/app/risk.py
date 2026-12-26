from dataclasses import dataclass
import math

@dataclass
class RiskDecision:
    approved: bool
    quantity: float
    risk_amount: float
    reason: str


def quote_to_usd_rate(symbol: str, price: float) -> float:
    """Convert one unit of the pair's quote currency to USD for supported FX pairs."""
    if price <= 0:
        raise ValueError("Price must be positive for currency conversion.")
    # USDJPY is quoted in JPY; one JPY is approximately 1 / USDJPY dollars.
    return 1.0 / price if symbol.upper() == "USDJPY" else 1.0


def size_position(equity: float, entry: float, stop: float,
                  risk_pct: float = 0.5, max_risk_pct: float = 1.0,
                  quote_to_usd: float = 1.0) -> RiskDecision:
    numeric_inputs = (equity, entry, stop, risk_pct, max_risk_pct, quote_to_usd)
    if not all(math.isfinite(value) for value in numeric_inputs):
        return RiskDecision(False, 0.0, 0.0, "Risk inputs must be finite numbers.")
    if equity <= 0 or entry <= 0 or stop <= 0 or entry == stop or quote_to_usd <= 0:
        return RiskDecision(False, 0.0, 0.0, "Invalid equity, price, or currency-conversion inputs.")
    if risk_pct <= 0 or max_risk_pct <= 0 or risk_pct > max_risk_pct:
        return RiskDecision(False, 0.0, 0.0, "Requested risk exceeds configured limit.")
    risk_amount = equity * risk_pct / 100.0
    usd_loss_per_unit = abs(entry - stop) * quote_to_usd
    quantity = risk_amount / usd_loss_per_unit
    if quantity <= 0:
        return RiskDecision(False, 0.0, 0.0, "Position size is not valid.")
    return RiskDecision(True, quantity, risk_amount, "Paper risk check passed.")
