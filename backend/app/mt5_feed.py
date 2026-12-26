"""In-memory, read-only snapshots pushed by the Windows MetaTrader 5 bridge."""
from datetime import datetime, timedelta, timezone
from math import isfinite
import re
from threading import RLock

from .market_data import TIMEFRAME_MINUTES
from .models import Candle

_ALLOWED_SYMBOLS = {"XAUUSD", "US30", "NAS100"}
_ALLOWED_TIMEFRAMES = {"1m", "5m", "15m", "1h", "4h", "1d"}
_MAX_TICK_AGE_SECONDS = 20
_MAX_FUTURE_TICK_SECONDS = 10
_lock = RLock()
_snapshots: dict[str, dict] = {}
_active_identity: tuple[str, str] | None = None
_catalog_snapshot: dict | None = None
_account_snapshot: dict | None = None


class MT5FeedUnavailable(RuntimeError):
    pass


def _classify_catalog_market(row: dict) -> str:
    """Infer a useful market category when broker symbol paths are incomplete."""
    allowed = {"forex", "crypto", "indices", "commodities", "other"}
    supplied = str(row.get("market", "other")).lower()
    path = str(row.get("path", "") or "").lower()
    description = str(row.get("description", "") or "").lower()
    name = str(row.get("symbol", "") or "").upper()
    base = str(row.get("base_asset", "") or "").upper()
    quote = str(row.get("quote_asset", "") or "").upper()
    hint = f"{path} {description} {name}".lower()

    if any(token in hint for token in ("crypto", "bitcoin", "ethereum", "altcoin")):
        return "crypto"
    if any(token in hint for token in ("forex", "fx", "currency", "major pair", "minor pair")):
        return "forex"
    if any(token in hint for token in ("index", "indices", "cash index", "us30", "nas100", "spx500", "dax")):
        return "indices"
    if any(token in hint for token in ("metal", "gold", "silver", "platinum", "palladium", "commodity", "oil", "crude", "natural gas")):
        return "commodities"

    currencies = {
        "USD", "EUR", "GBP", "JPY", "CHF", "CAD", "AUD", "NZD", "CNY",
        "CNH", "HKD", "SGD", "SEK", "NOK", "DKK", "PLN", "CZK", "HUF",
        "TRY", "ZAR", "MXN", "BRL", "INR", "ILS", "AED", "SAR",
    }
    if len(base) == 3 and len(quote) == 3 and base in currencies and quote in currencies and base != quote:
        return "forex"
    if base in {"XAU", "XAG", "XPT", "XPD"} or name.startswith(("XAU", "XAG", "XPT", "XPD")):
        return "commodities"
    if supplied in allowed and supplied != "other":
        return supplied
    return "other"


def _parse_aware_datetime(value, field: str) -> datetime:
    if isinstance(value, str):
        value = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if not isinstance(value, datetime) or value.tzinfo is None:
        raise ValueError(f"{field} must include a timezone")
    return value.astimezone(timezone.utc)



def _finite_number(value, field: str, *, allow_negative: bool = True, nullable: bool = False):
    if value is None and nullable:
        return None
    if isinstance(value, bool):
        raise ValueError(f"{field} must be a finite number")
    try:
        number = float(value)
    except (TypeError, ValueError):
        raise ValueError(f"{field} must be a finite number")
    if not isfinite(number):
        raise ValueError(f"{field} must be a finite number")
    if not allow_negative and number < 0:
        raise ValueError(f"{field} must be non-negative")
    return number


def _parse_account_snapshot(raw: dict, received_at: datetime, server: str, fingerprint: str) -> dict:
    if not isinstance(raw, dict):
        raise ValueError("account snapshot must be an object")
    currency = str(raw.get("currency", "")).strip().upper()
    if not re.fullmatch(r"[A-Z0-9]{3,10}", currency):
        raise ValueError("account currency is invalid")
    leverage = raw.get("leverage")
    if isinstance(leverage, bool) or not isinstance(leverage, int) or not 1 <= leverage <= 100000:
        raise ValueError("account leverage is invalid")

    summary = {
        "balance": _finite_number(raw.get("balance"), "account.balance"),
        "equity": _finite_number(raw.get("equity"), "account.equity"),
        "profit": _finite_number(raw.get("profit"), "account.profit"),
        "margin": _finite_number(raw.get("margin"), "account.margin", allow_negative=False),
        "margin_free": _finite_number(raw.get("margin_free"), "account.margin_free"),
        "margin_level": _finite_number(raw.get("margin_level"), "account.margin_level", allow_negative=False, nullable=True),
        "currency": currency,
        "leverage": leverage,
    }

    raw_positions = raw.get("positions", [])
    raw_deals = raw.get("deals", [])
    if not isinstance(raw_positions, list) or not isinstance(raw_deals, list):
        raise ValueError("account positions and deals must be arrays")

    positions = []
    for row in raw_positions[:100]:
        if not isinstance(row, dict):
            continue
        symbol = str(row.get("symbol", "")).strip()[:40]
        side = str(row.get("side", "")).lower()
        if not symbol or side not in {"buy", "sell"}:
            continue
        positions.append({
            "ticket": str(row.get("ticket", ""))[:32],
            "symbol": symbol,
            "side": side,
            "volume": _finite_number(row.get("volume"), "position.volume", allow_negative=False),
            "price_open": _finite_number(row.get("price_open"), "position.price_open", allow_negative=False),
            "price_current": _finite_number(row.get("price_current"), "position.price_current", allow_negative=False),
            "stop_loss": _finite_number(row.get("stop_loss"), "position.stop_loss", allow_negative=False, nullable=True),
            "take_profit": _finite_number(row.get("take_profit"), "position.take_profit", allow_negative=False, nullable=True),
            "profit": _finite_number(row.get("profit", 0), "position.profit"),
            "swap": _finite_number(row.get("swap", 0), "position.swap"),
            "opened_at": _parse_aware_datetime(row.get("opened_at"), "position.opened_at").isoformat(),
        })

    deals = []
    for row in raw_deals[:250]:
        if not isinstance(row, dict):
            continue
        symbol = str(row.get("symbol", "")).strip()[:40]
        deal_type = str(row.get("type", "other")).lower()[:24]
        if not symbol:
            symbol = "BALANCE"
        deals.append({
            "ticket": str(row.get("ticket", ""))[:32],
            "symbol": symbol,
            "type": deal_type,
            "entry": str(row.get("entry", "other")).lower()[:16],
            "volume": _finite_number(row.get("volume", 0), "deal.volume", allow_negative=False),
            "price": _finite_number(row.get("price", 0), "deal.price", allow_negative=False),
            "profit": _finite_number(row.get("profit", 0), "deal.profit"),
            "commission": _finite_number(row.get("commission", 0), "deal.commission"),
            "swap": _finite_number(row.get("swap", 0), "deal.swap"),
            "fee": _finite_number(row.get("fee", 0), "deal.fee"),
            "time": _parse_aware_datetime(row.get("time"), "deal.time").isoformat(),
        })
    return {
        **summary,
        "positions": positions,
        "deals": deals,
        "history_available": raw.get("history_available") is True,
        "received_at": received_at.isoformat(),
        "server": server,
        "account_fingerprint": fingerprint,
        "history_days": 90,
    }

def ingest(payload: dict) -> dict:
    global _active_identity, _catalog_snapshot, _account_snapshot
    if payload.get("provider") != "AMARKETS_MT5":
        raise ValueError("Unsupported MT5 provider")

    bridge_received_at = _parse_aware_datetime(payload.get("received_at"), "received_at")
    backend_received_at = datetime.now(timezone.utc)
    clock_skew = (bridge_received_at - backend_received_at).total_seconds()
    raw_server = payload.get("server", "AMarkets MT5")
    if not isinstance(raw_server, str):
        raise ValueError("MT5 server identity must be text")
    server = raw_server.strip()[:80]
    if not server:
        raise ValueError("MT5 server identity is required")
    raw_fingerprint = payload.get("account_fingerprint", "")
    if not isinstance(raw_fingerprint, str):
        raise ValueError("MT5 account fingerprint must be text")
    account_fingerprint = raw_fingerprint.strip()
    # Empty fingerprints remain supported for legacy/missing-identity handling,
    # but a supplied fingerprint must be a complete SHA-256 hex digest.
    if account_fingerprint and not re.fullmatch(r"[0-9a-fA-F]{64}", account_fingerprint):
        raise ValueError("MT5 account fingerprint must be a 64-character SHA-256 hex digest")

    raw_account = payload.get("account")
    markets = payload.get("markets", {})
    if not isinstance(markets, dict) or (not markets and raw_account is None):
        raise ValueError("markets or a read-only account snapshot must be supplied")
    parsed_account = _parse_account_snapshot(raw_account, backend_received_at, server, account_fingerprint) if raw_account is not None else None

    parsed = {}
    rejected_ticks = []
    rejected_tick_details = []
    for symbol, item in markets.items():
        symbol = str(symbol).upper()
        if symbol not in _ALLOWED_SYMBOLS or not isinstance(item, dict):
            continue
        tick = item.get("tick")
        valid_tick = None
        if isinstance(tick, dict):
            try:
                bid = float(tick.get("bid", 0))
                ask = float(tick.get("ask", 0))
                tick_time = _parse_aware_datetime(tick.get("time"), "tick.time")
                tick_age = (backend_received_at - tick_time).total_seconds()
            except (TypeError, ValueError):
                rejected_ticks.append(symbol)
            else:
                invalid_reasons = []
                if not isfinite(bid) or not isfinite(ask) or bid <= 0 or ask <= 0:
                    invalid_reasons.append("invalid_bid_ask")
                if ask < bid:
                    invalid_reasons.append("ask_below_bid")
                if tick_age > _MAX_TICK_AGE_SECONDS:
                    invalid_reasons.append(f"stale_{tick_age:.1f}s")
                if tick_age < -_MAX_FUTURE_TICK_SECONDS:
                    invalid_reasons.append(f"future_{abs(tick_age):.1f}s")
                if invalid_reasons:
                    rejected_ticks.append(symbol)
                    rejected_tick_details.append(
                        f"{symbol}(bid={bid},ask={ask},age={tick_age:.1f}s,"
                        f"time={tick_time.isoformat()},reason={'+'.join(invalid_reasons)})"
                    )
                else:
                    valid_tick = {"bid": bid, "ask": ask, "time": tick_time}

        # Closed candle history is independent of quote freshness. A market can
        # be closed for hours while its last completed bars remain valid analysis data.
        raw_candles = item.get("candles", {})
        candles_by_tf = {}
        if isinstance(raw_candles, dict):
            for timeframe, rows in raw_candles.items():
                if timeframe not in _ALLOWED_TIMEFRAMES or not isinstance(rows, list):
                    continue
                candles = []
                for row in rows[-500:]:
                    try:
                        candles.append(Candle.model_validate(row))
                    except (TypeError, ValueError):
                        continue
                duration = timedelta(minutes=TIMEFRAME_MINUTES[timeframe])
                candles = [
                    candle for candle in candles
                    if all(isfinite(value) for value in (candle.open, candle.high, candle.low, candle.close, candle.volume))
                    and candle.open > 0 and candle.high >= max(candle.open, candle.close)
                    and candle.low <= min(candle.open, candle.close) and candle.low > 0
                    and candle.volume >= 0
                    and candle.timestamp.tzinfo is not None
                    and candle.timestamp.astimezone(timezone.utc) + duration <= backend_received_at
                ]
                unique_candles = {}
                for candle in candles:
                    stamp = candle.timestamp.astimezone(timezone.utc).timestamp()
                    unique_candles[stamp] = candle
                candles = [unique_candles[stamp] for stamp in sorted(unique_candles)]
                if len(candles) >= 50:
                    candles_by_tf[timeframe] = candles

        if valid_tick is None and not candles_by_tf:
            continue
        parsed[symbol] = {
            "broker_symbol": str(item.get("broker_symbol", symbol))[:80],
            "tick": valid_tick,
            "candles": candles_by_tf,
            "received_at": backend_received_at if valid_tick is not None else None,
            "bridge_received_at": bridge_received_at,
            "clock_skew_seconds": round(clock_skew, 3),
            "server": server,
            "account_fingerprint": account_fingerprint,
        }

    # Reject payloads that contain neither a usable live quote nor enough
    # closed-candle history. A stale/invalid quote may still accompany valid
    # candles, in which case historical analysis must remain available.
    if not parsed and parsed_account is None:
        details = "; ".join(rejected_tick_details)
        suffix = f": {details}" if details else ""
        raise ValueError(f"No valid MT5 symbols, ticks, or account snapshot were supplied (stale or invalid){suffix}")

    raw_instruments = payload.get("instruments", [])
    catalog = []
    if isinstance(raw_instruments, list):
        seen = set()
        for row in raw_instruments[:2000]:
            if not isinstance(row, dict):
                continue
            name = str(row.get("symbol", "")).strip()[:80]
            if not name or name.upper() in seen:
                continue
            seen.add(name.upper())
            market = _classify_catalog_market(row)
            raw_trade_mode = row.get("trade_mode", -1)
            trade_mode = raw_trade_mode if isinstance(raw_trade_mode, int) and not isinstance(raw_trade_mode, bool) else -1
            trade_status = {
                0: "disabled", 1: "long_only", 2: "short_only",
                3: "close_only", 4: "full",
            }.get(trade_mode, "unknown")
            catalog.append({
                "symbol": name, "display_symbol": name, "market": market,
                "provider": "AMARKETS_MT5", "status": "terminal_symbol",
                "description": str(row.get("description", ""))[:160],
                "path": str(row.get("path", ""))[:160],
                "base_asset": str(row.get("base_asset", ""))[:16],
                "quote_asset": str(row.get("quote_asset", ""))[:16],
                "trade_mode": trade_mode,
                "trade_status": trade_status,
                "can_open_new_positions": trade_mode in {1, 2, 4},
                "visible": row.get("visible") is True,
                "selected": row.get("selected") is True,
                "custom": row.get("custom") is True,
                "catalog_complete": row.get("catalog_complete") is True,
                "terminal_symbol_count": (
                    row.get("terminal_symbol_count")
                    if isinstance(row.get("terminal_symbol_count"), int)
                    and not isinstance(row.get("terminal_symbol_count"), bool)
                    else -1
                ),
                "returned_symbol_count": (
                    row.get("returned_symbol_count")
                    if isinstance(row.get("returned_symbol_count"), int)
                    and not isinstance(row.get("returned_symbol_count"), bool)
                    else -1
                ),
                "analysis_supported": name.upper() in _ALLOWED_SYMBOLS,
                "paper_supported": False,
            })

    # The app and analysis API use stable canonical names (XAUUSD/US30/NAS100),
    # while brokers commonly suffix or rename the corresponding terminal symbol
    # (for example GOLD.a). Expose a selectable canonical row linked to that exact
    # broker instrument so the UI can request supported analysis without losing
    # the broker's real symbol name.
    canonical_markets = {
        "XAUUSD": "commodities",
        "US30": "indices",
        "NAS100": "indices",
    }
    catalog_by_name = {item["symbol"].upper(): item for item in catalog}
    for canonical, snapshot in parsed.items():
        broker_symbol = snapshot["broker_symbol"]
        broker_item = catalog_by_name.get(broker_symbol.upper())
        canonical_item = catalog_by_name.get(canonical)
        if canonical_item:
            canonical_item["analysis_supported"] = True
            canonical_item["display_symbol"] = broker_symbol
            canonical_item["broker_symbol"] = broker_symbol
            continue
        catalog.append({
            "symbol": canonical,
            "display_symbol": broker_symbol,
            "broker_symbol": broker_symbol,
            "market": canonical_markets[canonical],
            "provider": "AMARKETS_MT5",
            "status": "analysis_mapping",
            "description": broker_item.get("description", "") if broker_item else "",
            "path": broker_item.get("path", "") if broker_item else "",
            "trade_mode": broker_item.get("trade_mode", -1) if broker_item else -1,
            "trade_status": broker_item.get("trade_status", "unknown") if broker_item else "unknown",
            "can_open_new_positions": False,
            "visible": broker_item.get("visible", False) if broker_item else False,
            "selected": broker_item.get("selected", False) if broker_item else False,
            "custom": broker_item.get("custom", False) if broker_item else False,
            "catalog_complete": broker_item.get("catalog_complete", False) if broker_item else False,
            "terminal_symbol_count": broker_item.get("terminal_symbol_count", -1) if broker_item else -1,
            "returned_symbol_count": broker_item.get("returned_symbol_count", -1) if broker_item else -1,
            "analysis_supported": True,
            "paper_supported": False,
        })

    accepted = []
    identity_changed = False
    with _lock:
        incoming_identity = (server, account_fingerprint)
        if _active_identity is not None:
            old_server, old_fingerprint = _active_identity
            server_changed = server != old_server
            account_changed = account_fingerprint != old_fingerprint
            identity_changed = server_changed or account_changed
            if identity_changed:
                # Never mix quotes, candle history, or catalogues across accounts.
                _snapshots.clear()
                _catalog_snapshot = None
                _account_snapshot = None
        _active_identity = incoming_identity
        if parsed_account is not None:
            _account_snapshot = parsed_account
        if catalog:
            _catalog_snapshot = {
                "items": catalog, "received_at": backend_received_at,
                "server": server, "account_fingerprint": account_fingerprint,
            }

        for symbol, incoming in parsed.items():
            previous = _snapshots.get(symbol)
            if previous:
                if incoming["broker_symbol"] != previous["broker_symbol"]:
                    identity_changed = True
                else:
                    merged_candles = dict(previous.get("candles", {}))
                    merged_candles.update(incoming.get("candles", {}))
                    incoming["candles"] = merged_candles

                # Never replace a known-good quote with a stale/missing quote.
                if incoming["tick"] is None:
                    incoming["tick"] = previous.get("tick")
                    incoming["received_at"] = previous.get("received_at")
                    incoming["bridge_received_at"] = previous.get("bridge_received_at")
                    incoming["clock_skew_seconds"] = previous.get("clock_skew_seconds", 0)
                elif previous.get("tick") and incoming["tick"]["time"] < previous["tick"]["time"]:
                    incoming["tick"] = previous["tick"]
                    incoming["received_at"] = previous.get("received_at")
                    incoming["bridge_received_at"] = previous.get("bridge_received_at")
                    incoming["clock_skew_seconds"] = previous.get("clock_skew_seconds", 0)
            incoming["identity_changed"] = identity_changed
            _snapshots[symbol] = incoming
            accepted.append(symbol)

    return {
        "accepted_symbols": sorted(accepted),
        "rejected_stale_or_invalid_symbols": sorted(rejected_ticks),
        "server": server,
        "backend_received_at": backend_received_at,
        "bridge_clock_skew_seconds": round(clock_skew, 3),
        "identity_changed": identity_changed,
    }



def get_account() -> dict:
    with _lock:
        snapshot = _account_snapshot
        if not snapshot:
            raise MT5FeedUnavailable("No read-only MT5 account snapshot has been received. Start the bridge on the logged-in AMarkets terminal.")
        age = (datetime.now(timezone.utc) - datetime.fromisoformat(snapshot["received_at"])).total_seconds()
        if age > 45 or age < -10:
            raise MT5FeedUnavailable("MT5 account snapshot is stale; check the terminal and bridge connection.")
        return dict(snapshot)



def get_candles(symbol: str, timeframe: str, limit: int) -> list[Candle]:
    with _lock:
        snapshot = _snapshots.get(symbol.upper())
        # Historical closed candles remain usable after the live quote expires.
        rows = snapshot.get("candles", {}).get(timeframe, []) if snapshot else []
        if len(rows) < 50:
            raise MT5FeedUnavailable(f"MT5 bridge has not supplied enough closed candles for {symbol} {timeframe}.")
        return list(rows[-limit:])


def get_status(symbol: str) -> dict:
    with _lock:
        snapshot = _snapshots.get(symbol.upper())
        if not snapshot:
            raise MT5FeedUnavailable(f"No MT5 snapshot is available for {symbol}.")
        if not snapshot.get("tick"):
            raise MT5FeedUnavailable(f"No fresh MT5 quote is available for {symbol}; historical analysis may still be available.")
        backend_now = datetime.now(timezone.utc)
        snapshot_age = (backend_now - snapshot["received_at"]).total_seconds()
        tick_age = (backend_now - snapshot["tick"]["time"]).total_seconds()
        if snapshot_age > _MAX_TICK_AGE_SECONDS:
            raise MT5FeedUnavailable("MT5 bridge snapshot is stale; check the terminal and bridge process.")
        if tick_age > _MAX_TICK_AGE_SECONDS or tick_age < -_MAX_FUTURE_TICK_SECONDS:
            raise MT5FeedUnavailable("MT5 quote timestamp is stale or ahead of backend time; check PC clock and market feed.")
        return {
            "provider": "AMARKETS_MT5",
            "broker_symbol": snapshot["broker_symbol"],
            "server": snapshot["server"],
            "bid": snapshot["tick"]["bid"],
            "ask": snapshot["tick"]["ask"],
            "tick_at": snapshot["tick"]["time"],
            "tick_age_seconds": round(max(0, tick_age), 2),
            "tick_fresh": True,
            "received_at": snapshot["received_at"],
            "bridge_received_at": snapshot["bridge_received_at"],
            "clock_skew_seconds": snapshot["clock_skew_seconds"],
            "clock_warning": abs(snapshot["clock_skew_seconds"]) > 30,
            "identity_changed": snapshot.get("identity_changed", False),
        }


def get_catalog() -> list[dict]:
    with _lock:
        if not _catalog_snapshot:
            return []
        age = (datetime.now(timezone.utc) - _catalog_snapshot["received_at"]).total_seconds()
        if age > _MAX_TICK_AGE_SECONDS:
            return []
        return list(_catalog_snapshot["items"])


def clear() -> None:
    global _active_identity, _catalog_snapshot, _account_snapshot
    with _lock:
        _snapshots.clear()
        _active_identity = None
        _catalog_snapshot = None
        _account_snapshot = None
