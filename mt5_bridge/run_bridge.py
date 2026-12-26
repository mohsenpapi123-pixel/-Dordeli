"""Read-only AMarkets MT5 market-data bridge.

Run on the Windows PC where the official MetaTrader 5 terminal is installed
and logged in. This script contains no order, position-modification, or account
fund-transfer calls.
"""
from __future__ import annotations

import os
import time
import hashlib
import ipaddress
from datetime import datetime, timedelta, timezone
from typing import Any
from urllib.parse import urlsplit

import MetaTrader5 as mt5
import requests

def validate_backend_url(value: str) -> str:
    """Never send the bridge bearer token to a remote HTTP endpoint."""
    candidate = value.strip().rstrip("/")
    parsed = urlsplit(candidate)
    if parsed.scheme not in {"http", "https"} or not parsed.hostname:
        raise ValueError("ORBIT_BACKEND_URL must be an absolute HTTP(S) URL.")
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise ValueError("ORBIT_BACKEND_URL must not contain credentials, query, or fragment.")
    if parsed.path not in {"", "/"}:
        raise ValueError("ORBIT_BACKEND_URL must be a server base URL without a path.")
    if parsed.scheme == "http":
        host = parsed.hostname.lower().rstrip(".")
        local_host = host == "localhost" or host.endswith(".localhost") or host.endswith(".local")
        try:
            address = ipaddress.ip_address(host)
            local_host = local_host or address.is_private or address.is_loopback or address.is_link_local
        except ValueError:
            pass
        if not local_host:
            raise ValueError("Remote ORBIT_BACKEND_URL endpoints must use HTTPS.")
    # Accessing .port also validates malformed/out-of-range port values.
    _ = parsed.port
    return f"{parsed.scheme}://{parsed.netloc}"


API_BASE = validate_backend_url(os.getenv("ORBIT_BACKEND_URL", "http://127.0.0.1:8000"))
API_TOKEN = os.getenv("ORBIT_API_TOKEN", "").strip()
MT5_PATH = os.getenv("MT5_TERMINAL_PATH", "").strip() or None
POLL_SECONDS = max(1.0, float(os.getenv("ORBIT_POLL_SECONDS", "2")))
CANDLE_REFRESH_SECONDS = max(15.0, float(os.getenv("ORBIT_CANDLE_REFRESH_SECONDS", "60")))
RECONNECT_SECONDS = max(2.0, float(os.getenv("ORBIT_RECONNECT_SECONDS", "5")))
CANDLE_LIMIT = 500
# MetaTrader5 Python API timestamps (tick.time/time_msc and bar time)
# are Unix timestamps in UTC. Do not reinterpret them as broker-local wall time.

TIMEFRAMES = {
    "1m": mt5.TIMEFRAME_M1,
    "5m": mt5.TIMEFRAME_M5,
    "15m": mt5.TIMEFRAME_M15,
    "1h": mt5.TIMEFRAME_H1,
    "4h": mt5.TIMEFRAME_H4,
    "1d": mt5.TIMEFRAME_D1,
}
ALIASES = {
    "XAUUSD": ("XAUUSD", "GOLD", "XAU"),
    "US30": ("US30", "DJ30", "WS30", "DOW30", "US30CASH"),
    "NAS100": ("NAS100", "USTEC", "NASDAQ100", "NAS100CASH", "NQ100"),
}


def _normalise(value: str) -> str:
    return "".join(ch for ch in value.upper() if ch.isalnum())


def resolve_symbol(canonical: str, available: list[Any]) -> str:
    """Resolve broker suffixes conservatively; ambiguous matches require override."""
    override = os.getenv(f"ORBIT_SYMBOL_{canonical}", "").strip()
    names = [item.name for item in available]
    if override:
        if override not in names:
            raise RuntimeError(f"Configured {canonical} symbol {override!r} is not in Market Watch.")
        return override

    aliases = {_normalise(alias) for alias in ALIASES[canonical]}
    ranked: list[tuple[int, str]] = []
    for name in names:
        normal = _normalise(name)
        if normal in aliases:
            ranked.append((100, name))
        elif any(normal.startswith(alias) or normal.endswith(alias) for alias in aliases):
            ranked.append((80, name))
        elif any(alias in normal for alias in aliases):
            ranked.append((60, name))
    if not ranked:
        raise RuntimeError(
            f"No AMarkets symbol found for {canonical}. Add it to Market Watch or set ORBIT_SYMBOL_{canonical}."
        )
    best = max(score for score, _ in ranked)
    winners = sorted(name for score, name in ranked if score == best)
    if len(winners) != 1:
        raise RuntimeError(
            f"Ambiguous {canonical} matches: {', '.join(winners)}. Set ORBIT_SYMBOL_{canonical} explicitly."
        )
    return winners[0]


def _utc_iso(epoch_seconds: float) -> str:
    """Convert the MT5 Unix timestamp directly to UTC without timezone shifting."""
    return datetime.fromtimestamp(epoch_seconds, tz=timezone.utc).isoformat()


def read_tick(broker_symbol: str) -> dict[str, Any]:
    tick = mt5.symbol_info_tick(broker_symbol)
    if tick is None or tick.bid <= 0 or tick.ask <= 0 or tick.ask < tick.bid:
        raise RuntimeError(f"No valid Bid/Ask quote for {broker_symbol}.")
    tick_epoch = getattr(tick, "time_msc", 0) / 1000.0 or float(tick.time)
    return {"bid": float(tick.bid), "ask": float(tick.ask), "time": _utc_iso(tick_epoch)}



def _deal_type_name(value: int) -> str:
    names = {
        getattr(mt5, "DEAL_TYPE_BUY", 0): "buy",
        getattr(mt5, "DEAL_TYPE_SELL", 1): "sell",
        getattr(mt5, "DEAL_TYPE_BALANCE", 2): "balance",
        getattr(mt5, "DEAL_TYPE_CREDIT", 3): "credit",
        getattr(mt5, "DEAL_TYPE_CHARGE", 4): "charge",
        getattr(mt5, "DEAL_TYPE_CORRECTION", 5): "correction",
        getattr(mt5, "DEAL_TYPE_BONUS", 6): "bonus",
        getattr(mt5, "DEAL_TYPE_COMMISSION", 7): "commission",
        getattr(mt5, "DEAL_TYPE_COMMISSION_DAILY", -100): "commission",
        getattr(mt5, "DEAL_TYPE_COMMISSION_MONTHLY", -101): "commission",
        getattr(mt5, "DEAL_TYPE_COMMISSION_AGENT_DAILY", -102): "commission",
        getattr(mt5, "DEAL_TYPE_COMMISSION_AGENT_MONTHLY", -103): "commission",
        getattr(mt5, "DEAL_TYPE_INTEREST", 12): "interest",
        getattr(mt5, "DEAL_TYPE_BUY_CANCELED", 13): "buy_canceled",
        getattr(mt5, "DEAL_TYPE_SELL_CANCELED", 14): "sell_canceled",
        getattr(mt5, "DEAL_TYPE_DIVIDEND", 15): "dividend",
        getattr(mt5, "DEAL_TYPE_DIVIDEND_FRANKED", 16): "dividend",
        getattr(mt5, "DEAL_TYPE_TAX", 17): "tax",
    }
    return names.get(value, "other")


def _deal_entry_name(value: int) -> str:
    names = {
        getattr(mt5, "DEAL_ENTRY_IN", 0): "in",
        getattr(mt5, "DEAL_ENTRY_OUT", 1): "out",
        getattr(mt5, "DEAL_ENTRY_INOUT", 2): "inout",
        getattr(mt5, "DEAL_ENTRY_OUT_BY", 3): "out_by",
    }
    return names.get(value, "other")


def read_account_snapshot(
    previous_deals: list[dict[str, Any]] | None = None,
    previous_history_available: bool = False,
    refresh_history: bool = True,
) -> dict[str, Any]:
    """Collect account data using MT5 read APIs only; never send orders or modify positions."""
    account = mt5.account_info()
    if account is None:
        raise RuntimeError(f"MT5 account information unavailable: {mt5.last_error()}")
    currency = str(getattr(account, "currency", "") or "").upper()
    leverage = int(getattr(account, "leverage", 0) or 0)
    if not currency or leverage < 1:
        raise RuntimeError("MT5 account returned invalid currency or leverage metadata.")

    positions = []
    for position in list(mt5.positions_get() or [])[:100]:
        side = "buy" if int(position.type) == getattr(mt5, "POSITION_TYPE_BUY", 0) else "sell"
        positions.append({
            "ticket": str(position.ticket),
            "symbol": str(position.symbol),
            "side": side,
            "volume": float(position.volume),
            "price_open": float(position.price_open),
            "price_current": float(position.price_current),
            "stop_loss": float(position.sl) if float(position.sl) > 0 else None,
            "take_profit": float(position.tp) if float(position.tp) > 0 else None,
            "profit": float(position.profit),
            "swap": float(position.swap),
            "opened_at": _utc_iso(float(position.time)),
        })

    now = datetime.now(timezone.utc)
    if refresh_history:
        raw_deals = mt5.history_deals_get(now - timedelta(days=90), now)
        history_available = raw_deals is not None
        if raw_deals is None:
            print(f"[WARN] MT5 deal history unavailable: {mt5.last_error()}")
            raw_deals = ()
        sorted_deals = sorted(
            raw_deals,
            key=lambda item: int(getattr(item, "time_msc", 0) or int(item.time * 1000)),
            reverse=True,
        )[:250]
        deals = []
        for deal in sorted_deals:
            deals.append({
                "ticket": str(deal.ticket),
                "symbol": str(getattr(deal, "symbol", "") or "BALANCE"),
                "type": _deal_type_name(int(deal.type)),
                "entry": _deal_entry_name(int(getattr(deal, "entry", -1))),
                "volume": float(getattr(deal, "volume", 0.0) or 0.0),
                "price": float(getattr(deal, "price", 0.0) or 0.0),
                "profit": float(getattr(deal, "profit", 0.0) or 0.0),
                "commission": float(getattr(deal, "commission", 0.0) or 0.0),
                "swap": float(getattr(deal, "swap", 0.0) or 0.0),
                "fee": float(getattr(deal, "fee", 0.0) or 0.0),
                "time": _utc_iso(float(getattr(deal, "time_msc", 0) or int(deal.time * 1000)) / 1000.0),
            })
    else:
        deals = previous_deals or []
        history_available = previous_history_available

    margin_level = getattr(account, "margin_level", None)
    return {
        "balance": float(account.balance),
        "equity": float(account.equity),
        "profit": float(account.profit),
        "margin": float(account.margin),
        "margin_free": float(account.margin_free),
        "margin_level": float(margin_level) if margin_level is not None and float(margin_level) > 0 else None,
        "currency": currency,
        "leverage": leverage,
        "positions": positions,
        "deals": deals,
        "history_available": history_available,
    }


def read_closed_candles(broker_symbol: str, timeframe: str) -> list[dict[str, Any]]:
    # MT5 position 0 is the still-forming candle. Exclude it explicitly.
    rates = mt5.copy_rates_from_pos(broker_symbol, TIMEFRAMES[timeframe], 0, CANDLE_LIMIT + 1)
    if rates is None or len(rates) < 51:
        raise RuntimeError(f"Not enough {timeframe} history for {broker_symbol}; received {0 if rates is None else len(rates)} bars.")
    closed = rates[:-1][-CANDLE_LIMIT:]
    result = []
    for row in closed:
        result.append({
            "timestamp": _utc_iso(float(row["time"])),
            "open": float(row["open"]),
            "high": float(row["high"]),
            "low": float(row["low"]),
            "close": float(row["close"]),
            "volume": float(row["tick_volume"]),
        })
    return result


def _instrument_catalog(available: list[Any], terminal_total: int | None) -> list[dict[str, Any]]:
    """Build a bounded catalogue and report whether it covers the full terminal inventory."""
    returned_count = min(len(available), 2000)
    catalog_complete = (
        isinstance(terminal_total, int)
        and not isinstance(terminal_total, bool)
        and terminal_total == len(available)
        and len(available) <= 2000
    )
    items = []
    for info in available[:2000]:
        name = str(getattr(info, "name", "")).strip()
        if not name or len(name) > 80:
            continue
        path = str(getattr(info, "path", "") or "")[:160]
        description = str(getattr(info, "description", "") or "")[:160]
        hint = f"{path} {description}".lower()
        if any(token in hint for token in ("forex", "fx", "currency")):
            market = "forex"
        elif any(token in hint for token in ("crypto", "bitcoin", "ethereum")):
            market = "crypto"
        elif any(token in hint for token in ("index", "indices", "cash")):
            market = "indices"
        elif any(token in hint for token in ("metal", "gold", "silver", "commodity")):
            market = "commodities"
        else:
            market = "other"
        items.append({
            "symbol": name, "display_symbol": name, "market": market,
            "provider": "AMARKETS_MT5", "status": "broker_listed",
            "description": description, "path": path,
            "base_asset": str(getattr(info, "currency_base", "") or "")[:16],
            "quote_asset": str(getattr(info, "currency_profit", "") or "")[:16],
            # MQL5 SYMBOL_TRADE_MODE_*: 0 disabled, 1 long-only,
            # 2 short-only, 3 close-only, 4 full.
            "trade_mode": int(getattr(info, "trade_mode", -1)),
            "visible": bool(getattr(info, "visible", False)),
            "selected": bool(getattr(info, "select", False)),
            "custom": bool(getattr(info, "custom", False)),
            "catalog_complete": catalog_complete,
            "terminal_symbol_count": terminal_total if isinstance(terminal_total, int) else -1,
            "returned_symbol_count": returned_count,
        })
    return items


def connect_mt5() -> tuple[str, dict[str, str], str, list[dict[str, Any]]]:
    """Initialize the terminal and resolve the broker symbols after every reconnect."""
    initialized = mt5.initialize(path=MT5_PATH) if MT5_PATH else mt5.initialize()
    if not initialized:
        raise RuntimeError(f"MT5 initialize failed: {mt5.last_error()}")
    account = mt5.account_info()
    if account is None:
        mt5.shutdown()
        raise RuntimeError("MT5 terminal is not logged in. Log in inside the official terminal first.")
    server = str(account.server)
    if "amarkets" not in server.lower():
        mt5.shutdown()
        raise RuntimeError(f"Connected server {server!r} does not look like AMarkets.")

    available = list(mt5.symbols_get(group="*") or [])
    terminal_total = mt5.symbols_total()
    if terminal_total is None or terminal_total < 0:
        print("[WARN] MT5 could not report total terminal symbols; catalogue completeness is unknown.")
    resolved: dict[str, str] = {}
    unresolved: list[str] = []
    for canonical in ALIASES:
        try:
            broker_symbol = resolve_symbol(canonical, available)
        except RuntimeError as exc:
            # A broker account may not offer every asset class. Keep the bridge
            # usable for the symbols it does offer instead of failing the entire
            # connection because (for example) an index CFD is unavailable.
            unresolved.append(f"{canonical}: {exc}")
            continue
        if not mt5.symbol_select(broker_symbol, True):
            error = mt5.last_error()
            unresolved.append(f"{canonical} ({broker_symbol}): Market Watch selection failed: {error}")
            continue
        resolved[canonical] = broker_symbol

    if not resolved:
        details = "; ".join(unresolved) or "No supported ORBIT instruments were resolved."
        print("[WARN] No supported ORBIT market symbols; continuing with the read-only account feed only:", details)
    for warning in unresolved:
        print("[WARN] Instrument unavailable; continuing with the available instruments:", warning)
    # Send a one-way account identity fingerprint; never transmit the account login itself.
    account_fingerprint = hashlib.sha256(f"{server}:{account.login}".encode("utf-8")).hexdigest()
    print("Connected to MT5 server:", server)
    print("Read-only symbol map:", resolved)
    return server, resolved, account_fingerprint, _instrument_catalog(available, terminal_total)


def terminal_is_connected() -> bool:
    terminal = mt5.terminal_info()
    return terminal is not None and bool(getattr(terminal, "connected", False))


def account_identity_matches(
    account: Any, expected_server: str, expected_fingerprint: str
) -> bool:
    """Return False as soon as the logged-in account differs from the cached identity."""
    if account is None:
        return False
    current_server = str(getattr(account, "server", ""))
    current_login = getattr(account, "login", None)
    if not current_server or current_login is None or current_server != expected_server:
        return False
    current_fingerprint = hashlib.sha256(
        f"{current_server}:{current_login}".encode("utf-8")
    ).hexdigest()
    return current_fingerprint == expected_fingerprint


def terminal_identity_matches(expected_server: str, expected_fingerprint: str) -> bool:
    # Read account_info on every poll: MT5 can switch accounts without disconnecting.
    return account_identity_matches(
        mt5.account_info(), expected_server, expected_fingerprint
    )


def main() -> None:
    headers = {"Content-Type": "application/json"}
    if API_TOKEN:
        headers["Authorization"] = f"Bearer {API_TOKEN}"
    session = requests.Session()
    server: str | None = None
    account_fingerprint: str | None = None
    resolved: dict[str, str] = {}
    instruments: list[dict[str, Any]] = []
    last_candle_refresh = 0.0
    last_account_refresh = 0.0
    last_account_post = 0.0
    last_deal_refresh = 0.0
    account_snapshot: dict[str, Any] | None = None

    try:
        while True:
            try:
                # A terminal restart or network/login interruption invalidates the
                # old symbol map. Reinitialize and discover symbols again.
                connected = terminal_is_connected()
                identity_matches = (
                    server is not None
                    and connected
                    and terminal_identity_matches(server, account_fingerprint or "")
                )
                if server is None or not connected or not identity_matches:
                    if server is not None and connected and not identity_matches:
                        print("[WARN] MT5 account/server changed; discarding cached identity and market state.")
                    elif server is not None:
                        print("[WARN] MT5 connection lost; retrying terminal connection.")
                    mt5.shutdown()
                    try:
                        server, resolved, account_fingerprint, instruments = connect_mt5()
                        last_candle_refresh = 0.0
                        last_account_refresh = 0.0
                        last_account_post = 0.0
                        last_deal_refresh = 0.0
                        account_snapshot = None
                    except Exception as exc:
                        server, resolved, account_fingerprint, instruments = None, {}, None, []
                        account_snapshot = None
                        print(f"[WARN] MT5 reconnect failed: {exc}")
                        time.sleep(RECONNECT_SECONDS)
                        continue

                markets: dict[str, Any] = {}
                refresh_candles = time.monotonic() - last_candle_refresh >= CANDLE_REFRESH_SECONDS
                for canonical, broker_symbol in resolved.items():
                    # History is fetched independently from quotes. A closed market
                    # or a temporarily missing tick must not block candle delivery.
                    item: dict[str, Any] = {
                        "broker_symbol": broker_symbol,
                        "tick": None,
                        "candles": {},
                    }
                    try:
                        tick_data = read_tick(broker_symbol)
                        tick_age = (datetime.now(timezone.utc) - datetime.fromisoformat(
                            tick_data["time"].replace("Z", "+00:00")
                        )).total_seconds()
                        if tick_age > 20 or tick_age < -10:
                            if not refresh_candles:
                                # Skip repeated stale quote uploads between history refreshes.
                                continue
                            print(
                                f"[MARKET CLOSED] {canonical} ({broker_symbol}) "
                                f"last quote is {tick_age:.0f}s old; refreshing closed history only."
                            )
                        else:
                            item["tick"] = tick_data
                            print(
                                f"[MT5 TICK] {canonical} ({broker_symbol}) "
                                f"bid={tick_data['bid']} ask={tick_data['ask']} "
                                f"time={tick_data['time']} age={tick_age:.2f}s"
                            )
                    except Exception as exc:
                        print(f"[WARN] {canonical} ({broker_symbol}) quote unavailable: {exc}")

                    if refresh_candles:
                        for timeframe in TIMEFRAMES:
                            try:
                                item["candles"][timeframe] = read_closed_candles(broker_symbol, timeframe)
                            except Exception as exc:
                                print(f"[WARN] {canonical} ({broker_symbol}) {timeframe} history: {exc}")

                    # Do not submit empty records: the backend requires at least a
                    # fresh quote or 50 validated closed candles for a symbol.
                    if item["tick"] is not None or any(item["candles"].values()):
                        markets[canonical] = item

                if time.monotonic() - last_account_refresh >= 15.0:
                    try:
                        refresh_history = account_snapshot is None or time.monotonic() - last_deal_refresh >= 60.0
                        account_snapshot = read_account_snapshot(
                            previous_deals=account_snapshot.get("deals", []) if account_snapshot else None,
                            previous_history_available=account_snapshot.get("history_available", False) if account_snapshot else False,
                            refresh_history=refresh_history,
                        )
                        last_account_refresh = time.monotonic()
                        if refresh_history:
                            last_deal_refresh = time.monotonic()
                        print("[ACCOUNT] Read-only balance, equity, open positions and recent deals refreshed.")
                    except Exception as exc:
                        account_snapshot = None
                        print(f"[WARN] MT5 read-only account snapshot unavailable: {exc}")

                has_live_ticks = any(
                    item.get("tick") is not None for item in markets.values()
                )
                should_send_snapshot = (
                    has_live_ticks
                    or (bool(markets) and refresh_candles)
                    or (account_snapshot is not None and time.monotonic() - last_account_post >= 15.0)
                )
                if should_send_snapshot:
                    payload = {
                        "provider": "AMARKETS_MT5",
                        "account": account_snapshot,
                        "server": server,
                        "account_fingerprint": account_fingerprint,
                        "instruments": instruments,
                        "received_at": datetime.now(timezone.utc).isoformat(),
                        "markets": markets,
                    }
                    try:
                        response = session.post(
                            f"{API_BASE}/api/v1/mt5/ingest",
                            json=payload,
                            headers=headers,
                            timeout=10,
                        )
                        if not response.ok:
                            try:
                                error_detail = response.json()
                            except ValueError:
                                error_detail = response.text[:1000]
                            print(
                                f"[ERROR] ORBIT backend HTTP {response.status_code}: "
                                f"{error_detail}"
                            )
                            response.raise_for_status()
                        print(datetime.now().strftime("%H:%M:%S"), response.json())
                        last_account_post = time.monotonic()
                        if refresh_candles:
                            last_candle_refresh = time.monotonic()
                    except requests.RequestException as exc:
                        print("[ERROR] ORBIT backend:", exc)

                time.sleep(POLL_SECONDS)
            except KeyboardInterrupt:
                print("Stopping MT5 bridge.")
                break
            except Exception as exc:
                # Unexpected MT5/API wrapper errors should not kill the long-running
                # bridge. Force a clean MT5 initialization on the next cycle.
                print(f"[ERROR] Bridge cycle failed; reconnecting: {exc}")
                mt5.shutdown()
                server, resolved, account_fingerprint, instruments = None, {}, None, []
                account_snapshot = None
                last_account_refresh = 0.0
                last_account_post = 0.0
                last_deal_refresh = 0.0
                time.sleep(RECONNECT_SECONDS)
    finally:
        session.close()
        mt5.shutdown()


if __name__ == "__main__":
    main()
