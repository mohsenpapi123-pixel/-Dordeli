import pytest

from app.risk import size_position, quote_to_usd_rate
from app.market_data import get_candles, get_demo_candles, MarketDataUnavailable
from app.hybrid_engine import analyze
from app.models import PaperOrderRequest
from app.paper import PaperBroker
from app.config import settings
from app.bot import PaperBot


def test_risk_rejects_too_large_risk():
    result = size_position(10000, 100, 95, risk_pct=2.0, max_risk_pct=1.0)
    assert not result.approved


def test_risk_calculates_quantity():
    result = size_position(10000, 100, 95, risk_pct=0.5)
    assert result.approved
    assert result.risk_amount == 50
    assert result.quantity == 10


def test_risk_rejects_non_finite_inputs():
    from math import nan, inf

    assert not size_position(nan, 100, 95).approved
    assert not size_position(10000, inf, 95).approved
    assert not size_position(10000, 100, 95, risk_pct=nan).approved
    assert not size_position(10000, 100, 95, quote_to_usd=inf).approved


def test_paper_broker_enforces_aggregate_open_risk_limit(monkeypatch):
    from app import paper as paper_module
    from app.models import Candle
    from datetime import datetime, timezone

    broker = PaperBroker()
    prices = {"BTCUSDT": 100.0, "ETHUSDT": 100.0, "EURUSD": 100.0}

    def candles(symbol, timeframe, limit):
        price = prices[symbol]
        return [Candle(timestamp=datetime.now(timezone.utc), open=price,
            high=price * 1.001, low=price * 0.999, close=price, volume=10.0)]

    monkeypatch.setattr(paper_module, "get_candles", candles)
    # Each position risks exactly 1% of the initial $10,000 account.
    for symbol in ("BTCUSDT", "ETHUSDT"):
        broker.place(PaperOrderRequest(
            symbol=symbol, side="buy", quantity=100.0,
            stop_loss=99.0, take_profit=102.0,
        ))
    with pytest.raises(ValueError, match="Total open paper-trade risk limit"):
        broker.place(PaperOrderRequest(
            symbol="EURUSD", side="buy", quantity=100.0,
            stop_loss=99.0, take_profit=102.0,
        ))
    assert len([o for o in broker.list_orders() if o["status"] == "open"]) == 2


def test_demo_signal_is_bounded_and_labeled():
    candles = get_candles("BTCUSDT", "1h", 250)
    signal = analyze("BTCUSDT", "1h", candles)
    assert 0 <= signal.score <= 100
    assert signal.action in {"buy", "sell", "hold"}
    assert signal.demo_data is True


@pytest.mark.parametrize("timeframe", ["1m", "5m", "15m", "1h", "4h", "1d"])
def test_signal_engine_uses_consistent_100_candle_minimum(timeframe):
    with pytest.raises(ValueError, match="At least 100 closed candles"):
        analyze("BTCUSDT", timeframe, get_demo_candles("BTCUSDT", timeframe, 99))

    result = analyze("BTCUSDT", timeframe, get_demo_candles("BTCUSDT", timeframe, 100))
    assert result.timeframe == timeframe


@pytest.mark.parametrize("timeframe", ["15m", "1h", "4h"])
def test_short_biquote_history_windows_are_analyzable(timeframe):
    candles = get_demo_candles("XAUUSD", timeframe, 168)
    result = analyze("XAUUSD", timeframe, candles)
    assert result.timeframe == timeframe
    assert any("EMA100" in reason for reason in result.reasons) and any("EMA50" in reason for reason in result.reasons)


def test_signal_engine_rejects_malformed_candle_data():
    from app.hybrid_engine import analyze
    from app.models import Candle
    from datetime import timedelta

    candles = get_demo_candles("BTCUSDT", "1h", 200)
    broken = list(candles)
    last = broken[-1]
    broken[-1] = Candle(timestamp=last.timestamp, open=last.open, high=last.low - 1,
        low=last.low, close=last.close, volume=last.volume)
    with pytest.raises(ValueError, match="OHLC values are inconsistent"):
        analyze("BTCUSDT", "1h", broken)

    unordered = list(candles)
    unordered[-1] = Candle(timestamp=unordered[-2].timestamp, open=last.open,
        high=last.high, low=last.low, close=last.close, volume=last.volume)
    with pytest.raises(ValueError, match="timestamps must be strictly increasing"):
        analyze("BTCUSDT", "1h", unordered)


def test_demo_candles_are_explicitly_available():
    candles = get_demo_candles("EURUSD", "15m", 50)
    assert len(candles) == 50
    assert candles[-1].close > 0


def test_live_mode_does_not_fall_back_to_synthetic(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "live")
    from app import market_data

    def fail(*args, **kwargs):
        raise MarketDataUnavailable("provider offline")

    monkeypatch.setattr(market_data, "_binance_candles", fail)
    with pytest.raises(MarketDataUnavailable, match="provider offline"):
        market_data.get_candles("BTCUSDT", "1h", 50)


def test_paper_broker_honors_requested_quantity_and_risk_cap():
    broker = PaperBroker()
    price = get_candles("BTCUSDT", "1h", 50)[-1].close
    request = PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=0.001,
        stop_loss=price * 0.99, take_profit=price * 1.02,
    )
    order = broker.place(request)
    assert order["quantity"] == request.quantity
    assert order["risk_amount"] <= 100


def test_paper_broker_rejects_duplicate_open_position():
    broker = PaperBroker()
    price = get_candles("BTCUSDT", "1h", 50)[-1].close
    request = PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=0.001,
        stop_loss=price * 0.99, take_profit=price * 1.02,
    )
    broker.place(request)
    with pytest.raises(ValueError, match="already exists"):
        broker.place(request)


def test_paper_broker_rejects_size_above_risk_limit():
    broker = PaperBroker()
    price = get_candles("BTCUSDT", "1h", 50)[-1].close
    request = PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=100,
        stop_loss=price * 0.99, take_profit=price * 1.02,
    )
    with pytest.raises(ValueError, match="exceeds risk limit"):
        broker.place(request)


def test_bot_validates_symbols_and_interval():
    bot = PaperBot()
    with pytest.raises(ValueError, match="unsupported market"):
        bot.start(symbols=["UNKNOWN"])
    with pytest.raises(ValueError, match="unsupported market"):
        bot.start(symbols=[])
    with pytest.raises(ValueError, match="must be unique"):
        bot.start(symbols=["BTCUSDT", "BTCUSDT"])
    from pydantic import ValidationError
    from app.models import BotStartRequest
    with pytest.raises(ValidationError):
        BotStartRequest(symbols=[])
    with pytest.raises(ValueError, match="between 30 and 3600"):
        bot.start(symbols=["BTCUSDT"], interval_seconds=10)
    with pytest.raises(ValueError, match="Unsupported bot timeframe"):
        bot.start(symbols=["BTCUSDT"], timeframe="2m")
    with pytest.raises(ValueError, match="between 55 and 95"):
        bot.start(symbols=["BTCUSDT"], min_score=54)
    with pytest.raises(ValueError, match="between 55 and 95"):
        bot.start(symbols=["BTCUSDT"], min_score=96)


def test_bot_start_request_validates_configuration_boundaries():
    from pydantic import ValidationError
    from app.models import BotStartRequest

    for timeframe in ("1m", "5m", "15m", "1h", "4h", "1d"):
        request = BotStartRequest(
            symbols=["BTCUSDT", "ETHUSDT"],
            timeframe=timeframe,
            interval_seconds=60,
            min_score=65,
        )
        assert request.timeframe == timeframe
        assert request.symbols == ["BTCUSDT", "ETHUSDT"]

    with pytest.raises(ValidationError):
        BotStartRequest(symbols=["BTCUSDT"], timeframe="2m")
    with pytest.raises(ValidationError):
        BotStartRequest(symbols=["BTCUSDT"], min_score=54)
    with pytest.raises(ValidationError):
        BotStartRequest(symbols=["BTCUSDT"], min_score=96)
    with pytest.raises(ValidationError):
        BotStartRequest(symbols=["BTCUSDT"], interval_seconds=29)


def test_usdjpy_position_size_converts_jpy_risk_to_usd():
    # A 1.00 JPY move per USD unit at 150 JPY/USD is about $0.006667.
    conversion = quote_to_usd_rate("USDJPY", 150.0)
    result = size_position(10000, 150.0, 149.0, risk_pct=0.5,
                           max_risk_pct=1.0, quote_to_usd=conversion)
    assert result.approved
    assert result.risk_amount == 50
    assert result.quantity == pytest.approx(7500.0)


def test_usd_quoted_fx_pair_keeps_one_to_one_conversion():
    assert quote_to_usd_rate("EURUSD", 1.08) == 1.0


def test_live_candle_cache_reuses_larger_snapshot(monkeypatch):
    from app import market_data

    monkeypatch.setattr(settings, "market_data_mode", "live")
    market_data.clear_candle_cache()
    calls = []

    def fake_fetch(symbol, timeframe, limit):
        calls.append((symbol, timeframe, limit))
        return get_demo_candles(symbol, timeframe, limit)

    monkeypatch.setattr(market_data, "_binance_candles", fake_fetch)
    large = market_data.get_candles("BTCUSDT", "1h", 250)
    small = market_data.get_candles("BTCUSDT", "1h", 50)

    assert len(large) == 250
    assert len(small) == 50
    assert calls == [("BTCUSDT", "1h", 250)]
    market_data.clear_candle_cache()


def test_live_signal_is_not_marked_as_demo(monkeypatch):
    from app.hybrid_engine import analyze

    monkeypatch.setattr(settings, "market_data_mode", "live")
    candles = get_demo_candles("BTCUSDT", "1h", 250)
    signal = analyze("BTCUSDT", "1h", candles)
    assert signal.demo_data is False


def test_backtest_enters_next_bar_and_reports_costs():
    from datetime import datetime, timedelta, timezone
    from types import SimpleNamespace
    from app.backtest import run_backtest
    from app.models import Candle

    candles = []
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    for i in range(230):
        candles.append(Candle(timestamp=start + timedelta(hours=i), open=100.0,
            high=102.0 if i == 201 else 100.5,
            low=99.5, close=100.0, volume=100.0))

    def one_signal(symbol, timeframe, history):
        if len(history) == 200:
            return SimpleNamespace(action="buy", entry=100.0, stop_loss=99.0, score=70)
        return SimpleNamespace(action="hold", entry=100.0, stop_loss=None, score=0)

    result = run_backtest("BTCUSDT", "1h", candles, spread_bps=0,
        slippage_bps=0, commission_bps=0, signal_fn=one_signal)
    assert result["total_trades"] == 1
    assert result["trades"][0]["entry_time"] == candles[200].timestamp.isoformat()
    assert result["trades"][0]["exit_reason"] == "target"
    assert result["net_pnl"] > 0
    assert len(result["equity_curve"]) == 2
    assert result["equity_curve"][-1]["equity"] == result["ending_equity"]
    assert result["trades"][0]["risk_amount"] > 0
    assert result["trades"][0]["r_multiple"] > 0




def test_backtest_drawdown_uses_stop_fill_when_stop_hit_intrabar():
    from datetime import datetime, timedelta, timezone
    from types import SimpleNamespace
    from app.backtest import run_backtest
    from app.models import Candle

    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    candles = []
    for i in range(225):
        low, high = (90.0, 102.0) if i == 200 else (99.5, 100.5)
        candles.append(Candle(timestamp=start + timedelta(hours=i), open=100.0,
            high=high, low=low, close=100.0, volume=100.0))

    def one_signal(symbol, timeframe, history):
        if len(history) == 200:
            return SimpleNamespace(action="buy", entry=100.0,
                stop_loss=99.0, score=75)
        return SimpleNamespace(action="hold", entry=100.0,
            stop_loss=None, score=0)

    result = run_backtest("BTCUSDT", "1h", candles, spread_bps=0,
        slippage_bps=0, commission_bps=0, signal_fn=one_signal)

    # With stop-first OHLC execution, the deeper low cannot be assumed to
    # occur before the stop fill. Drawdown therefore reflects the stop loss.
    assert result["total_trades"] == 1
    assert result["trades"][0]["exit_reason"] == "stop"
    assert result["max_drawdown_pct"] == pytest.approx(0.5, abs=0.0001)


def test_backtest_rejects_excessive_cost_assumptions():
    from app.backtest import run_backtest
    with pytest.raises(ValueError, match="spread_bps"):
        run_backtest("BTCUSDT", "1h", get_demo_candles("BTCUSDT", "1h", 250),
                     spread_bps=101)


def test_backtest_rejects_invalid_ohlc_and_non_monotonic_time():
    from datetime import datetime, timedelta, timezone
    from app.backtest import run_backtest
    from app.models import Candle

    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    candles = [Candle(timestamp=start + timedelta(hours=i), open=100.0,
        high=101.0, low=99.0, close=100.0, volume=10.0) for i in range(220)]
    invalid_ohlc = list(candles)
    invalid_ohlc[0] = Candle(timestamp=candles[0].timestamp, open=100.0,
        high=98.0, low=99.0, close=100.0, volume=10.0)
    with pytest.raises(ValueError, match="OHLC values are inconsistent"):
        run_backtest("BTCUSDT", "1h", invalid_ohlc)

    unordered = list(candles)
    unordered[1] = Candle(timestamp=candles[0].timestamp, open=100.0,
        high=101.0, low=99.0, close=100.0, volume=10.0)
    with pytest.raises(ValueError, match="timestamps must be strictly increasing"):
        run_backtest("BTCUSDT", "1h", unordered)



def test_paper_broker_uses_order_timeframe_for_entry(monkeypatch):
    from app import paper as paper_module
    from app.models import Candle
    from datetime import datetime, timezone

    broker = PaperBroker()
    calls = []

    def candles(symbol, timeframe, limit):
        calls.append(timeframe)
        price = 100.0 if timeframe == "15m" else 110.0
        return [Candle(timestamp=datetime.now(timezone.utc), open=price,
                       high=price + 1, low=price - 0.5, close=price, volume=10)]

    monkeypatch.setattr(paper_module, "get_candles", candles)
    request = PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=0.001,
        stop_loss=99.0, take_profit=103.0, timeframe="15m",
    )
    order = broker.place(request)
    refreshed = broker.list_orders()
    assert order["entry_price"] == 100.0
    assert order["timeframe"] == "15m"
    assert refreshed[0]["status"] == "open"
    assert calls and set(calls) == {"15m"}


def test_bot_deduplicates_same_qualifying_candle(monkeypatch):
    from datetime import datetime, timezone
    from types import SimpleNamespace
    from app import bot as bot_module

    bot = PaperBot()
    bot._state.update({"symbols": ["BTCUSDT"], "timeframe": "1h", "min_score": 65})
    candle = SimpleNamespace(timestamp=datetime(2026, 12, 19, tzinfo=timezone.utc))
    monkeypatch.setattr(bot_module, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(bot_module, "analyze", lambda *args: SimpleNamespace(
        action="buy", score=80, entry=100.0, stop_loss=99.0,
        take_profit_1=101.0, take_profit_2=102.0,
    ))
    monkeypatch.setattr(bot_module.broker, "account", lambda: {"equity": 10000.0})
    monkeypatch.setattr(bot_module, "size_position", lambda *args, **kwargs:
                        SimpleNamespace(approved=False, reason="test sizing rejection"))
    bot._scan_once()
    bot._scan_once()
    assert bot._state["duplicate_signals_skipped"] == 1
    assert bot._state["last_actions"][0]["reason"] == "Signal already processed for this candle"



def test_get_candles_accepts_provider_verified_dynamic_live_symbol(monkeypatch):
    from datetime import datetime, timedelta, timezone
    from app import market_catalog, market_data
    from app.models import Candle

    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(market_catalog, "get_market_catalog", lambda: {
        "items": [
            {"symbol": "NEWCOINUSDT", "market": "crypto", "analysis_supported": True},
            {"symbol": "EURGBP", "market": "forex", "analysis_supported": True},
        ]
    })
    now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    history = [
        Candle(timestamp=now - timedelta(hours=60 - i), open=100.0,
               high=102.0, low=98.0, close=101.0, volume=10.0)
        for i in range(60)
    ]

    class FakeAdapter:
        def __init__(self, provider_id):
            self.provider_id = provider_id
        def fetch(self, symbol, timeframe, limit):
            assert symbol in {"NEWCOINUSDT", "EURGBP"}
            return history[-limit:]

    monkeypatch.setattr(
        market_data, "adapter_for",
        lambda symbol: FakeAdapter("BINANCE_PUBLIC" if symbol == "NEWCOINUSDT" else "TWELVE_DATA"),
    )
    market_data._CANDLE_CACHE.clear()
    crypto_result = market_data.get_candles("newcoinusdt", "1h", 50)
    forex_result = market_data.get_candles("eurgbp", "1h", 50)
    assert len(crypto_result) == 50
    assert len(forex_result) == 50
    assert crypto_result[-1].close == forex_result[-1].close == 101.0
    market_data._CANDLE_CACHE.clear()


def test_twelve_data_fetches_dynamic_forex_pair_with_provider_symbol_format(monkeypatch):
    from urllib.parse import urlparse, parse_qs
    from app import market_data

    monkeypatch.setattr(settings, "twelve_data_api_key", "test-key")
    captured = {}
    rows = [
        {"datetime": f"2026-12-20 {hour:02d}:00:00", "open": "1.1",
         "high": "1.2", "low": "1.0", "close": "1.15", "volume": "0"}
        for hour in range(24)
    ]
    def fake_get_json(url):
        captured.update(parse_qs(urlparse(url).query))
        return {"values": rows}

    monkeypatch.setattr(market_data, "_get_json", fake_get_json)
    candles = market_data._twelve_data_candles("EURGBP", "1h", 24)
    assert captured["symbol"] == ["EUR/GBP"]
    assert captured["interval"] == ["1h"]
    assert captured["outputsize"] == ["24"]
    assert len(candles) == 24
    assert candles[-1].close == 1.15


def test_twelve_data_rejects_malformed_forex_symbol(monkeypatch):
    from app import market_data
    monkeypatch.setattr(settings, "twelve_data_api_key", "test-key")
    import pytest
    with pytest.raises(market_data.MarketDataUnavailable, match="Unsupported Forex symbol format"):
        market_data._twelve_data_candles("EURUSDXXX", "1h", 250)


def test_live_forex_catalog_lists_all_valid_provider_pairs(monkeypatch):
    from app import market_catalog, market_data
    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(settings, "twelve_data_api_key", "test-key")
    market_catalog.clear_catalog_cache()

    def fake_fetch(url):
        if "exchangeInfo" in url:
            return {"symbols": []}
        if "forex_pairs" in url:
            return {"data": [
                {"symbol": "EUR/USD", "currency_base": "Euro", "currency_quote": "US Dollar", "currency_group": "Major"},
                {"symbol": "GBP/JPY", "currency_base": "Pound Sterling", "currency_quote": "Japanese Yen", "currency_group": "Minor"},
                {"symbol": "BAD/PAIR/ROW"},
            ]}
        raise AssertionError(f"Unexpected URL: {url}")

    monkeypatch.setattr(market_catalog, "_fetch_json", fake_fetch)
    result = market_catalog.get_market_catalog(force_refresh=True)
    by_symbol = {item["symbol"]: item for item in result["items"]}
    assert by_symbol["EURUSD"]["analysis_supported"] is True
    assert by_symbol["GBPJPY"]["analysis_supported"] is True
    assert "BADPAIROW" not in by_symbol
    assert market_data.market_for("GBPJPY") == "forex"
    market_catalog.clear_catalog_cache()


def test_market_for_requires_provider_verified_dynamic_live_symbol(monkeypatch):
    from app import market_catalog, market_data
    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(market_catalog, "get_market_catalog", lambda: {
        "items": [
            {"symbol": "NEWCOINUSDT", "market": "crypto", "analysis_supported": True},
            {"symbol": "FAKEUSDT", "market": "crypto", "analysis_supported": False},
            {"symbol": "EURGBP", "market": "forex", "analysis_supported": True},
        ]
    })
    assert market_data.market_for("newcoinusdt") == "crypto"
    assert market_data.market_for("EURGBP") == "forex"
    import pytest
    with pytest.raises(ValueError, match="Unsupported or unverified"):
        market_data.market_for("FAKEUSDT")
    with pytest.raises(ValueError, match="Unsupported or unverified"):
        market_data.market_for("NOTALISTED")


def test_live_market_catalog_lists_provider_symbols_and_marks_support(monkeypatch):
    from app import market_catalog
    monkeypatch.setattr(settings, "market_data_mode", "live")
    monkeypatch.setattr(settings, "twelve_data_api_key", "")
    market_catalog.clear_catalog_cache()

    def fake_fetch(url):
        if "exchangeInfo" in url:
            return {"symbols": [
                {"symbol": "BTCUSDT", "status": "TRADING", "isSpotTradingAllowed": True,
                 "baseAsset": "BTC", "quoteAsset": "USDT"},
                {"symbol": "NEWCOINUSDT", "status": "TRADING", "isSpotTradingAllowed": True,
                 "baseAsset": "NEWCOIN", "quoteAsset": "USDT"},
                {"symbol": "OLDUSDT", "status": "BREAK", "isSpotTradingAllowed": True},
            ]}
        raise AssertionError("Unexpected provider URL")

    monkeypatch.setattr(market_catalog, "_fetch_json", fake_fetch)
    result = market_catalog.get_market_catalog(force_refresh=True)
    by_symbol = {item["symbol"]: item for item in result["items"]}
    assert "NEWCOINUSDT" in by_symbol
    assert by_symbol["NEWCOINUSDT"]["analysis_supported"] is True
    assert by_symbol["BTCUSDT"]["analysis_supported"] is True
    assert "OLDUSDT" not in by_symbol
    market_catalog.clear_catalog_cache()





def test_forex_news_classifies_and_filters_topics_with_cached_feed(monkeypatch):
    from app import news as news_module
    news_module.clear_news_cache()
    calls = []

    def fake_read(source, url):
        calls.append(url)
        return [
            {"title": "Federal Reserve signals interest rate decision",
             "url": "https://example.test/fed", "source": source,
             "published_at": "2026-12-19T10:00:00+00:00", "summary": "Central bank policy"},
            {"title": "US CPI inflation rises",
             "url": "https://example.test/cpi", "source": source,
             "published_at": "2026-12-19T09:00:00+00:00", "summary": "Consumer prices"},
            {"title": "Euro technical market outlook",
             "url": "https://example.test/technical", "source": source,
             "published_at": "2026-12-19T08:00:00+00:00", "summary": "Market levels"},
        ]

    monkeypatch.setattr(news_module, "_read_feed", fake_read)
    all_news = news_module.get_forex_news(limit=10, force_refresh=True)
    fed_news = news_module.get_forex_news(limit=10, topic="central_banks")
    inflation_news = news_module.get_forex_news(limit=10, topic="inflation")
    assert len(all_news["items"]) == 3
    assert fed_news["items"][0]["topic"] == "central_banks"
    assert inflation_news["items"][0]["topic"] == "inflation"
    assert len(fed_news["items"]) == 1
    assert len(inflation_news["items"]) == 1
    assert len(calls) == len(news_module.FEEDS)
    with pytest.raises(ValueError, match="topic must be one of"):
        news_module.get_forex_news(topic="rumors")
    news_module.clear_news_cache()


def test_forex_news_feed_is_attributed_and_cached(monkeypatch):
    from app import news as news_module
    news_module.clear_news_cache()
    calls = []

    def fake_read(source, url):
        calls.append(url)
        return [{"title": "Central bank update", "url": "https://example.test/story",
                 "source": source, "published_at": "2026-12-19T10:00:00+00:00",
                 "summary": "Policy headline"}]

    monkeypatch.setattr(news_module, "_read_feed", fake_read)
    first = news_module.get_forex_news(limit=10, force_refresh=True)
    second = news_module.get_forex_news(limit=10)
    assert first["items"][0]["source"] in {"Federal Reserve", "European Central Bank", "Bank of England"}
    assert first["items"][0]["url"] == "https://example.test/story"
    assert "public domain" in first["source_policy"].lower()
    assert len(calls) == len(news_module.FEEDS)
    assert second["items"] == first["items"]
    news_module.clear_news_cache()


def test_signal_history_persists_and_filters_records(tmp_path):
    from types import SimpleNamespace
    from app.history import SignalHistory

    history = SignalHistory(tmp_path / "history.sqlite3")
    signal = SimpleNamespace(symbol="BTCUSDT", timeframe="1h", action="buy",
        score=82, entry=100.0, stop_loss=98.0, take_profit_1=104.0, take_profit_2=106.0)
    row_id = history.record(signal, "2026-12-19T10:00:00+00:00",
        "paper_order_created", order_id=7)
    rows = history.list(limit=10)
    assert len(rows) == 1
    assert rows[0]["id"] == row_id
    assert rows[0]["symbol"] == "BTCUSDT"
    assert rows[0]["decision"] == "paper_order_created"
    assert rows[0]["take_profit"] == 106.0
    assert rows[0]["order_id"] == 7
    assert history.list(limit=10, symbol="EURUSD") == []
    reopened = SignalHistory(tmp_path / "history.sqlite3")
    assert len(reopened.list(limit=10)) == 1


def test_signal_history_validates_limit(tmp_path):
    from app.history import SignalHistory
    history = SignalHistory(tmp_path / "history.sqlite3")
    with pytest.raises(ValueError, match="between 1 and 200"):
        history.list(limit=201)

def test_bot_records_non_qualifying_signal_decisions(monkeypatch):
    from datetime import datetime, timezone
    from types import SimpleNamespace
    from app import bot as bot_module

    bot = PaperBot()
    bot._state.update({"symbols": ["BTCUSDT"], "timeframe": "1h", "min_score": 65})
    candle = SimpleNamespace(timestamp=datetime(2026, 12, 19, tzinfo=timezone.utc))
    signal = SimpleNamespace(symbol="BTCUSDT", timeframe="1h", action="hold", score=30,
        entry=100.0, stop_loss=None, take_profit_1=None, take_profit_2=None)
    saved = []
    monkeypatch.setattr(bot_module, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(bot_module, "analyze", lambda *args: signal)
    monkeypatch.setattr(bot_module.history_store, "record",
        lambda *args, **kwargs: saved.append((args, kwargs)))
    bot._scan_once()
    assert len(saved) == 1
    assert saved[0][0][2] == "skipped"
    assert saved[0][0][3] == "No qualifying signal"




def test_signal_history_analytics_reports_decisions_not_profit(tmp_path):
    from types import SimpleNamespace
    from app.history import SignalHistory

    history = SignalHistory(tmp_path / "analytics.sqlite3")
    rows = [
        ("BTCUSDT", "buy", 82, "paper_order_created", None),
        ("BTCUSDT", "buy", 75, "risk_rejected", "Risk cap reached"),
        ("EURUSD", "hold", 40, "skipped", "No qualifying signal"),
        ("BTCUSDT", "sell", 70, "order_rejected", "Position already open"),
    ]
    for symbol, action, score, decision, reason in rows:
        signal = SimpleNamespace(symbol=symbol, timeframe="1h", action=action,
            score=score, entry=100.0, stop_loss=98.0, take_profit_1=104.0, take_profit_2=None)
        history.record(signal, "2026-12-19T10:00:00+00:00", decision, reason)

    report = history.analytics()
    assert report["total_decisions"] == 4
    assert report["average_signal_score"] == 66.75
    assert report["paper_orders_created"] == 1
    assert {row["decision"]: row["count"] for row in report["decisions_by_type"]} == {
        "paper_order_created": 1, "risk_rejected": 1, "skipped": 1, "order_rejected": 1
    }
    assert report["top_rejection_reasons"][0]["count"] == 1
    assert history.analytics("BTCUSDT")["total_decisions"] == 3
    assert "persisted closed paper trades" in report["performance_note"]



def test_paper_trade_ledger_persists_closed_outcome_and_metrics(tmp_path, monkeypatch):
    from datetime import datetime, timezone
    from app import paper as paper_module
    from app.history import SignalHistory
    from app.models import Candle

    store = SignalHistory(tmp_path / "paper-ledger.sqlite3")
    broker = PaperBroker(trade_store=store)
    candles_seen = []

    def candles(symbol, timeframe, limit):
        candles_seen.append(True)
        if len(candles_seen) == 1:
            high, low = 101.0, 99.5
        else:
            high, low = 104.0, 100.0
        return [Candle(timestamp=datetime.now(timezone.utc), open=100.0,
                       high=high, low=low, close=100.0, volume=10.0)]

    monkeypatch.setattr(paper_module, "get_candles", candles)
    request = PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=0.001,
        stop_loss=99.0, take_profit=103.0, timeframe="1h",
    )
    opened = broker.place(request)
    open_rows = store.list_trades(limit=10, status="open")
    assert len(open_rows) == 1
    assert open_rows[0]["order_id"] == opened["id"]
    assert open_rows[0]["entry_price"] == 100.0

    closed = broker.list_orders()[0]
    assert closed["status"] == "closed"
    assert closed["close_reason"] == "take_profit"
    assert closed["exit_price"] == 103.0

    persisted = store.list_trades(limit=10, status="closed")
    assert len(persisted) == 1
    assert persisted[0]["pnl"] == pytest.approx(0.003)
    assert persisted[0]["exit_price"] == 103.0
    assert persisted[0]["closed_at"]
    report = store.closed_trade_analytics()
    assert report["closed_trade_count"] == 1
    assert report["winning_trades"] == 1
    assert report["win_rate_pct"] == 100.0
    assert report["realized_pnl"] == pytest.approx(0.003)
    assert report["average_r_multiple"] == pytest.approx(3.0)

    reopened = SignalHistory(tmp_path / "paper-ledger.sqlite3")
    assert reopened.closed_trade_analytics()["closed_trade_count"] == 1





def test_paper_broker_manual_close_records_realized_result(tmp_path, monkeypatch):
    from datetime import datetime, timezone
    from app import paper as paper_module
    from app.history import SignalHistory
    from app.models import Candle

    store = SignalHistory(tmp_path / "manual-close.sqlite3")
    broker = PaperBroker(trade_store=store)
    prices = {"close": 100.0}

    def candles(*args):
        return [Candle(timestamp=datetime.now(timezone.utc), open=100.0,
                       high=101.0, low=99.5, close=prices["close"], volume=10.0)]

    monkeypatch.setattr(paper_module, "get_candles", candles)
    opened = broker.place(PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=0.001,
        stop_loss=99.0, take_profit=103.0, timeframe="1h",
    ))
    prices["close"] = 102.0
    closed = broker.close_order(opened["id"])

    assert closed["status"] == "closed"
    assert closed["close_reason"] == "manual"
    assert closed["exit_price"] == 102.0
    assert closed["pnl"] == pytest.approx(0.002)
    assert broker.account()["cash"] == pytest.approx(10000.0)
    rows = store.list_trades(limit=10, status="closed")
    assert len(rows) == 1
    assert rows[0]["close_reason"] == "manual"
    assert rows[0]["pnl"] == pytest.approx(0.002)
    with pytest.raises(ValueError, match="already closed"):
        broker.close_order(opened["id"])


def test_paper_broker_manual_close_rejects_unknown_order():
    broker = PaperBroker()
    with pytest.raises(ValueError, match="was not found"):
        broker.close_order(99999)

def test_paper_broker_marks_prior_open_trades_interrupted_after_restart(tmp_path, monkeypatch):
    from datetime import datetime, timezone
    from app import paper as paper_module
    from app.history import SignalHistory
    from app.models import Candle

    store = SignalHistory(tmp_path / "restart-ledger.sqlite3")
    first_broker = PaperBroker(trade_store=store)
    monkeypatch.setattr(paper_module, "get_candles", lambda *args: [
        Candle(timestamp=datetime.now(timezone.utc), open=100.0,
               high=101.0, low=99.5, close=100.0, volume=10.0)
    ])
    first_broker.place(PaperOrderRequest(
        symbol="BTCUSDT", side="buy", quantity=0.001,
        stop_loss=99.0, take_profit=103.0,
    ))
    assert len(store.list_trades(limit=10, status="open")) == 1

    restarted_broker = PaperBroker(trade_store=store)
    assert restarted_broker.list_orders() == []
    interrupted = store.list_trades(limit=10, status="interrupted")
    assert len(interrupted) == 1
    assert interrupted[0]["close_reason"] == "backend_restart"
    assert store.closed_trade_analytics()["closed_trade_count"] == 0


def test_gold_oil_dow_and_nasdaq_symbols_map_to_expected_yahoo_futures():
    from app.market_data import YAHOO_SYMBOLS, SYMBOLS

    expected = {
        "XAUUSD": "GC=F",
        "USOIL": "CL=F",
        "UKOIL": "BZ=F",
        "US30": "YM=F",
        "NAS100": "NQ=F",
    }
    for symbol, yahoo_ticker in expected.items():
        assert YAHOO_SYMBOLS[symbol] == yahoo_ticker
        assert SYMBOLS[symbol][0] in {"commodities", "indices"}


def test_gold_oil_dow_and_nasdaq_all_generate_demo_analysis():
    for symbol, market in (
        ("XAUUSD", "commodities"),
        ("USOIL", "commodities"),
        ("UKOIL", "commodities"),
        ("US30", "indices"),
        ("NAS100", "indices"),
    ):
        candles = get_candles(symbol, "1h", 250)
        signal = analyze(symbol, "1h", candles)
        assert len(candles) == 250
        assert signal.market == market
        assert signal.demo_data is True


def test_gold_and_index_symbols_are_signal_supported_in_demo_mode():
    for symbol, expected_market in (("XAUUSD", "commodities"), ("US30", "indices"), ("NAS100", "indices")):
        candles = get_candles(symbol, "1h", 250)
        signal = analyze(symbol, "1h", candles)
        assert len(candles) == 250
        assert signal.market == expected_market
        assert signal.demo_data is True



def test_macd_confirms_rising_and_falling_series():
    import numpy as np
    from app.indicators import macd

    rising = np.linspace(100.0, 180.0, 260)
    falling = rising[::-1]
    rising_line, rising_signal, rising_hist = macd(rising)
    falling_line, falling_signal, falling_hist = macd(falling)

    assert rising_line > rising_signal
    assert rising_hist > 0
    assert falling_line < falling_signal
    assert falling_hist < 0


def test_adx_reports_directional_strength_for_trending_market():
    import numpy as np
    from app.indicators import adx

    closes = np.linspace(100.0, 160.0, 260)
    highs = closes + 1.0
    lows = closes - 1.0
    adx_value, plus_di, minus_di = adx(highs, lows, closes)

    assert adx_value > 20
    assert plus_di > minus_di


def test_signal_includes_macd_and_adx_explanations():
    signal = analyze("BTCUSDT", "1h", get_demo_candles("BTCUSDT", "1h", 250))
    assert any("BOS" in reason for reason in signal.reasons)
    assert any("ADX" in reason for reason in signal.reasons)
    assert 0 <= signal.score <= 100



def test_directional_probabilities_are_bounded_and_sum_to_100():
    for symbol in ("XAUUSD", "US30", "NAS100", "EURUSD"):
        result = analyze(symbol, "1h", get_demo_candles(symbol, "1h", 250))
        assert 0 <= result.probability_up_pct <= 100
        assert 0 <= result.probability_down_pct <= 100
        assert result.probability_up_pct + result.probability_down_pct == 100
        assert result.probability_basis == "orbit_rule_confluence_uncalibrated"


def test_directional_probability_defaults_are_neutral():
    from app.models import Signal
    from datetime import datetime, timezone

    result = Signal(
        symbol="EURUSD", market="forex", timeframe="1h", action="hold",
        score=0, entry=1.0, reasons=[], created_at=datetime.now(timezone.utc)
    )
    assert result.probability_up_pct == 50
    assert result.probability_down_pct == 50



def test_directional_evaluation_is_walk_forward_and_non_overlapping():
    from types import SimpleNamespace
    from app.calibration import evaluate_directional_estimates

    candles = get_demo_candles("BTCUSDT", "1h", 220)
    seen_history_lengths = []

    def fixed_signal(symbol, timeframe, history):
        seen_history_lengths.append(len(history))
        return SimpleNamespace(probability_up_pct=60)

    report = evaluate_directional_estimates(
        "BTCUSDT", "1h", candles, horizon_bars=4, signal_fn=fixed_signal
    )
    assert report["sample_count"] == 5
    assert seen_history_lengths == [200, 204, 208, 212, 216]
    assert report["evaluation_method"] == "walk_forward_non_overlapping_targets"
    assert report["calibration_applied"] is False
    assert 0 <= report["brier_score"] <= 1
    assert report["brier_score_50_50_baseline"] == 0.25


def test_directional_evaluation_rejects_insufficient_history():
    from app.calibration import evaluate_directional_estimates

    with pytest.raises(ValueError, match="At least 201 candles"):
        evaluate_directional_estimates(
            "BTCUSDT", "1h", get_demo_candles("BTCUSDT", "1h", 200)
        )


def test_directional_evaluation_reports_low_sample_without_claiming_calibration():
    from app.calibration import evaluate_directional_estimates

    report = evaluate_directional_estimates(
        "EURUSD", "1h", get_demo_candles("EURUSD", "1h", 250)
    )
    assert report["sample_count"] == 50
    assert report["sample_status"] == "insufficient_sample"
    assert report["calibration_applied"] is False



def test_directional_evaluation_excludes_flat_outcomes_and_scores_neutral_forecasts_fairly():
    from types import SimpleNamespace
    from app.calibration import evaluate_directional_estimates

    candles = get_demo_candles("BTCUSDT", "1h", 202)
    for index, close in ((199, 100.0), (200, 100.0), (201, 101.0)):
        candles[index].open = close
        candles[index].high = close + 0.1
        candles[index].low = close - 0.1
        candles[index].close = close

    def neutral_signal(symbol, timeframe, history):
        return SimpleNamespace(probability_up_pct=50)

    report = evaluate_directional_estimates(
        "BTCUSDT", "1h", candles, signal_fn=neutral_signal
    )
    assert report["forecast_count"] == 2
    assert report["neutral_market_count"] == 1
    assert report["sample_count"] == 1
    assert report["neutral_forecast_count"] == 2
    assert report["observed_up_pct"] == 100.0
    assert report["directional_accuracy_pct"] == 50.0
    # The neutral forecast on the flat market outcome is still counted.
    assert report["neutral_forecast_count"] == 2


def test_directional_evaluation_returns_empty_report_when_all_market_outcomes_are_flat():
    from types import SimpleNamespace
    from app.calibration import evaluate_directional_estimates

    candles = get_demo_candles("EURUSD", "1h", 205)
    for index in range(199, 205):
        candles[index].open = 1.0
        candles[index].high = 1.1
        candles[index].low = 0.9
        candles[index].close = 1.0

    def neutral_signal(symbol, timeframe, history):
        return SimpleNamespace(probability_up_pct=50)

    report = evaluate_directional_estimates(
        "EURUSD", "1h", candles, signal_fn=neutral_signal
    )
    assert report["forecast_count"] == 5
    assert report["sample_count"] == 0
    assert report["neutral_market_count"] == 5
    assert report["neutral_forecast_count"] == 5
    assert report["sample_status"] == "no_directional_outcomes"
    assert report["brier_score"] is None
    assert report["calibration_applied"] is False


def test_rsi_uses_wilder_smoothing_after_initial_seed():
    from app.indicators import rsi

    # First three changes seed avg gain=1 and avg loss=1/3 (RSI=75).
    # The final -1 change is Wilder-smoothed, yielding avg gain=2/3,
    # avg loss=5/9 and RSI=54.545...
    assert rsi([100, 101, 100, 102, 101], period=3) == pytest.approx(54.5454545455)
    assert rsi([1, 2, 3, 4, 5], period=3) == 100.0
    assert rsi([5, 4, 3, 2, 1], period=3) == 0.0


def test_atr_uses_wilder_smoothing_after_initial_seed():
    from app.indicators import atr

    highs = [11, 12, 11, 13, 12]
    lows = [9, 10, 9, 11, 10]
    closes = [10, 11, 10, 12, 11]
    # True ranges are [2, 2, 3, 2]: seed=7/3, then Wilder update=20/9.
    assert atr(highs, lows, closes, period=3) == pytest.approx(20 / 9)


def test_rsi_and_atr_reject_invalid_periods_and_mismatched_lengths():
    from app.indicators import rsi, atr

    with pytest.raises(ValueError, match="RSI period"):
        rsi([1, 2, 3], period=0)
    with pytest.raises(ValueError, match="ATR period"):
        atr([2, 3], [1, 2], [1, 2], period=0)
    with pytest.raises(ValueError, match="equal lengths"):
        atr([2, 3], [1], [1, 2], period=1)



def test_one_and_five_minute_demo_candles_are_supported():
    from app.market_data import TIMEFRAME_MINUTES, BINANCE_INTERVALS, TWELVE_INTERVALS

    assert TIMEFRAME_MINUTES["1m"] == 1
    assert TIMEFRAME_MINUTES["5m"] == 5
    assert BINANCE_INTERVALS["1m"] == "1m"
    assert BINANCE_INTERVALS["5m"] == "5m"
    assert TWELVE_INTERVALS["1m"] == "1min"
    assert TWELVE_INTERVALS["5m"] == "5min"
    for timeframe, minutes in (("1m", 1), ("5m", 5)):
        candles = get_demo_candles("XAUUSD", timeframe, 50)
        assert len(candles) == 50
        assert (candles[-1].timestamp - candles[-2].timestamp).total_seconds() == minutes * 60


def test_one_and_five_minute_live_candles_exclude_forming_bar():
    from datetime import datetime, timedelta, timezone
    from app.market_data import _exclude_forming_intraday_candles
    from app.models import Candle

    now = datetime(2026, 12, 20, 12, 3, 30, tzinfo=timezone.utc)
    rows = [
        Candle(timestamp=datetime(2026, 12, 20, 12, 1, tzinfo=timezone.utc), open=1, high=2, low=1, close=2, volume=1),
        Candle(timestamp=datetime(2026, 12, 20, 12, 3, tzinfo=timezone.utc), open=1, high=2, low=1, close=2, volume=1),
    ]
    assert len(_exclude_forming_intraday_candles(rows, "1m", now=now)) == 1

    five_minute_rows = [
        Candle(timestamp=datetime(2026, 12, 20, 11, 55, tzinfo=timezone.utc), open=1, high=2, low=1, close=2, volume=1),
        Candle(timestamp=datetime(2026, 12, 20, 12, 5, tzinfo=timezone.utc), open=1, high=2, low=1, close=2, volume=1),
    ]
    assert len(_exclude_forming_intraday_candles(five_minute_rows, "5m", now=now)) == 1



def test_paper_and_bot_request_models_accept_one_and_five_minute_timeframes():
    from app.models import BotStartRequest

    for timeframe in ("1m", "5m"):
        assert PaperOrderRequest(
            symbol="EURUSD", side="buy", quantity=0.01,
            stop_loss=1.0, take_profit=1.2, timeframe=timeframe,
        ).timeframe == timeframe
        assert BotStartRequest(timeframe=timeframe).timeframe == timeframe


def test_paper_bot_accepts_one_and_five_minute_scan_timeframes(monkeypatch):
    bot = PaperBot()
    monkeypatch.setattr("app.bot.settings.demo_only", True)
    monkeypatch.setattr(bot, "_run", lambda: None)

    for timeframe in ("1m", "5m"):
        result = bot.start(
            symbols=["EURUSD"], timeframe=timeframe,
            interval_seconds=60, min_score=65,
        )
        assert result["timeframe"] == timeframe
        bot.stop()
        bot._thread.join(timeout=1)
        bot._thread = None


@pytest.mark.parametrize("timeframe", ["1m", "5m"])
def test_paper_bot_scan_passes_m1_m5_through_analysis_and_paper_order(monkeypatch, timeframe):
    from datetime import datetime, timezone
    from types import SimpleNamespace
    from app import bot as bot_module

    bot = PaperBot()
    bot._state.update({"symbols": ["EURUSD"], "timeframe": timeframe, "min_score": 65})
    bot._stop.clear()
    candle = SimpleNamespace(timestamp=datetime(2026, 12, 22, 10, 0, tzinfo=timezone.utc))
    signal = SimpleNamespace(
        symbol="EURUSD", timeframe=timeframe, action="buy", score=82,
        entry=1.10, stop_loss=1.09, take_profit_1=1.12, take_profit_2=1.13,
    )
    calls = {"candles": [], "orders": []}

    def fake_get_candles(symbol, requested_timeframe, limit):
        calls["candles"].append((symbol, requested_timeframe, limit))
        return [candle]

    monkeypatch.setattr(bot_module, "get_candles", fake_get_candles)
    monkeypatch.setattr(bot_module, "analyze", lambda symbol, requested_timeframe, rows: signal)
    monkeypatch.setattr(bot_module.broker, "account", lambda: {"equity": 10000.0})
    monkeypatch.setattr(bot_module, "quote_to_usd_rate", lambda symbol, price: 1.0)
    monkeypatch.setattr(
        bot_module, "size_position",
        lambda *args, **kwargs: SimpleNamespace(approved=True, quantity=0.1, reason="ok"),
    )
    monkeypatch.setattr(
        bot_module.broker, "place",
        lambda request: calls["orders"].append(request) or {"id": 123},
    )
    monkeypatch.setattr(bot_module.history_store, "record", lambda *args, **kwargs: None)

    bot._scan_once()

    assert calls["candles"] == [("EURUSD", timeframe, 250)]
    assert len(calls["orders"]) == 1
    assert calls["orders"][0].timeframe == timeframe
    assert bot.status()["orders_created"] == 1



def test_paper_capability_matches_market_catalog_policy(monkeypatch):
    from app.market_data import is_paper_supported

    monkeypatch.setattr(settings, "market_data_mode", "demo")
    assert is_paper_supported("BTCUSDT")
    assert is_paper_supported("EURUSD")
    assert not is_paper_supported("XAUUSD")
    assert not is_paper_supported("US30")
    assert not is_paper_supported("NAS100")

    monkeypatch.setattr(settings, "market_data_mode", "live")
    assert is_paper_supported("BTCUSDT")
    assert is_paper_supported("EURUSD")
    assert not is_paper_supported("XAUUSD")

    monkeypatch.setattr(settings, "market_data_mode", "amarkets_mt5")
    assert not is_paper_supported("XAUUSD")
    assert not is_paper_supported("US30")
    assert not is_paper_supported("NAS100")


def test_paper_broker_rejects_symbols_not_enabled_for_paper_trading(monkeypatch):
    broker = PaperBroker()
    monkeypatch.setattr(settings, "market_data_mode", "demo")
    price = get_candles("XAUUSD", "1h", 50)[-1].close
    request = PaperOrderRequest(
        symbol="XAUUSD", side="buy", quantity=0.01,
        stop_loss=price * 0.99, take_profit=price * 1.02,
    )
    with pytest.raises(ValueError, match="not enabled"):
        broker.place(request)


def test_paper_bot_rejects_symbols_not_enabled_for_current_provider(monkeypatch):
    bot = PaperBot()
    monkeypatch.setattr(settings, "market_data_mode", "amarkets_mt5")
    with pytest.raises(ValueError, match="not enabled for paper trading"):
        bot.start(symbols=["XAUUSD"])


def test_paper_bot_default_symbols_follow_current_paper_capabilities(monkeypatch):
    from app.market_data import SYMBOLS, is_paper_supported

    bot = PaperBot()
    monkeypatch.setattr(settings, "demo_only", True)
    monkeypatch.setattr(settings, "market_data_mode", "demo")
    monkeypatch.setattr(bot, "_run", lambda: None)

    result = bot.start()
    expected = [name for name in SYMBOLS if is_paper_supported(name)]
    assert result["symbols"] == expected
    bot.stop()
    if bot._thread:
        bot._thread.join(timeout=1)

    monkeypatch.setattr(settings, "market_data_mode", "amarkets_mt5")
    with pytest.raises(ValueError, match="No markets are enabled"):
        bot.start()


def test_signal_risk_levels_match_action_and_reward_definition():
    """Signal exits must stay on the correct side and match the declared 1R first target."""
    from app.models import Signal

    candles = get_demo_candles("BTCUSDT", "1h", 250)
    result = analyze("BTCUSDT", "1h", candles)

    assert result.probability_basis == "orbit_rule_confluence_uncalibrated"
    assert 0 <= result.probability_up_pct <= 100
    assert result.probability_down_pct == 100 - result.probability_up_pct
    assert result.action in {"buy", "sell", "hold"}

    if result.action == "buy":
        assert result.stop_loss < result.entry < result.take_profit_1 < result.take_profit_2
        risk = result.entry - result.stop_loss
        assert result.take_profit_1 - result.entry == pytest.approx(risk)
        assert result.take_profit_2 - result.entry == pytest.approx(2 * risk)
        assert result.risk_reward == pytest.approx(1.0)
    elif result.action == "sell":
        assert result.take_profit_2 < result.take_profit_1 < result.entry < result.stop_loss
        risk = result.stop_loss - result.entry
        assert result.entry - result.take_profit_1 == pytest.approx(risk)
        assert result.entry - result.take_profit_2 == pytest.approx(2 * risk)
        assert result.risk_reward == pytest.approx(1.0)
    else:
        assert result.stop_loss is None
        assert result.take_profit_1 is None
        assert result.take_profit_2 is None
        assert result.risk_reward is None
