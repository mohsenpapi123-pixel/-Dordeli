"""Read-only instrument catalogue for the configured market-data providers.

This catalogue does not imply that every listed instrument is enabled for signal
analysis or paper orders. Those paths remain allow-listed until sizing and
quote-currency conversion are validated for each instrument.
"""
from datetime import datetime, timezone
from threading import RLock
from urllib.parse import urlencode
from urllib.request import Request, urlopen
import json
import time

from .config import settings
from .market_data import SYMBOLS, MarketDataUnavailable

_CACHE_TTL = 1800
_cache_lock = RLock()
_cache = {"expires": 0.0, "items": None, "warnings": []}


def _fetch_json(url: str):
    request = Request(url, headers={"User-Agent": "OrbitTradeAI/0.1", "Accept": "application/json"})
    try:
        with urlopen(request, timeout=settings.market_data_timeout_seconds) as response:
            return json.loads(response.read().decode("utf-8"))
    except Exception as exc:
        raise MarketDataUnavailable(f"Instrument catalogue provider failed: {exc}") from exc


def _fallback_items():
    return [
        {"symbol": symbol, "market": details[0], "provider": "SYNTHETIC_DEMO" if settings.market_data_mode == "demo" else ("BINANCE_PUBLIC" if details[0] == "crypto" else "YAHOO_FINANCE_FUTURES_PROXY" if details[0] in {"commodities", "indices"} else "TWELVE_DATA"),
         "status": "configured", "analysis_supported": (details[0] != "forex" or bool(settings.twelve_data_api_key)), "paper_supported": details[0] in {"crypto", "forex"}}
        for symbol, details in SYMBOLS.items()
    ]


def get_market_catalog(force_refresh: bool = False):
    """Return cached provider catalogue; in demo mode expose only configured examples."""
    if settings.market_data_mode == "demo":
        return {"updated_at": datetime.now(timezone.utc).isoformat(), "mode": "DEMO",
                "items": _fallback_items(), "warnings": ["حالت نمایشی: قیمت‌ها ساختگی‌اند و زنده نیستند.", "XAUUSD/US30/NAS100 در حالت زنده با قرارداد آتی به‌عنوان جانشین نمایش داده می‌شوند، نه قیمت دقیق CFD بروکر."]}

    if settings.market_data_mode == "amarkets_mt5":
        from . import mt5_feed
        broker_items = mt5_feed.get_catalog()
        if broker_items:
            first = broker_items[0]
            complete = all(item.get("catalog_complete") is True for item in broker_items)
            count_note = (
                f"تعداد نمادهای ترمینال: {first.get('terminal_symbol_count')}؛ "
                f"تعداد دریافت‌شده: {first.get('returned_symbol_count')}."
                if first.get("terminal_symbol_count", -1) >= 0 else
                "تعداد کل نمادهای ترمینال در دسترس نبود؛ کامل‌بودن فهرست تأیید نشده است."
            )
            warnings = [
                "فهرست شامل نمادهای موجود در ترمینال MT5 است؛ ممکن است نمادهای سفارشی یا غیرفعال نیز در آن باشند.",
                count_note,
                "فقط XAUUSD، US30 و NAS100 برای تحلیل سیگنال فعال‌اند؛ سایر نمادها فقط جهت مشاهده‌اند."
            ]
            if not complete:
                warnings.append("کامل‌بودن کاتالوگ تأیید نشده است؛ اختلاف شمارش یا محدودیت ۲۰۰۰ نماد وجود دارد.")
            return {"updated_at": datetime.now(timezone.utc).isoformat(), "mode": "AMARKETS_MT5",
                    "items": broker_items, "warnings": warnings}
        items = [
            {"symbol": symbol, "market": SYMBOLS[symbol][0], "provider": "AMARKETS_MT5",
             "status": "broker_feed", "analysis_supported": True, "paper_supported": False}
            for symbol in ("XAUUSD", "US30", "NAS100")
        ]
        return {"updated_at": datetime.now(timezone.utc).isoformat(), "mode": "AMARKETS_MT5",
                "items": items, "warnings": [
                    "فهرست فقط شامل نمادهای تحلیلی متصل به حساب AMarkets MT5 است.",
                    "نمادهای واقعی بروکر و قیمت Bid/Ask در کارت منبع داده نمایش داده می‌شوند."
                ]}

    with _cache_lock:
        if not force_refresh and _cache["items"] is not None and time.monotonic() < _cache["expires"]:
            return {"updated_at": _cache["updated_at"], "mode": "LIVE",
                    "items": list(_cache["items"]), "warnings": list(_cache["warnings"])}

        items, warnings = [], []
        try:
            payload = _fetch_json("https://data-api.binance.vision/api/v3/exchangeInfo")
            for row in payload.get("symbols", []):
                if row.get("status") != "TRADING" or not row.get("isSpotTradingAllowed", False):
                    continue
                symbol = row.get("symbol")
                if not symbol:
                    continue
                items.append({
                    "symbol": symbol, "market": "crypto", "provider": "BINANCE_PUBLIC",
                    "status": "TRADING", "base_asset": row.get("baseAsset"),
                    "quote_asset": row.get("quoteAsset"),
                    "analysis_supported": True,
                    # Listing on Binance Spot validates the instrument for market analysis;
                    # paper sizing remains restricted to explicitly configured symbols.
                    "paper_supported": symbol in SYMBOLS,
                })
        except MarketDataUnavailable as exc:
            warnings.append(str(exc))

        if settings.twelve_data_api_key:
            try:
                query = urlencode({"apikey": settings.twelve_data_api_key})
                payload = _fetch_json(f"https://api.twelvedata.com/forex_pairs?{query}")
                for row in payload.get("data", []):
                    raw = row.get("symbol", "")
                    symbol = raw.replace("/", "").upper()
                    if not symbol:
                        continue
                    items.append({
                        "symbol": symbol, "display_symbol": raw, "market": "forex",
                        "provider": "TWELVE_DATA", "status": "listed",
                        "base_asset": row.get("currency_base"),
                        "quote_asset": row.get("currency_quote"),
                        "category": row.get("currency_group"),
                        "analysis_supported": True,
                        # Twelve Data's authenticated forex catalogue validates the pair;
                        # candle availability is still checked on every provider request.
                        "paper_supported": symbol in SYMBOLS,
                    })
            except MarketDataUnavailable as exc:
                warnings.append(str(exc))
        else:
            warnings.append("Forex catalogue unavailable: configure TWELVE_DATA_API_KEY. Existing configured FX examples remain available.")

        # Keep configured FX and signal-only index/commodity proxies visible.
        known = {item["symbol"] for item in items}
        for symbol, details in SYMBOLS.items():
            if details[0] == "forex" and symbol not in known:
                items.append({"symbol": symbol, "market": "forex",
                    "provider": "TWELVE_DATA", "status": "configured",
                    "analysis_supported": bool(settings.twelve_data_api_key), "paper_supported": True})
            elif details[0] in {"commodities", "indices"} and symbol not in known:
                items.append({"symbol": symbol, "market": details[0],
                    "provider": "YAHOO_FINANCE_FUTURES_PROXY", "status": "configured",
                    "analysis_supported": True, "paper_supported": False})
        if any(item["market"] in {"commodities", "indices"} for item in items):
            warnings.append("Gold and index prices use futures proxies (GC=F, YM=F, NQ=F), not exact broker CFD quotes.")

        # When the optional read-only AMarkets bridge is online, merge its
        # complete terminal inventory into the cloud LIVE catalogue. This does
        # not change the active price provider or enable analysis for unknown symbols.
        from . import mt5_feed
        broker_catalog = mt5_feed.get_catalog()
        if broker_catalog:
            live_by_symbol = {item["symbol"].upper(): item for item in items}
            for broker_item in broker_catalog:
                broker_symbol = str(broker_item.get("symbol", "")).strip()
                if not broker_symbol:
                    continue
                existing = live_by_symbol.get(broker_symbol.upper())
                if existing is not None:
                    existing["broker_catalog_source"] = "AMARKETS_MT5"
                    existing["broker_symbol"] = str(
                        broker_item.get("broker_symbol")
                        or broker_item.get("display_symbol")
                        or broker_symbol
                    )
                    existing["broker_trade_status"] = broker_item.get("trade_status", "unknown")
                    existing["broker_visible"] = broker_item.get("visible") is True
                    existing["broker_selected"] = broker_item.get("selected") is True
                    existing["broker_custom"] = broker_item.get("custom") is True
                    existing["broker_catalog_complete"] = broker_item.get("catalog_complete") is True
                    existing["terminal_symbol_count"] = broker_item.get("terminal_symbol_count", -1)
                    existing["returned_symbol_count"] = broker_item.get("returned_symbol_count", 0)
                else:
                    catalog_only = dict(broker_item)
                    catalog_only.update({
                        "provider": "AMARKETS_MT5_CATALOG_ONLY",
                        "status": "broker_catalog_only",
                        "broker_catalog_source": "AMARKETS_MT5",
                        "broker_symbol": broker_symbol,
                        "analysis_supported": False,
                        "paper_supported": False,
                    })
                    items.append(catalog_only)
            warnings.append(
                "فهرست نمادهای ترمینال AMarkets به کاتالوگ LIVE افزوده شده است؛ "
                "نمادهای فقط‌فهرست قیمت یا سیگنال مستقل ندارند و منبع قیمت هر نماد جداگانه مشخص است."
            )
            if not all(row.get("catalog_complete") is True for row in broker_catalog):
                warnings.append(
                    "کامل‌بودن فهرست بروکر تأیید نشده است؛ تعداد کل نمادها نامشخص است یا محدودیت دریافت وجود دارد."
                )

        if not items:
            raise MarketDataUnavailable("No instrument catalogue is available from configured providers.")

        # Stable ordering and unique symbols.
        unique = {item["symbol"]: item for item in items}
        ordered = sorted(unique.values(), key=lambda item: (item["market"], item["symbol"]))
        updated = datetime.now(timezone.utc).isoformat()
        _cache.update({"expires": time.monotonic() + _CACHE_TTL,
                       "items": ordered, "warnings": warnings, "updated_at": updated})
        return {"updated_at": updated, "mode": "LIVE",
                "items": list(ordered), "warnings": list(warnings)}


def clear_catalog_cache():
    with _cache_lock:
        _cache.update({"expires": 0.0, "items": None, "warnings": []})
