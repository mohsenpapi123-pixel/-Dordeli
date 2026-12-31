"""Market data adapters.

Demo mode is deterministic and is only for UI/tests.
Live mode uses Binance public market data for crypto and Twelve Data for FX.
A live-provider failure is surfaced; it never silently falls back to synthetic candles.
"""
from datetime import datetime, timedelta, timezone
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from urllib.error import URLError, HTTPError
from threading import RLock
import time
import json
import math

from .config import settings
from .models import Candle

SYMBOLS = {
    "BTCUSDT": ("crypto", 67000.0, 0.018),
    "ETHUSDT": ("crypto", 3500.0, 0.022),
    "EURUSD": ("forex", 1.085, 0.003),
    "GBPUSD": ("forex", 1.270, 0.004),
    "USDJPY": ("forex", 150.0, 0.003),
    "XAUUSD": ("commodities", 2650.0, 0.012),
    "USOIL": ("commodities", 75.0, 0.025),   # WTI crude oil futures proxy (CL=F)
    "UKOIL": ("commodities", 80.0, 0.025),   # Brent crude oil futures proxy (BZ=F)
    "US30": ("indices", 43000.0, 0.014),
    "NAS100": ("indices", 21000.0, 0.018),
}
TIMEFRAME_MINUTES = {"1m": 1, "5m": 5, "15m": 15, "1h": 60, "4h": 240, "1d": 1440}
BINANCE_INTERVALS = {"1m": "1m", "5m": "5m", "15m": "15m", "1h": "1h", "4h": "4h", "1d": "1d"}
TWELVE_INTERVALS = {"1m": "1min", "5m": "5min", "15m": "15min", "1h": "1h", "4h": "4h", "1d": "1day"}


# Process-local cache prevents duplicate provider calls from the bot, account,
# and API endpoints. Live data is never replaced with synthetic data.
_CACHE_TTL_SECONDS = {"1m": 5, "5m": 10, "15m": 45, "1h": 60, "4h": 120, "1d": 300}
_CANDLE_CACHE: dict[tuple[str, str], tuple[float, list[Candle]]] = {}
_CACHE_LOCK = RLock()

_REFERENCE_PRICE_CACHE: tuple[float, dict] | None = None
_REFERENCE_PRICE_CACHE_TTL_SECONDS = 900
_REFERENCE_LOCK = RLock()
_CANDLE_FETCH_LOCKS: dict[tuple[str, str], RLock] = {}


def clear_candle_cache() -> None:
    """Clear cached market snapshots (primarily useful for tests)."""
    with _CACHE_LOCK:
        _CANDLE_CACHE.clear()


def _cached_candles(symbol: str, timeframe: str, limit: int) -> list[Candle] | None:
    cached = _CANDLE_CACHE.get((symbol, timeframe))
    if cached is None:
        return None
    expires_at, candles = cached
    if time.monotonic() >= expires_at or len(candles) < limit:
        return None
    return list(candles[-limit:])


def _store_candles(symbol: str, timeframe: str, candles: list[Candle]) -> None:
    ttl = _CACHE_TTL_SECONDS[timeframe]
    _CANDLE_CACHE[(symbol, timeframe)] = (time.monotonic() + ttl, list(candles))


class MarketDataUnavailable(RuntimeError):
    pass


def data_mode() -> str:
    return settings.market_data_mode


def provider_for(symbol: str) -> str:
    market_for(symbol)  # validate symbol before selecting an adapter
    if settings.market_data_mode == "demo":
        return "SYNTHETIC_DEMO"
    if settings.market_data_mode == "amarkets_mt5":
        if symbol not in {"XAUUSD", "US30", "NAS100"}:
            raise MarketDataUnavailable("AMarkets MT5 mode supports only XAUUSD, US30 and NAS100.")
        return "AMARKETS_MT5"
    return adapter_for(symbol).provider_id


def provider_policy_for(symbol: str) -> dict[str, str | bool | None]:
    """Describe adapter identity and known usage constraints; not legal advice."""
    provider = provider_for(symbol)
    policies = {
        "SYNTHETIC_DEMO": {
            "provider_id": provider, "usage_scope": "demo_only",
            "commercial_redistribution": False,
            "policy_note": "Synthetic test data only; never represent as a live market feed.",
        },
        "BINANCE_PUBLIC": {
            "provider_id": provider, "usage_scope": "exchange_terms_apply",
            "commercial_redistribution": None,
            "policy_note": "Public exchange API; review Binance terms and market-data rights before external redistribution.",
        },
        "TWELVE_DATA": {
            "provider_id": provider, "usage_scope": "plan_dependent",
            "commercial_redistribution": None,
            "policy_note": "Free Basic is for personal/internal use; external user display or redistribution requires the appropriate commercial plan and market entitlements.",
        },
        "AMARKETS_MT5": {
            "provider_id": provider, "usage_scope": "account_holder_feed",
            "commercial_redistribution": None,
            "policy_note": "Broker account market data; use is subject to AMarkets terms. Public redistribution rights are not established.",
        },
        "YAHOO_FINANCE_FUTURES_PROXY": {
            "provider_id": provider, "usage_scope": "personal_use_restrictions",
            "commercial_redistribution": False,
            "policy_note": "Unofficial futures proxy; Yahoo/yfinance terms do not establish commercial redistribution rights. Do not use for a public/commercial feed without separate permission.",
        },
        "BIQUOTE_CFD": {
            "provider_id": provider, "usage_scope": "free_use_subject_to_provider_terms",
            "commercial_redistribution": None,
            "policy_note": "Indicative broker CFD quotes/candles; data may be delayed, interrupted, incomplete or incorrect. Not exchange-licensed data and no uptime SLA.",
        },
    }
    return policies[provider]


class MarketDataAdapter:
    """Small adapter contract isolating provider selection from the candle pipeline."""

    provider_id = "UNCONFIGURED"

    def fetch(self, symbol: str, timeframe: str, limit: int) -> list[Candle]:
        raise NotImplementedError


class BinancePublicAdapter(MarketDataAdapter):
    provider_id = "BINANCE_PUBLIC"

    def fetch(self, symbol: str, timeframe: str, limit: int) -> list[Candle]:
        return _binance_candles(symbol, timeframe, limit)


class TwelveDataAdapter(MarketDataAdapter):
    provider_id = "TWELVE_DATA"

    def fetch(self, symbol: str, timeframe: str, limit: int) -> list[Candle]:
        return _twelve_data_candles(symbol, timeframe, limit)


class YahooFuturesProxyAdapter(MarketDataAdapter):
    provider_id = "YAHOO_FINANCE_FUTURES_PROXY"

    def fetch(self, symbol: str, timeframe: str, limit: int) -> list[Candle]:
        return _yahoo_candles(symbol, timeframe, limit)


class BiquoteCFDAdapter(MarketDataAdapter):
    provider_id = "BIQUOTE_CFD"

    def fetch(self, symbol: str, timeframe: str, limit: int) -> list[Candle]:
        return _biquote_candles(symbol, timeframe, limit)


_BIQUOTE_SYMBOLS = {"XAUUSD": "XAUUSD", "NAS100": "USTEC", "US30": "US30"}
_BIQUOTE_INTERVALS = {"1m": "1m", "5m": "5m", "15m": "15m", "1h": "1h", "4h": "4h", "1d": "1d"}
_BIQUOTE_LIMITS = {"1m": 300, "5m": 288, "15m": 192, "1h": 168, "4h": 180, "1d": 500}
_BIQUOTE_STATUS_CACHE_TTL_SECONDS = 5
_BIQUOTE_STATUS_CACHE: dict[str, tuple[float, dict]] = {}
_BIQUOTE_STATUS_LOCK = RLock()


def get_biquote_market_state(symbol: str) -> dict:
    """Return a short-lived, validated provider quote/market-state snapshot.

    Biquote reports closed sessions separately from stale quotes. Unknown or
    malformed status is an error: callers must fail closed rather than infer
    that an old candle is fresh.
    """
    normalized = symbol.strip().upper()
    provider_symbol = _BIQUOTE_SYMBOLS.get(normalized)
    if not provider_symbol:
        raise MarketDataUnavailable(f"Biquote market status is not configured for {normalized}.")
    now = time.monotonic()
    with _BIQUOTE_STATUS_LOCK:
        cached = _BIQUOTE_STATUS_CACHE.get(normalized)
        if cached and now < cached[0]:
            return dict(cached[1])
    payload = _get_json(f"https://biquote.io/api/{provider_symbol}")
    if not isinstance(payload, dict):
        raise MarketDataUnavailable(f"Biquote market status response is invalid for {normalized}.")
    state = str(payload.get("marketState", "")).strip().lower()
    stale = payload.get("stale")
    quote_age = payload.get("quoteAgeSeconds")
    if state not in {"open", "closed"} or not isinstance(stale, bool):
        raise MarketDataUnavailable(f"Biquote market status is unverified for {normalized}.")
    try:
        quote_age = float(quote_age)
    except (TypeError, ValueError):
        raise MarketDataUnavailable(f"Biquote quote age is missing for {normalized}.")
    if not math.isfinite(quote_age) or quote_age < 0:
        raise MarketDataUnavailable(f"Biquote quote age is invalid for {normalized}.")
    result = {
        "market_state": state,
        "quote_stale": stale,
        "quote_age_seconds": int(math.ceil(quote_age)),
        "provider_symbol": provider_symbol,
    }
    with _BIQUOTE_STATUS_LOCK:
        _BIQUOTE_STATUS_CACHE[normalized] = (
            time.monotonic() + _BIQUOTE_STATUS_CACHE_TTL_SECONDS, result
        )
    return dict(result)


_ADAPTERS: dict[str, MarketDataAdapter] = {
    "crypto": BinancePublicAdapter(),
    "forex": TwelveDataAdapter(),
    "commodities": YahooFuturesProxyAdapter(),
    "indices": YahooFuturesProxyAdapter(),
}
_BIQUOTE_ADAPTER = BiquoteCFDAdapter()


def adapter_for(symbol: str) -> MarketDataAdapter:
    normalized = symbol.strip().upper()
    if normalized in _BIQUOTE_SYMBOLS:
        return _BIQUOTE_ADAPTER
    market = market_for(normalized)
    adapter = _ADAPTERS.get(market)
    if adapter is None:
        raise MarketDataUnavailable(f"No market-data adapter configured for market: {market}")
    return adapter


def _biquote_candles(symbol: str, timeframe: str, limit: int) -> list[Candle]:
    """Fetch Biquote indicative CFD OHLC; API returns bars newest-first."""
    provider_symbol = _BIQUOTE_SYMBOLS.get(symbol.strip().upper())
    if not provider_symbol:
        raise MarketDataUnavailable(f"Biquote does not support configured symbol: {symbol}")
    maximum = _BIQUOTE_LIMITS[timeframe]
    if not 50 <= limit <= maximum:
        raise ValueError(f"Biquote {timeframe} history limit must be between 50 and {maximum} candles.")
    query = urlencode({"interval": _BIQUOTE_INTERVALS[timeframe], "limit": limit})
    payload = _get_json(f"https://biquote.io/api/{provider_symbol}/ohlc?{query}")
    try:
        bars = payload["bars"]
        if not isinstance(bars, list):
            raise TypeError("bars is not a list")
        closed = [bar for bar in bars if bar.get("isOpen") is False]
        candles = []
        for bar in closed:
            stamp = datetime.fromisoformat(str(bar["openTime"]).replace("Z", "+00:00"))
            if stamp.tzinfo is None:
                stamp = stamp.replace(tzinfo=timezone.utc)
            else:
                stamp = stamp.astimezone(timezone.utc)
            opn, high, low, close = (float(bar[key]) for key in ("open", "high", "low", "close"))
            volume = float(bar.get("tickVolume", bar.get("volume", 0)) or 0)
            if (not all(math.isfinite(value) for value in (opn, high, low, close, volume))
                    or min(opn, high, low, close) <= 0
                    or high < max(opn, close, low)
                    or low > min(opn, close, high)):
                continue
            candles.append(Candle(timestamp=stamp, open=opn, high=high, low=low,
                                  close=close, volume=volume))
        candles.sort(key=lambda candle: candle.timestamp)
        unique = {candle.timestamp: candle for candle in candles}
        result = [unique[stamp] for stamp in sorted(unique)]
        if len(result) < 50:
            raise MarketDataUnavailable(
                f"Biquote returned fewer than 50 valid closed {timeframe} candles for {symbol}."
            )
        return result[-limit:]
    except (KeyError, IndexError, TypeError, ValueError) as exc:
        if isinstance(exc, MarketDataUnavailable):
            raise
        raise MarketDataUnavailable(f"Biquote OHLC response invalid for {symbol} ({timeframe}): {exc}") from exc


def get_demo_candles(symbol: str, timeframe: str = "1h", limit: int = 200) -> list[Candle]:
    market_for(symbol)  # accept only configured symbols or instruments verified by a live provider catalogue
    if timeframe not in TIMEFRAME_MINUTES:
        raise ValueError(f"Unsupported timeframe: {timeframe}")
    if not 50 <= limit <= 500:
        raise ValueError("limit must be between 50 and 500")
    _, base, volatility = SYMBOLS[symbol]
    step = TIMEFRAME_MINUTES[timeframe]
    now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    candles = []
    seed = sum(ord(c) for c in symbol)
    previous = base
    for i in range(limit):
        phase = i + seed
        drift = math.sin(phase / 13.0) * volatility * 0.08
        wave = math.sin(phase / 5.2) * volatility * 0.20
        close = base * (1 + drift + wave + (i / max(limit, 1) - 0.5) * volatility * 0.25)
        open_price = previous
        high = max(open_price, close) * (1 + volatility * 0.035)
        low = min(open_price, close) * (1 - volatility * 0.035)
        volume = 100 + abs(math.sin(phase / 3.0)) * 900
        timestamp = now - __import__("datetime").timedelta(minutes=step * (limit - i))
        candles.append(Candle(timestamp=timestamp, open=open_price, high=high, low=low,
                              close=close, volume=volume))
        previous = close
    return candles


def _get_json(url: str) -> dict | list:
    request = Request(url, headers={"User-Agent": "OrbitTradeAI/0.1", "Accept": "application/json"})
    last_error = None
    # One short retry absorbs transient network resets without allowing a
    # provider outage to stall the scanner for an extended period.
    for attempt in range(2):
        try:
            with urlopen(request, timeout=settings.market_data_timeout_seconds) as response:
                payload = response.read().decode("utf-8")
            return json.loads(payload)
        except HTTPError as exc:
            last_error = exc
            if attempt == 0 and exc.code in {429, 500, 502, 503, 504}:
                time.sleep(0.25)
                continue
            break
        except (URLError, TimeoutError, OSError, ValueError) as exc:
            last_error = exc
            if attempt == 0 and isinstance(exc, (URLError, TimeoutError, OSError)):
                time.sleep(0.25)
                continue
            break
    # Provider URLs may contain credentials in query parameters (for example,
    # Twelve Data's apikey). Never echo the raw exception/URL into API errors.
    status = getattr(last_error, "code", None)
    reason = f"HTTP {status}" if status is not None else type(last_error).__name__
    raise MarketDataUnavailable(
        f"Market data provider request failed ({reason})."
    ) from last_error


def _binance_candles(symbol: str, timeframe: str, limit: int) -> list[Candle]:
    """Fetch up to 5,000 chronological candles using Binance's 1,000-row page limit."""
    if not 50 <= limit <= 5000:
        raise ValueError("Binance history limit must be between 50 and 5000 candles.")
    endpoint = "https://data-api.binance.vision/api/v3/klines"
    interval = BINANCE_INTERVALS[timeframe]
    pages: list[list] = []
    end_time = None
    remaining = limit
    while remaining > 0:
        page_size = min(1000, remaining)
        params = {"symbol": symbol, "interval": interval, "limit": page_size}
        if end_time is not None:
            params["endTime"] = end_time
        payload = _get_json(f"{endpoint}?{urlencode(params)}")
        if not isinstance(payload, list) or not payload:
            if not pages:
                raise MarketDataUnavailable("Binance returned no candle data.")
            break
        pages.append(payload)
        remaining -= len(payload)
        # Binance returns each page oldest-first. Move the next request to just
        # before this page's first open time to avoid overlap and duplicates.
        first_open_time = int(payload[0][0])
        if len(payload) < page_size or first_open_time <= 0:
            break
        end_time = first_open_time - 1

    rows = [row for page in reversed(pages) for row in page]
    unique = {int(row[0]): row for row in rows}
    candles = []
    for open_time in sorted(unique):
        row = unique[open_time]
        candles.append(Candle(
            timestamp=datetime.fromtimestamp(open_time / 1000, tz=timezone.utc),
            open=float(row[1]), high=float(row[2]), low=float(row[3]),
            close=float(row[4]), volume=float(row[5]),
        ))
    return candles[-limit:]


YAHOO_SYMBOLS = {
    "XAUUSD": "GC=F",    # COMEX Gold futures
    "USOIL": "CL=F",     # NYMEX WTI crude oil futures
    "UKOIL": "BZ=F",     # ICE Brent crude oil futures
    "US30": "YM=F",      # Dow Jones futures proxy
    "NAS100": "NQ=F",    # Nasdaq-100 futures proxy
}
YAHOO_INTERVALS = {"1m": "1m", "5m": "5m", "15m": "15m", "1h": "60m", "4h": "60m", "1d": "1d"}


def _aggregate_hourly_to_four_hour_candles(
    hourly_rows: list[Candle], now: datetime | None = None
) -> list[Candle]:
    """Build only complete, UTC-aligned 4h candles from contiguous hourly bars.

    Yahoo's 60m feed is used as the source for 4h futures-proxy candles. Grouping
    every four array elements is unsafe because exchange closures and missing
    bars shift the grouping boundary and can create candles spanning >4 hours.
    """
    current_time = now or datetime.now(timezone.utc)
    if current_time.tzinfo is None:
        current_time = current_time.replace(tzinfo=timezone.utc)
    current_epoch = current_time.timestamp()
    four_hours = 4 * 60 * 60
    one_hour = 60 * 60
    buckets: dict[int, list[Candle]] = {}

    for candle in hourly_rows:
        timestamp = candle.timestamp.astimezone(timezone.utc)
        epoch = int(timestamp.timestamp())
        bucket_start = epoch - (epoch % four_hours)
        # Do not expose a still-forming 4h candle to the signal engine.
        if bucket_start + four_hours > current_epoch:
            continue
        buckets.setdefault(bucket_start, []).append(candle)

    aggregated = []
    for bucket_start in sorted(buckets):
        chunk = sorted(buckets[bucket_start], key=lambda item: item.timestamp)
        expected = [
            datetime.fromtimestamp(bucket_start + offset * one_hour, tz=timezone.utc)
            for offset in range(4)
        ]
        actual = [item.timestamp.astimezone(timezone.utc) for item in chunk]
        # Missing/duplicate hourly bars invalidate the aggregate rather than
        # silently producing a misleadingly wide or short 4h candle.
        if actual != expected:
            continue
        aggregated.append(Candle(
            timestamp=expected[0],
            open=chunk[0].open,
            high=max(item.high for item in chunk),
            low=min(item.low for item in chunk),
            close=chunk[-1].close,
            volume=sum(item.volume for item in chunk),
        ))
    return aggregated


def _yahoo_candles(symbol: str, timeframe: str, limit: int) -> list[Candle]:
    """Public futures proxy feed; not an exact broker CFD or spot quote."""
    query = urlencode({"interval": YAHOO_INTERVALS[timeframe],
                       "range": "7d" if timeframe == "1m" else "1mo" if timeframe in {"5m", "15m"} else "3mo" if timeframe in {"1h", "4h"} else "2y",
                       "includePrePost": "true"})
    payload = _get_json(f"https://query1.finance.yahoo.com/v8/finance/chart/{YAHOO_SYMBOLS[symbol]}?{query}")
    try:
        result = payload["chart"]["result"][0]
        stamps = result["timestamp"]
        quote = result["indicators"]["quote"][0]
        rows = []
        volumes = quote.get("volume") or [0] * len(stamps)
        for i, stamp in enumerate(stamps):
            values = [quote[key][i] for key in ("open", "high", "low", "close")]
            if any(value is None for value in values):
                continue
            rows.append(Candle(
                timestamp=datetime.fromtimestamp(stamp, tz=timezone.utc),
                open=float(values[0]), high=float(values[1]), low=float(values[2]),
                close=float(values[3]), volume=float(volumes[i] or 0)))
        if timeframe == "4h":
            rows = _aggregate_hourly_to_four_hour_candles(rows)
        rows = rows[-limit:]
        if len(rows) < 50:
            raise MarketDataUnavailable(f"Yahoo Finance returned fewer than 50 candles for {symbol}.")
        return rows
    except (KeyError, IndexError, TypeError, ValueError) as exc:
        raise MarketDataUnavailable(f"Yahoo Finance response invalid for {symbol}: {exc}") from exc


def _twelve_data_candles(symbol: str, timeframe: str, limit: int) -> list[Candle]:
    if not settings.twelve_data_api_key:
        raise MarketDataUnavailable(
            "Forex live data requires a Twelve Data API key. Set TWELVE_DATA_API_KEY; "
            "or keep MARKET_DATA_MODE=demo."
        )
    normalized = symbol.strip().upper().replace("/", "").replace("-", "")
    if len(normalized) != 6 or not normalized.isalpha():
        raise MarketDataUnavailable(
            f"Unsupported Forex symbol format: {symbol}. Expected a provider-listed six-letter pair."
        )
    pair = f"{normalized[:3]}/{normalized[3:]}"
    query = urlencode({
        "symbol": pair, "interval": TWELVE_INTERVALS[timeframe],
        "outputsize": limit, "order": "ASC", "timezone": "UTC",
        "apikey": settings.twelve_data_api_key,
    })
    payload = _get_json(f"https://api.twelvedata.com/time_series?{query}")
    if not isinstance(payload, dict) or "values" not in payload:
        message = payload.get("message", "Twelve Data returned no candle data.") if isinstance(payload, dict) else "Invalid Twelve Data response."
        raise MarketDataUnavailable(message)
    candles = []
    for row in payload["values"]:
        # Twelve Data daily candles may use date-only values (YYYY-MM-DD),
        # while intraday candles include a time component. fromisoformat handles
        # both; naive provider timestamps are explicitly interpreted as UTC.
        stamp = datetime.fromisoformat(row["datetime"].replace("Z", "+00:00"))
        if stamp.tzinfo is None:
            stamp = stamp.replace(tzinfo=timezone.utc)
        else:
            stamp = stamp.astimezone(timezone.utc)
        candles.append(Candle(
            timestamp=stamp, open=float(row["open"]), high=float(row["high"]),
            low=float(row["low"]), close=float(row["close"]),
            volume=float(row.get("volume") or 0),
        ))
    return candles


def _exclude_forming_intraday_candles(
    candles: list[Candle],
    timeframe: str,
    now: datetime | None = None,
    *,
    provider_id: str | None = None,
) -> list[Candle]:
    """Keep only completed bars whose open-time convention is well-defined.

    Binance and Twelve Data use UTC-aligned daily candles, so their current
    daily bar must be excluded just like an unfinished intraday bar. Yahoo
    daily futures candles follow exchange sessions and are deliberately not
    filtered using a fixed UTC-day boundary.
    """
    if timeframe not in {"1m", "5m", "15m", "1h", "4h"}:
        if not (timeframe == "1d" and provider_id in {"BINANCE_PUBLIC", "TWELVE_DATA"}):
            return list(candles)
    current_time = now or datetime.now(timezone.utc)
    if current_time.tzinfo is None:
        current_time = current_time.replace(tzinfo=timezone.utc)
    duration_seconds = TIMEFRAME_MINUTES[timeframe] * 60
    return [
        candle for candle in candles
        if candle.timestamp.astimezone(timezone.utc).timestamp() + duration_seconds
        <= current_time.timestamp()
    ]



def assess_data_age(
    latest: Candle,
    timeframe: str,
    market: str,
    now: datetime | None = None,
    *,
    provider_id: str | None = None,
    market_state: str | None = None,
) -> dict[str, int | str]:
    """Estimate completed-candle age without pretending to know market sessions.

    Intraday candle age starts at its close boundary. Daily bars use their
    provider timestamp directly because session-based daily bars do not share
    a reliable fixed UTC close boundary across providers.
    """
    if timeframe not in TIMEFRAME_MINUTES:
        raise ValueError(f"Unsupported timeframe: {timeframe}")
    current_time = now or datetime.now(timezone.utc)
    if current_time.tzinfo is None:
        current_time = current_time.replace(tzinfo=timezone.utc)
    candle_time = latest.timestamp
    if candle_time.tzinfo is None:
        candle_time = candle_time.replace(tzinfo=timezone.utc)
    if timeframe != "1d":
        candle_time = candle_time + timedelta(
            minutes=TIMEFRAME_MINUTES[timeframe]
        )
    age_seconds = max(0, int((current_time - candle_time).total_seconds()))

    # Crypto trades continuously; wider limits are used for session-based
    # markets to reduce false alarms during normal closures. These are age
    # thresholds, not exchange calendars or proof of provider availability.
    thresholds = (
        {"1m": 90, "5m": 15 * 60, "15m": 45 * 60, "1h": 3 * 3600, "4h": 12 * 3600, "1d": 36 * 3600}
        if market == "crypto"
        else {"1m": 15 * 60, "5m": 30 * 60, "15m": 2 * 3600, "1h": 8 * 3600, "4h": 32 * 3600, "1d": 5 * 24 * 3600}
    )
    threshold = thresholds[timeframe]
    # For Biquote CFDs, use tighter intraday limits only while the provider
    # explicitly reports an open session. Closed sessions are classified
    # separately by the caller; this avoids false stale alarms at weekends.
    if provider_id == "BIQUOTE_CFD" and market_state == "open":
        thresholds = {"1m": 120, "5m": 7 * 60, "15m": 20 * 60,
                      "1h": 3 * 3600, "4h": 12 * 3600, "1d": 36 * 3600}
        threshold = thresholds[timeframe]
    return {
        "data_age_seconds": age_seconds,
        "freshness_threshold_seconds": threshold,
        "freshness_status": "recent" if age_seconds <= threshold else "old",
    }

def get_gold_spot_reference() -> dict:
    """Fetch a delayed, attribution-required gold spot reference; never used for signals."""
    global _REFERENCE_PRICE_CACHE
    with _REFERENCE_LOCK:
        now_mono = time.monotonic()
        if _REFERENCE_PRICE_CACHE and now_mono < _REFERENCE_PRICE_CACHE[0]:
            return dict(_REFERENCE_PRICE_CACHE[1])
        payload = _get_json("https://api.goldprice.dev/v1/prices?symbol=XAU-USD-SPOT")
        try:
            rows = payload["symbols"]
            row = next(item for item in rows if item.get("symbol") == "XAU")
            price = float(row["price"])
            if not math.isfinite(price) or price <= 0:
                raise ValueError("Invalid gold reference price")
            computed_at = datetime.fromisoformat(row["computed_at"].replace("Z", "+00:00"))
            if computed_at.tzinfo is None:
                computed_at = computed_at.replace(tzinfo=timezone.utc)
            delayed_minutes = int(payload.get("delayed_minutes", 15))
            if delayed_minutes < 15:
                delayed_minutes = 15
            result = {
                "symbol": "XAUUSD", "price": price,
                "quote_currency": row.get("quote_currency", "USD"),
                "unit": row.get("unit", "troy_ounce"),
                "contract_type": row.get("contract_type", "spot"),
                "computed_at": computed_at.astimezone(timezone.utc),
                "delayed_minutes": delayed_minutes,
                "is_stale": bool(row.get("is_stale", False)),
                "is_reference_only": True,
                "source": "Goldprice.dev",
                "attribution_url": "https://goldprice.dev",
                "usage_note": "مرجع اسپات با تأخیر؛ برای تولید سیگنال یا جایگزینی کندل‌های موتور تحلیل استفاده نمی‌شود.",
            }
        except (KeyError, StopIteration, TypeError, ValueError) as exc:
            raise MarketDataUnavailable(f"Gold spot reference response invalid: {exc}") from exc
        _REFERENCE_PRICE_CACHE = (now_mono + _REFERENCE_PRICE_CACHE_TTL_SECONDS, result)
        return dict(result)


def clear_reference_price_cache() -> None:
    global _REFERENCE_PRICE_CACHE
    with _REFERENCE_LOCK:
        _REFERENCE_PRICE_CACHE = None

def get_candles(symbol: str, timeframe: str = "1h", limit: int = 200) -> list[Candle]:
    symbol = symbol.strip().upper()
    # Resolve against the provider catalogue so newly listed live instruments
    # do not require a code change or a static SYMBOLS entry.
    market_for(symbol)
    if timeframe not in TIMEFRAME_MINUTES:
        raise ValueError(f"Unsupported timeframe: {timeframe}")
    if settings.market_data_mode == "demo":
        if not 50 <= limit <= 500:
            raise ValueError("Demo history limit must be between 50 and 500.")
        return get_demo_candles(symbol, timeframe, limit)
    if settings.market_data_mode == "amarkets_mt5":
        if symbol not in {"XAUUSD", "US30", "NAS100"}:
            raise MarketDataUnavailable("AMarkets MT5 mode supports only XAUUSD, US30 and NAS100.")
        from .mt5_feed import get_candles as get_mt5_candles, MT5FeedUnavailable
        try:
            return get_mt5_candles(symbol, timeframe, limit)
        except MT5FeedUnavailable as exc:
            raise MarketDataUnavailable(str(exc)) from exc
    if settings.market_data_mode != "live":
        raise MarketDataUnavailable("MARKET_DATA_MODE must be 'demo', 'live' or 'amarkets_mt5'.")
    provider_id = adapter_for(symbol).provider_id
    provider_limit = _BIQUOTE_LIMITS[timeframe] if provider_id == "BIQUOTE_CFD" else (5000 if provider_id in {"BINANCE_PUBLIC", "TWELVE_DATA", "YAHOO_FINANCE_FUTURES_PROXY"} else 500)
    if limit < 50:
        raise ValueError("Market-data history limit must be at least 50 candles.")
    # Biquote exposes a rolling window whose size differs by timeframe. Clamp
    # oversized consumers (e.g. the signal route's 250-bar request) to the
    # provider's documented available history instead of failing the request.
    effective_limit = min(limit, provider_limit)

    # Serialize misses per instrument/timeframe, not globally. A slow provider
    # response for one symbol must not block quotes for every other market.
    cache_key = (symbol, timeframe)
    with _CACHE_LOCK:
        cached = _cached_candles(symbol, timeframe, effective_limit)
        if cached is not None:
            return cached
        fetch_lock = _CANDLE_FETCH_LOCKS.setdefault(cache_key, RLock())

    with fetch_lock:
        # Another caller for this exact key may have populated the cache while
        # this request waited for the per-key lock.
        with _CACHE_LOCK:
            cached = _cached_candles(symbol, timeframe, effective_limit)
            if cached is not None:
                return cached

        # Network I/O happens outside the global cache lock so unrelated
        # instruments and the gold-reference endpoint remain responsive.
        candles = adapter_for(symbol).fetch(symbol, timeframe, effective_limit)
        candles = _exclude_forming_intraday_candles(
            candles, timeframe, provider_id=provider_id
        )
        if len(candles) < 50:
            raise MarketDataUnavailable("Provider returned fewer than 50 complete candles; analysis refused.")
        with _CACHE_LOCK:
            _store_candles(symbol, timeframe, candles)
        return list(candles[-effective_limit:])


def market_for(symbol: str) -> str:
    symbol = symbol.strip().upper()
    configured = SYMBOLS.get(symbol)
    if configured is not None:
        return configured[0]
    if settings.market_data_mode != "live":
        raise ValueError(f"Unsupported symbol: {symbol}")

    # Dynamic instruments are accepted only when the live provider catalogue
    # has independently verified the exact symbol and marks signal analysis
    # as supported. Import lazily to avoid the market_catalog -> market_data
    # module dependency becoming an import cycle during startup.
    from .market_catalog import get_market_catalog
    catalogue = get_market_catalog()
    for item in catalogue.get("items", []):
        if (item.get("symbol", "").upper() == symbol
                and item.get("analysis_supported") is True
                and item.get("market") in {"crypto", "forex"}):
            return item["market"]
    raise ValueError(f"Unsupported or unverified live symbol: {symbol}")


def is_paper_supported(symbol: str) -> bool:
    """Keep paper execution aligned with the instrument catalogue's capability flags."""
    market = market_for(symbol)
    if settings.market_data_mode == "amarkets_mt5":
        # MT5 contract sizing and quote-currency conversion are not validated yet.
        return False
    return market in {"crypto", "forex"}
