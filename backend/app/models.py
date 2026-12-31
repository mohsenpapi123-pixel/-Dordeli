from datetime import datetime
from typing import Literal
from pydantic import BaseModel, Field

Market = Literal["crypto", "forex", "commodities", "indices"]
Side = Literal["buy", "sell"]

class Candle(BaseModel):
    timestamp: datetime
    open: float
    high: float
    low: float
    close: float
    volume: float

class Signal(BaseModel):
    symbol: str
    market: Market
    timeframe: str
    action: Literal["buy", "sell", "hold"]
    directional_action: Side | None = None
    score: int = Field(ge=0, le=100)
    entry: float
    stop_loss: float | None = None
    take_profit_1: float | None = None
    take_profit_2: float | None = None
    take_profit_3: float | None = None
    reasons: list[str]
    risk_reward: float | None = None
    probability_up_pct: int = Field(default=50, ge=0, le=100)
    probability_down_pct: int = Field(default=50, ge=0, le=100)
    probability_basis: Literal["orbit_rule_confluence_uncalibrated"] = "orbit_rule_confluence_uncalibrated"
    created_at: datetime
    demo_data: bool = True
    signal_eligible: bool = False
    freshness_status: str = "unknown"
    data_age_seconds: int | None = None
    freshness_threshold_seconds: int | None = None
    market_state: str = "unknown"
    quote_age_seconds: int | None = None
    quote_stale: bool | None = None
    adx_value: float = 0.0
    trend_direction: Literal["bullish", "bearish", "mixed"] = "mixed"
    market_regime: Literal["trending", "ranging"] = "ranging"
    higher_timeframe: str | None = None
    higher_timeframe_action: Literal["buy", "sell", "hold"] | None = None
    higher_timeframe_trend: Literal["bullish", "bearish", "mixed"] | None = None
    higher_timeframe_adx: float | None = None
    timeframe_alignment: Literal["aligned", "conflict", "neutral", "unavailable", "not_applicable"] = "not_applicable"
    multi_timeframe: list[dict] = Field(default_factory=list)

class PaperOrderRequest(BaseModel):
    symbol: str
    side: Side
    quantity: float = Field(gt=0)
    stop_loss: float = Field(gt=0)
    take_profit: float = Field(gt=0)
    timeframe: Literal["1m", "5m", "15m", "1h", "4h", "1d"] = "1h"

class BotStartRequest(BaseModel):
    symbols: list[str] = Field(default_factory=lambda: ["BTCUSDT", "ETHUSDT", "EURUSD", "GBPUSD", "USDJPY"], min_length=1)
    timeframe: Literal["1m", "5m", "15m", "1h", "4h", "1d"] = "1h"
    interval_seconds: int = Field(default=60, ge=30, le=3600)
    min_score: int = Field(default=65, ge=55, le=95)

class PaperOrder(BaseModel):
    id: int
    symbol: str
    side: Side
    quantity: float
    entry_price: float
    stop_loss: float
    take_profit: float
    status: Literal["open", "closed"] = "open"
    pnl: float = 0.0
    created_at: datetime
