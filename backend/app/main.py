from fastapi import FastAPI, HTTPException, Query, Request
from fastapi.responses import JSONResponse
import hmac

_AI_EXPLANATION_REQUESTS: dict[str, list[float]] = {}
from fastapi.middleware.cors import CORSMiddleware
from .config import settings
from .market_data import get_candles, get_gold_spot_reference, get_biquote_market_state, SYMBOLS, data_mode, provider_for, provider_policy_for, market_for, MarketDataUnavailable, assess_data_age
from .market_catalog import get_market_catalog
from .news import get_forex_news
from .economic_calendar import get_economic_calendar, get_calendar_countries
from .hybrid_engine import analyze, higher_timeframe_for, apply_higher_timeframe_confirmation
from .strategy_research import _strategy_signal
from .backtest import run_backtest
from .strategy_research import compare_strategies
from .calibration import evaluate_directional_estimates
from .ai_explanation import explain_signal
from . import mt5_feed
from .indicators import ema, adx
from .models import Candle
from datetime import datetime, timezone, timedelta

app = FastAPI(title=settings.app_name, version=settings.version,
              description="Market analysis and signal generation only. No order execution.")
app.add_middleware(CORSMiddleware, allow_origins=settings.cors_allowed_origins, allow_credentials=False,
                   allow_methods=["GET", "OPTIONS"], allow_headers=["Authorization", "Content-Type"])


def _is_public_analysis_request(request: Request) -> bool:
    """Allow only public, read-only market-analysis APIs; keep private account data protected."""
    if request.method != "GET":
        return False
    path = request.url.path
    if path in {"/health", "/docs", "/openapi.json", "/redoc"}:
        return True
    public_prefixes = (
        "/api/v1/markets",
        "/api/v1/market-status/",
        "/api/v1/candles/",
        "/api/v1/trends/",
        "/api/v1/signals/",
        "/api/v1/calendar/",
    )
    # The mobile app has no client-side secret. AI explanations are public read-only
    # but separately rate-limited below; Groq credentials remain server-side.
    return path.startswith(public_prefixes)


@app.middleware("http")
async def require_api_token(request: Request, call_next):
    # Core read-only analysis works without setup in the mobile app.
    # Private MT5 account data and optional/expensive endpoints still require a Bearer token.
    if request.url.path == "/health" or request.method == "OPTIONS":
        return await call_next(request)
    # The explanation endpoint must work in the installed app without shipping a
    # private API token. Apply a small per-IP throttle before allowing this paid AI call.
    if request.method == "GET" and request.url.path.endswith("/explanation"):
        import time
        now = time.monotonic()
        client = getattr(request, "client", None)
        client_host = getattr(client, "host", "unknown") if client else "unknown"
        recent = [stamp for stamp in _AI_EXPLANATION_REQUESTS.get(client_host, []) if now - stamp < 60]
        if len(recent) >= 10:
            return JSONResponse(status_code=429, content={"detail": "AI explanation rate limit exceeded; retry in one minute."})
        recent.append(now)
        _AI_EXPLANATION_REQUESTS[client_host] = recent
    if _is_public_analysis_request(request):
        return await call_next(request)
    if settings.environment == "production" and not settings.api_token:
        return JSONResponse(status_code=503, content={"detail": "Private API authentication is not configured"})
    if settings.api_token:
        supplied = request.headers.get("authorization", "")
        expected = f"Bearer {settings.api_token}"
        if not hmac.compare_digest(supplied.encode("utf-8"), expected.encode("utf-8")):
            return JSONResponse(status_code=401, content={"detail": "Authentication required"})
    return await call_next(request)


@app.get("/health")
def health():
    return {
        "status": "ok", "app": settings.app_name, "version": settings.version,
        "execution_mode": "SIGNALS_ONLY", "market_data_mode": data_mode().upper(),
        "auth_required": False,
        "private_auth_required": bool(settings.api_token) or settings.environment == "production",
        "providers": {
            "crypto": "BINANCE_PUBLIC" if data_mode() == "live" else "UNAVAILABLE_IN_AMARKETS_MT5" if data_mode() == "amarkets_mt5" else "SYNTHETIC_DEMO",
            "forex": "TWELVE_DATA" if data_mode() == "live" else "UNAVAILABLE_IN_AMARKETS_MT5" if data_mode() == "amarkets_mt5" else "SYNTHETIC_DEMO",
            "commodities_indices": "AMARKETS_MT5" if data_mode() == "amarkets_mt5" else "YAHOO_FINANCE_FUTURES_PROXY" if data_mode() == "live" else "SYNTHETIC_DEMO",
        },
    }


@app.get("/api/v1/markets")
def markets(refresh: bool = False):
    """Read-only instrument catalogue for market analysis and signals."""
    try:
        return get_market_catalog(force_refresh=refresh)
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/calendar/events")
def economic_calendar(
    date_from: str | None = Query(None, alias="from"),
    date_to: str | None = Query(None, alias="to"),
    countries: str | None = None,
    importance: str | None = None,
):
    """Read-only economic events from the free Biquote calendar, with short cache."""
    try:
        return get_economic_calendar(
            date_from=date_from, date_to=date_to,
            countries=countries, importance=importance,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception as exc:
        raise HTTPException(status_code=503, detail=f"Economic calendar unavailable: {exc}")


@app.get("/api/v1/calendar/countries")
def economic_calendar_countries():
    """Return the provider's real economic-calendar country/currency catalogue."""
    try:
        return get_calendar_countries()
    except Exception as exc:
        raise HTTPException(status_code=503, detail=f"Economic calendar countries unavailable: {exc}")


@app.get("/api/v1/news/forex")
def forex_news(limit: int = Query(30, ge=1, le=100), refresh: bool = False, topic: str = "all"):
    """Attributed Forex macro/news headlines from configured RSS feeds."""
    try:
        return get_forex_news(limit=limit, force_refresh=refresh, topic=topic)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/market-status/{symbol}")
def market_status(symbol: str, timeframe: str = "1h"):
    """Return the exact feed identity and latest candle timestamp for the selected instrument."""
    symbol = symbol.upper()
    try:
        history = get_candles(symbol, timeframe, 50)
        provider = provider_for(symbol)
        demo = data_mode() == "demo"
        mt5_mode = data_mode() == "amarkets_mt5"
        proxy = not demo and not mt5_mode and provider == "YAHOO_FINANCE_FUTURES_PROXY"
        provider_labels = {
            "SYNTHETIC_DEMO": "داده ساختگی آزمایشی",
            "BINANCE_PUBLIC": "Binance Spot",
            "TWELVE_DATA": "Twelve Data",
            "YAHOO_FINANCE_FUTURES_PROXY": "Yahoo Finance • قرارداد آتی",
            "BIQUOTE_CFD": "Biquote • قیمت شاخصی CFD",
            "AMARKETS_MT5": "AMarkets • MetaTrader 5",
        }
        if demo:
            note = "این قیمت ساختگی است و نباید مبنای معامله واقعی قرار بگیرد."
        elif mt5_mode:
            note = "قیمت و کندل از حساب AMarkets در MetaTrader 5 دریافت می‌شود؛ وضعیت تازگی به آخرین کندل بسته‌شده وابسته است."
        elif proxy:
            note = "قیمت قرارداد آتیِ جانشین است؛ با قیمت نقدی یا CFD بروکر الزاماً یکسان نیست."
        else:
            note = "قیمت ارائه‌شده متعلق به منبع داده معرفی‌شده است؛ ممکن است با نرخ بروکر تفاوت داشته باشد."
        latest = history[-1]
        mt5_quote = None
        if mt5_mode:
            try:
                mt5_quote = mt5_feed.get_status(symbol)
            except mt5_feed.MT5FeedUnavailable:
                mt5_quote = None
        quote_state = get_biquote_market_state(symbol) if provider == "BIQUOTE_CFD" else None
        age = (
            assess_data_age(
                latest, timeframe, market_for(symbol), provider_id=provider,
                market_state=quote_state["market_state"],
            )
            if quote_state else assess_data_age(latest, timeframe, market_for(symbol))
        )
        provider_policy = provider_policy_for(symbol)
        note = f"{note} {provider_policy['policy_note']}"
        if mt5_mode and not mt5_quote:
            note += " هشدار: قیمت لحظه‌ای تأیید نشده است؛ اتصال یا تیک تازه MT5 در دسترس نیست."
        if mt5_quote:
            if not mt5_quote["tick_fresh"]:
                note += " هشدار: زمان آخرین تیک قدیمی یا با ساعت سرور ناسازگار است؛ قیمت لحظه‌ای تأیید نشده است."
            if mt5_quote["clock_warning"]:
                note += " هشدار: ساعت رایانه پل MT5 با ساعت بک‌اند بیش از ۳۰ ثانیه اختلاف دارد."
            if mt5_quote["identity_changed"]:
                note += " هویت سرور/حساب MT5 تغییر کرده؛ تاریخچه قبلی برای این اتصال استفاده نمی‌شود."
        if demo:
            freshness_status = "demo"
            freshness_note = "داده آزمایشی است؛ وضعیت تازگی آن نشان‌دهنده قیمت زنده نیست."
        elif quote_state and quote_state["market_state"] == "closed":
            freshness_status = "closed"
            freshness_note = "منبع داده بسته‌بودن بازار را گزارش کرده است؛ سیگنال ورود صادر نمی‌شود."
        elif quote_state and (quote_state["quote_stale"] or quote_state["quote_age_seconds"] > 300):
            freshness_status = "old"
            freshness_note = "بازار باز است اما آخرین مظنه منبع داده قدیمی است؛ سیگنال ورود مسدود شد."
        elif age["freshness_status"] == "old":
            freshness_status = "old"
            freshness_note = "سن آخرین کندل از آستانه بررسی بیشتر است؛ ممکن است بازار بسته باشد یا منبع داده تأخیر داشته باشد."
        else:
            freshness_status = "recent"
            freshness_note = "سن کندل در محدوده آستانه بررسی است؛ این وضعیت تضمین‌کننده قیمت لحظه‌ای نیست."
        return {
            "symbol": symbol,
            "timeframe": timeframe,
            "mode": data_mode().upper(),
            "provider": provider,
            "provider_policy": provider_policy,
            "source_label": provider_labels.get(provider, provider),
            "is_demo": demo,
            "is_proxy": proxy,
            "is_mt5": mt5_mode,
            "last_price": latest.close,
            "last_candle_at": latest.timestamp,
            "market_state": quote_state["market_state"] if quote_state else ("unknown" if provider == "BIQUOTE_CFD" else "not_applicable"),
            "quote_age_seconds": quote_state["quote_age_seconds"] if quote_state else None,
            "quote_stale": quote_state["quote_stale"] if quote_state else None,
            "last_bid": mt5_quote["bid"] if mt5_quote else None,
            "last_ask": mt5_quote["ask"] if mt5_quote else None,
            "last_tick_at": mt5_quote["tick_at"] if mt5_quote else None,
            "last_tick_age_seconds": mt5_quote["tick_age_seconds"] if mt5_quote else None,
            "broker_symbol": mt5_quote["broker_symbol"] if mt5_quote else None,
            "mt5_server": mt5_quote["server"] if mt5_quote else None,
            "mt5_identity_changed": mt5_quote["identity_changed"] if mt5_quote else False,
            "mt5_clock_skew_seconds": mt5_quote["clock_skew_seconds"] if mt5_quote else None,
            "mt5_clock_warning": mt5_quote["clock_warning"] if mt5_quote else False,
            "mt5_tick_fresh": mt5_quote["tick_fresh"] if mt5_quote else False,
            "data_age_seconds": age["data_age_seconds"],
            "freshness_threshold_seconds": age["freshness_threshold_seconds"],
            "freshness_status": freshness_status,
            "freshness_note": freshness_note,
            "data_note": note,
        }
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.post("/api/v1/mt5/ingest")
def ingest_mt5_snapshot(payload: dict):
    """Accept authenticated read-only MT5 account/market snapshots without changing the active cloud market provider."""
    try:
        return mt5_feed.ingest(payload)
    except (ValueError, TypeError) as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.get("/api/v1/mt5/account")
def mt5_account():
    """Return a protected, read-only snapshot of account equity and recent deal history."""
    try:
        return mt5_feed.get_account()
    except mt5_feed.MT5FeedUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/mt5/status/{symbol}")
def mt5_status(symbol: str):
    if data_mode() != "amarkets_mt5":
        raise HTTPException(status_code=409, detail="AMarkets MT5 mode is not active.")
    try:
        return mt5_feed.get_status(symbol.upper())
    except mt5_feed.MT5FeedUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/reference-price/{symbol}")
def reference_price(symbol: str):
    """Return a delayed spot reference quote, separate from signal-engine candles."""
    if symbol.upper() != "XAUUSD":
        raise HTTPException(status_code=404, detail="No independent reference quote is configured for this symbol.")
    try:
        return get_gold_spot_reference()
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/candles/{symbol}")
def candles(symbol: str, timeframe: str = "1h", limit: int = Query(200, ge=50, le=5000)):
    try:
        return get_candles(symbol.upper(), timeframe, limit)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))




_TREND_FRAMES = [
    ("15m", "M15"),
    ("30m", "M30"),
    ("1h", "H1"),
    ("4h", "H4"),
    ("1d", "D1"),
]
_MTF_ORDER = ("15m", "30m", "1h", "4h", "1d")


def _trend_freshness(candle: Candle, timeframe: str, market: str, symbol: str) -> dict:
    if timeframe != "30m":
        provider = provider_for(symbol)
        quote = get_biquote_market_state(symbol) if provider == "BIQUOTE_CFD" else None
        if quote:
            return assess_data_age(
                candle, timeframe, market, provider_id=provider,
                market_state=quote["market_state"],
            )
        return assess_data_age(candle, timeframe, market)
    completed_at = candle.timestamp.astimezone(timezone.utc) + timedelta(minutes=30)
    age = max(0, int((datetime.now(timezone.utc) - completed_at).total_seconds()))
    threshold = 2 * 3600 if market != "crypto" else 45 * 60
    if provider_for(symbol) == "BIQUOTE_CFD":
        quote = get_biquote_market_state(symbol)
        if quote["market_state"] == "open":
            threshold = 40 * 60
            if quote["quote_stale"] or quote["quote_age_seconds"] > 300:
                threshold = 0
    return {
        "data_age_seconds": age,
        "freshness_threshold_seconds": threshold,
        "freshness_status": "recent" if age <= threshold else "old",
    }


def _aggregate_30m_from_15m(candles: list[Candle]) -> list[Candle]:
    """Build complete UTC-aligned 30m bars from two consecutive closed 15m bars."""
    buckets: dict[int, list[Candle]] = {}
    for candle in candles:
        stamp = int(candle.timestamp.astimezone(timezone.utc).timestamp())
        bucket = stamp - (stamp % 1800)
        buckets.setdefault(bucket, []).append(candle)
    output = []
    now = datetime.now(timezone.utc).timestamp()
    for start, rows in sorted(buckets.items()):
        rows = sorted(rows, key=lambda item: item.timestamp)
        expected = [start, start + 900]
        actual = [int(item.timestamp.astimezone(timezone.utc).timestamp()) for item in rows]
        if actual != expected or start + 1800 > now:
            continue
        output.append(Candle(
            timestamp=datetime.fromtimestamp(start, tz=timezone.utc),
            open=rows[0].open,
            high=max(item.high for item in rows),
            low=min(item.low for item in rows),
            close=rows[-1].close,
            volume=sum(item.volume for item in rows),
        ))
    return output


def _trend_result(symbol: str, timeframe: str, label: str) -> dict:
    try:
        if timeframe == "30m":
            candles = _aggregate_30m_from_15m(get_candles(symbol, "15m", 150))
        else:
            candles = get_candles(symbol, timeframe, 150)
        if len(candles) < 60:
            raise MarketDataUnavailable(f"برای محاسبه روند حداقل ۶۰ کندل بسته لازم است؛ موجود: {len(candles)}")
        closes = [item.close for item in candles]
        highs = [item.high for item in candles]
        lows = [item.low for item in candles]
        ema20 = ema(closes, 20)
        ema50 = ema(closes, 50)
        ema20_previous = ema(closes[:-5], 20)
        adx_value, plus_di, minus_di = adx(highs, lows, closes, 14)
        slope_up = ema20 > ema20_previous
        slope_down = ema20 < ema20_previous
        bullish = closes[-1] > ema20 and ema20 > ema50 and slope_up
        bearish = closes[-1] < ema20 and ema20 < ema50 and slope_down
        if adx_value < 18:
            direction, regime = "ranging", "رنج"
        elif bullish:
            direction, regime = "bullish", "صعودی"
        elif bearish:
            direction, regime = "bearish", "نزولی"
        else:
            direction, regime = "mixed", "ترکیبی / نامشخص"
        freshness = _trend_freshness(candles[-1], timeframe, market_for(symbol), symbol)
        return {
            "timeframe": timeframe, "label": label,
            "direction": direction, "direction_fa": regime,
            "regime": "ranging" if direction == "ranging" else "trending" if direction in {"bullish", "bearish"} else "mixed",
            "adx": round(adx_value, 2),
            "ema20": round(ema20, 6), "ema50": round(ema50, 6),
            "plus_di": round(plus_di, 2), "minus_di": round(minus_di, 2),
            "close": closes[-1],
            "latest_candle": candles[-1].timestamp.isoformat(),
            "data_age_seconds": freshness["data_age_seconds"],
            "freshness_threshold_seconds": freshness["freshness_threshold_seconds"],
            "freshness_status": freshness["freshness_status"],
            "candles_used": len(candles), "status": "available",
        }
    except (ValueError, MarketDataUnavailable) as exc:
        return {
            "timeframe": timeframe, "label": label,
            "direction": "unavailable", "direction_fa": "داده در دسترس نیست",
            "status": "unavailable", "error": str(exc),
        }


@app.get("/api/v1/trends/{symbol}")
def multi_timeframe_trends(symbol: str):
    """Read-only trend dashboard calculated from completed provider candles."""
    normalized = symbol.upper()
    try:
        market_for(normalized)
        provider = provider_for(normalized)
        items = [_trend_result(normalized, frame, label) for frame, label in _TREND_FRAMES]
        available = sum(1 for item in items if item.get("status") == "available")
        if available == 0:
            raise MarketDataUnavailable("هیچ تایم‌فریمی دادهٔ کافی و کامل برای تشخیص روند ندارد.")
        return {
            "symbol": normalized, "provider": provider,
            "data_mode": data_mode(), "items": items,
            "available_timeframes": available,
            "total_timeframes": len(items),
            "method": "EMA20/EMA50 alignment + EMA20 slope + ADX(14); completed candles only",
            "timeframe_order": list(_MTF_ORDER),
        }
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/signals/{symbol}")
def signal(symbol: str, timeframe: str = "1h"):
    """Return an explainable signal, refusing entries on demo or stale market data."""
    try:
        normalized_symbol = symbol.upper()
        # EMA200 plus 40-bar structure and the next-bar retest require a full
        # closed-candle history on every supported symbol/timeframe.
        data = get_candles(normalized_symbol, timeframe, 300)
        result = analyze(normalized_symbol, timeframe, data)
        demo = data_mode() == "demo"
        provider = provider_for(normalized_symbol)
        quote_state = get_biquote_market_state(normalized_symbol) if provider == "BIQUOTE_CFD" else None
        age = (
            assess_data_age(
                data[-1], timeframe, market_for(normalized_symbol), provider_id=provider,
                market_state=quote_state["market_state"],
            )
            if quote_state else assess_data_age(data[-1], timeframe, market_for(normalized_symbol))
        )

        # Evaluate the fixed five-frame stack. Missing or stale higher frames are
        # disclosed, but a single unavailable feed must not erase a valid base setup.
        mtf_items = [_trend_result(normalized_symbol, frame, label) for frame, label in _TREND_FRAMES]
        selected_index = _MTF_ORDER.index(timeframe) if timeframe in _MTF_ORDER else -1
        higher_items = [
            item for item in mtf_items
            if selected_index >= 0 and _MTF_ORDER.index(item["timeframe"]) > selected_index
        ]
        fresh_higher = [
            item for item in higher_items
            if item.get("status") == "available" and item.get("freshness_status") == "recent"
        ]
        base_direction = "bullish" if result.action == "buy" else "bearish" if result.action == "sell" else None
        aligned_count = sum(1 for item in fresh_higher if item.get("direction") == base_direction)
        opposing_direction = "bearish" if base_direction == "bullish" else "bullish"
        opposing_count = sum(1 for item in fresh_higher if item.get("direction") == opposing_direction)
        nearest_higher = higher_items[0] if higher_items else None
        if nearest_higher is not None:
            result.higher_timeframe = nearest_higher["timeframe"]
            direction = nearest_higher.get("direction")
            result.higher_timeframe_action = "buy" if direction == "bullish" else "sell" if direction == "bearish" else "hold"
            result.higher_timeframe_trend = direction if direction in {"bullish", "bearish"} else "mixed"
            result.higher_timeframe_adx = nearest_higher.get("adx")
        if base_direction and opposing_count >= 2 and opposing_count > aligned_count:
            result.timeframe_alignment = "conflict"
            result.action = "hold"
            result.stop_loss = None
            result.take_profit_1 = None
            result.take_profit_2 = None
            result.take_profit_3 = None
            result.risk_reward = None
            result.reasons.append(
                f"تعارض معتبر چندتایم‌فریمی: {opposing_count} تایم‌فریم بالاتر خلاف جهت سیگنال هستند؛ ورود مسدود شد."
            )
        elif base_direction and aligned_count >= 2 and opposing_count == 0:
            result.timeframe_alignment = "aligned"
            result.reasons.append(
                f"همگرایی چندتایم‌فریمی: {aligned_count} تایم‌فریم بالاتر جهت سیگنال را تأیید می‌کنند."
            )
        elif higher_items:
            result.timeframe_alignment = "neutral"
            result.reasons.append(
                f"همگرایی چندتایم‌فریمی کامل نیست؛ {len(fresh_higher)} از {len(higher_items)} تایم‌فریم بالاتر داده تازه دارند. "
                "تا وقتی حداقل دو تایم‌فریم بالاتر مخالفت نکنند، ستاپ پایه حفظ می‌شود."
            )
        else:
            result.timeframe_alignment = "not_applicable"

        result.multi_timeframe = mtf_items
        quote_open_and_fresh = (
            quote_state is None or (
                quote_state["market_state"] == "open"
                and not quote_state["quote_stale"]
                and quote_state["quote_age_seconds"] <= 300
            )
        )
        market_closed = quote_state is not None and quote_state["market_state"] == "closed"
        fresh = age["freshness_status"] == "recent" and quote_open_and_fresh and not market_closed
        # Eligibility means an actionable BUY/SELL entry, not merely fresh
        # market data. HOLD must never be marked as ready for entry.
        eligible = (
            not demo and fresh and
            result.action in {"buy", "sell"} and
            result.timeframe_alignment != "conflict"
        )

        result.demo_data = demo
        result.signal_eligible = eligible
        result.freshness_status = "demo" if demo else age["freshness_status"]
        result.data_age_seconds = age["data_age_seconds"]
        result.freshness_threshold_seconds = age["freshness_threshold_seconds"]
        result.market_state = quote_state["market_state"] if quote_state else "not_applicable"
        result.quote_age_seconds = quote_state["quote_age_seconds"] if quote_state else None
        result.quote_stale = quote_state["quote_stale"] if quote_state else None

        if demo:
            result.action = "hold"
            result.directional_action = None
            result.probability_up_pct = 50
            result.probability_down_pct = 50
            result.timeframe_alignment = "unavailable" if higher_items else "not_applicable"
            result.reasons.append(
                "ورودی از داده ساختگی آزمایشی است؛ این خروجی فقط برای آزمایش رابط است و سیگنال قابل استفاده نیست."
            )
        elif not fresh:
            result.action = "hold"
            result.directional_action = None
            result.probability_up_pct = 50
            result.probability_down_pct = 50
            if market_closed:
                result.freshness_status = "closed"
                result.reasons.append("منبع داده بسته‌بودن بازار را تأیید کرده است؛ تا بازگشایی بازار سیگنال ورود صادر نمی‌شود.")
            elif quote_state and (quote_state["quote_stale"] or quote_state["quote_age_seconds"] > 300):
                result.freshness_status = "old"
                result.reasons.append("بازار باز گزارش شده اما مظنه بیش از ۵ دقیقه قدیمی یا stale است؛ سیگنال ورود مسدود شد.")
            else:
                result.reasons.append(
                    "آخرین کندل از آستانه تازگی این بازار/بازه زمانی قدیمی‌تر است؛ تا دریافت داده تازه سیگنال صادر نمی‌شود."
                )

        if not eligible:
            result.stop_loss = None
            result.take_profit_1 = None
            result.take_profit_2 = None
            result.take_profit_3 = None
            result.risk_reward = None

        # The percentage fields remain rule-confluence estimates even when the
        # action is HOLD; disclose their uncalibrated meaning for every fresh
        # live result, not only for actionable entries.
        if not demo and fresh:
            result.reasons.append(
                "درصدهای BUY/SELL فقط میزان همگرایی قواعد همین استراتژی‌اند؛ احتمال برد یا سودِ کالیبره‌نشده محسوب نمی‌شوند."
            )
        return result
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/signals/{symbol}/explanation")
async def signal_explanation(symbol: str, timeframe: str = "1h", language: str = Query("fa", pattern="^(fa|en)$")):
    """Add an optional Groq explanation to a deterministic signal; never alter its values."""
    result = signal(symbol, timeframe)
    signal_data = result.model_dump(mode="json")
    ai = await explain_signal(signal_data, language=language)
    return {"signal": signal_data, "ai_explanation": ai}


@app.get("/api/v1/backtest/{symbol}")
def backtest(
    symbol: str,
    timeframe: str = "1h",
    limit: int = Query(500, ge=220, le=5000),
    spread_bps: float = Query(2.0, ge=0, le=100),
    slippage_bps: float = Query(1.0, ge=0, le=100),
    commission_bps: float = Query(1.0, ge=0, le=100),
    risk_pct: float = Query(0.5, ge=0.1, le=1.0),
):
    try:
        if data_mode() == "demo":
            raise HTTPException(
                status_code=503,
                detail="Backtesting is disabled for synthetic demo candles. Connect a real market-data provider before evaluating strategy performance.",
            )
        normalized_symbol = symbol.upper()
        history = get_candles(normalized_symbol, timeframe, limit)
        higher_timeframe = higher_timeframe_for(timeframe)
        higher_history = None
        if higher_timeframe is not None:
            higher_history = get_candles(normalized_symbol, higher_timeframe, 500)
            if len(higher_history) < 200:
                raise MarketDataUnavailable(
                    f"At least 200 closed {higher_timeframe} candles are required for a safe multi-timeframe backtest."
                )
        report = run_backtest(
            normalized_symbol, timeframe, history,
            spread_bps=spread_bps, slippage_bps=slippage_bps,
            commission_bps=commission_bps, risk_pct=risk_pct,
            higher_timeframe=higher_timeframe,
            higher_timeframe_candles=higher_history,
        )
        report["data_mode"] = data_mode().upper()
        report["provider"] = provider_for(normalized_symbol)
        report["higher_timeframe_provider"] = (
            provider_for(normalized_symbol) if higher_timeframe is not None else None
        )
        report["demo_data"] = False
        return report
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))



@app.get("/api/v1/strategy-research/{symbol}")
def strategy_research(
    symbol: str,
    timeframe: str = "1h",
    limit: int | None = Query(None, ge=500, le=5000),
    spread_bps: float = Query(2.0, ge=0, le=100),
    slippage_bps: float = Query(1.0, ge=0, le=100),
    commission_bps: float = Query(1.0, ge=0, le=100),
    risk_pct: float = Query(0.5, ge=0.1, le=1.0),
    train_fraction: float = Query(0.6, ge=0.5, le=0.8),
):
    """Research-only comparison; does not alter production signal generation."""
    try:
        if data_mode() == "demo":
            raise HTTPException(
                status_code=503,
                detail="Strategy research is disabled for synthetic demo candles.",
            )
        normalized_symbol = symbol.upper()
        provider = provider_for(normalized_symbol)
        effective_limit = limit if limit is not None else (
            500 if provider == "YAHOO_FINANCE_FUTURES_PROXY" else 5000
        )
        history = get_candles(normalized_symbol, timeframe, effective_limit)
        report = compare_strategies(
            normalized_symbol, timeframe, history,
            spread_bps=spread_bps, slippage_bps=slippage_bps,
            commission_bps=commission_bps, risk_pct=risk_pct,
            train_fraction=train_fraction,
        )
        report["data_mode"] = data_mode().upper()
        report["provider"] = provider
        report["demo_data"] = False
        return report
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))


@app.get("/api/v1/calibration/{symbol}")
def directional_calibration(
    symbol: str,
    timeframe: str = "1h",
    limit: int = Query(500, ge=220, le=500),
    horizon_bars: int = Query(1, ge=1, le=20),
):
    """Research-only walk-forward evaluation; never changes live signal estimates."""
    try:
        symbol = symbol.upper()
        history = get_candles(symbol, timeframe, limit)
        report = evaluate_directional_estimates(
            symbol, timeframe, history, horizon_bars=horizon_bars
        )
        demo = data_mode() == "demo"
        report["data_mode"] = data_mode().upper()
        report["provider"] = provider_for(symbol)
        report["demo_data"] = demo
        if demo:
            report["sample_status"] = "demo_data_not_valid_for_calibration"
            report["probability_validation_status"] = "demo_data_not_valid"
        elif report["sample_count"] < 200:
            report["probability_validation_status"] = "insufficient_sample"
        elif report["brier_skill_vs_50_50"] is None or report["brier_skill_vs_50_50"] <= 0:
            report["probability_validation_status"] = "not_better_than_50_50"
        else:
            report["probability_validation_status"] = "single_window_positive_not_validated"
        # A single favorable walk-forward window is not enough to call estimates
        # calibrated. Keep this false until independent, multi-period and
        # multi-regime out-of-sample validation has actually been implemented.
        report["calibration_eligible"] = False
        report["multi_period_validation_required"] = True
        return report
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except MarketDataUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc))
