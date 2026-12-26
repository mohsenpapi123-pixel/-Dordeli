from datetime import datetime, timezone

from app import main
from app.models import Candle


def test_market_status_identifies_demo_data(monkeypatch):
    candle = Candle(timestamp=datetime(2026, 12, 20, tzinfo=timezone.utc),
                    open=100, high=102, low=99, close=101, volume=10)
    monkeypatch.setattr(main, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(main, "provider_for", lambda symbol: "SYNTHETIC_DEMO")
    monkeypatch.setattr(main, "data_mode", lambda: "demo")

    result = main.market_status("XAUUSD", "1h")

    assert result["symbol"] == "XAUUSD"
    assert result["mode"] == "DEMO"
    assert result["is_demo"] is True
    assert result["is_proxy"] is False
    assert result["last_price"] == 101
    assert result["last_candle_at"] == candle.timestamp
    assert "ساختگی" in result["data_note"]


def test_market_status_warns_for_futures_proxy(monkeypatch):
    candle = Candle(timestamp=datetime(2026, 12, 20, tzinfo=timezone.utc),
                    open=100, high=102, low=99, close=101, volume=10)
    monkeypatch.setattr(main, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(main, "provider_for", lambda symbol: "YAHOO_FINANCE_FUTURES_PROXY")
    monkeypatch.setattr(main, "data_mode", lambda: "live")

    for symbol in ("XAUUSD", "USOIL", "UKOIL", "US30", "NAS100"):
        result = main.market_status(symbol, "1h")

        assert result["symbol"] == symbol
        assert result["mode"] == "LIVE"
        assert result["provider"] == "YAHOO_FINANCE_FUTURES_PROXY"
        assert result["is_demo"] is False
        assert result["is_proxy"] is True
        assert "قرارداد آتی" in result["source_label"]
        assert "CFD" in result["data_note"]



def test_market_status_exposes_fresh_amarkets_mt5_quote(monkeypatch):
    candle = Candle(timestamp=datetime(2026, 12, 20, tzinfo=timezone.utc),
                    open=100, high=102, low=99, close=101, volume=10)
    quote_time = datetime.now(timezone.utc)
    quote = {
        "provider": "AMARKETS_MT5",
        "broker_symbol": "GOLD.a",
        "server": "AMarkets-Demo",
        "bid": 100.9,
        "ask": 101.1,
        "tick_at": quote_time,
        "tick_age_seconds": 0.2,
        "tick_fresh": True,
        "clock_skew_seconds": 0.5,
        "clock_warning": False,
        "identity_changed": False,
    }
    monkeypatch.setattr(main, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(main, "provider_for", lambda symbol: "AMARKETS_MT5")
    monkeypatch.setattr(main, "data_mode", lambda: "amarkets_mt5")
    monkeypatch.setattr(main.mt5_feed, "get_status", lambda symbol: quote)

    result = main.market_status("XAUUSD", "1h")

    assert result["is_mt5"] is True
    assert result["provider"] == "AMARKETS_MT5"
    assert result["last_price"] == 101
    assert result["last_bid"] == 100.9
    assert result["last_ask"] == 101.1
    assert result["broker_symbol"] == "GOLD.a"
    assert result["mt5_server"] == "AMarkets-Demo"
    assert result["last_tick_at"] == quote_time
    assert result["mt5_tick_fresh"] is True


def test_market_status_keeps_candle_when_mt5_quote_is_unavailable(monkeypatch):
    candle = Candle(timestamp=datetime(2026, 12, 20, tzinfo=timezone.utc),
                    open=100, high=102, low=99, close=101, volume=10)

    def unavailable(symbol):
        raise main.mt5_feed.MT5FeedUnavailable("No fresh quote")

    monkeypatch.setattr(main, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(main, "provider_for", lambda symbol: "AMARKETS_MT5")
    monkeypatch.setattr(main, "data_mode", lambda: "amarkets_mt5")
    monkeypatch.setattr(main.mt5_feed, "get_status", unavailable)

    result = main.market_status("XAUUSD", "1h")

    assert result["is_mt5"] is True
    assert result["last_price"] == 101
    assert result["last_bid"] is None
    assert result["last_ask"] is None
    assert result["last_tick_at"] is None
    assert result["mt5_tick_fresh"] is False
    assert "قیمت لحظه‌ای تأیید نشده" in result["data_note"]



def test_market_status_warns_for_mt5_clock_skew(monkeypatch):
    candle = Candle(timestamp=datetime(2026, 12, 20, tzinfo=timezone.utc),
                    open=100, high=102, low=99, close=101, volume=10)
    quote = {
        "provider": "AMARKETS_MT5",
        "broker_symbol": "GOLD.a",
        "server": "AMarkets-Demo",
        "bid": 100.9,
        "ask": 101.1,
        "tick_at": datetime.now(timezone.utc),
        "tick_age_seconds": 0.2,
        "tick_fresh": True,
        "clock_skew_seconds": 45.0,
        "clock_warning": True,
        "identity_changed": False,
    }
    monkeypatch.setattr(main, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(main, "provider_for", lambda symbol: "AMARKETS_MT5")
    monkeypatch.setattr(main, "data_mode", lambda: "amarkets_mt5")
    monkeypatch.setattr(main.mt5_feed, "get_status", lambda symbol: quote)

    result = main.market_status("XAUUSD", "1h")

    assert result["mt5_clock_warning"] is True
    assert result["mt5_clock_skew_seconds"] == 45.0
    assert "ساعت رایانه پل MT5" in result["data_note"]


def test_market_status_warns_when_mt5_account_identity_changes(monkeypatch):
    candle = Candle(timestamp=datetime(2026, 12, 20, tzinfo=timezone.utc),
                    open=100, high=102, low=99, close=101, volume=10)
    quote = {
        "provider": "AMARKETS_MT5",
        "broker_symbol": "GOLD.a",
        "server": "AMarkets-Live",
        "bid": 100.9,
        "ask": 101.1,
        "tick_at": datetime.now(timezone.utc),
        "tick_age_seconds": 0.2,
        "tick_fresh": True,
        "clock_skew_seconds": 0.5,
        "clock_warning": False,
        "identity_changed": True,
    }
    monkeypatch.setattr(main, "get_candles", lambda *args: [candle])
    monkeypatch.setattr(main, "provider_for", lambda symbol: "AMARKETS_MT5")
    monkeypatch.setattr(main, "data_mode", lambda: "amarkets_mt5")
    monkeypatch.setattr(main.mt5_feed, "get_status", lambda symbol: quote)

    result = main.market_status("XAUUSD", "1h")

    assert result["mt5_identity_changed"] is True
    assert "هویت سرور/حساب MT5 تغییر کرده" in result["data_note"]
