from datetime import datetime, timedelta, timezone
import hashlib

import pytest

from app import mt5_feed


def _rows(timeframe_minutes=1, count=60):
    now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    start = now - timedelta(minutes=timeframe_minutes * (count + 2))
    return [
        {
            "timestamp": (start + timedelta(minutes=timeframe_minutes * i)).isoformat(),
            "open": 100 + i, "high": 102 + i, "low": 99 + i,
            "close": 101 + i, "volume": 10,
        }
        for i in range(count)
    ]


def _payload(symbol="XAUUSD", tick_time=None, server="AMarkets-Demo", fingerprint="", bid=4300.1, candles=None):
    now = datetime.now(timezone.utc)
    return {
        "provider": "AMARKETS_MT5",
        "server": server,
        "account_fingerprint": hashlib.sha256(fingerprint.encode()).hexdigest() if fingerprint else "",
        "received_at": now.isoformat(),
        "instruments": [{"symbol": "EURUSD.a", "market": "forex"}],
        "markets": {
            symbol: {
                "broker_symbol": "GOLD.a" if symbol == "XAUUSD" else symbol,
                "tick": {
                    "bid": bid, "ask": bid + 0.2,
                    "time": (tick_time or now).isoformat(),
                },
                "candles": candles or {},
            }
        },
    }


def test_mt5_feed_accepts_one_and_five_minute_closed_candles():
    mt5_feed.clear()
    payload = _payload(candles={"1m": _rows(1), "5m": _rows(5)})
    result = mt5_feed.ingest(payload)
    assert result["accepted_symbols"] == ["XAUUSD"]
    assert len(mt5_feed.get_candles("XAUUSD", "1m", 50)) == 50
    assert len(mt5_feed.get_candles("XAUUSD", "5m", 50)) == 50
    assert mt5_feed.get_status("XAUUSD")["broker_symbol"] == "GOLD.a"
    mt5_feed.clear()


def test_mt5_feed_skips_malformed_candles_without_dropping_valid_history():
    mt5_feed.clear()
    rows = _rows(1)
    rows[10] = {"timestamp": "not-a-date", "open": "bad"}
    mt5_feed.ingest(_payload(candles={"1m": rows}))
    candles = mt5_feed.get_candles("XAUUSD", "1m", 100)
    assert len(candles) == 59
    assert all(c.timestamp.tzinfo is not None for c in candles)
    mt5_feed.clear()


def test_mt5_feed_rejects_malformed_account_identity_fields():
    mt5_feed.clear()
    payload = _payload()
    payload["account_fingerprint"] = "not-a-digest"
    with pytest.raises(ValueError, match="64-character SHA-256"):
        mt5_feed.ingest(payload)
    payload = _payload()
    payload["server"] = None
    with pytest.raises(ValueError, match="server identity must be text"):
        mt5_feed.ingest(payload)
    payload = _payload()
    payload["account_fingerprint"] = 123
    with pytest.raises(ValueError, match="fingerprint must be text"):
        mt5_feed.ingest(payload)
    mt5_feed.clear()


def test_mt5_feed_rejects_unknown_provider_and_invalid_quotes():
    with pytest.raises(ValueError, match="Unsupported MT5 provider"):
        mt5_feed.ingest({"provider": "OTHER"})
    payload = _payload()
    payload["markets"]["XAUUSD"]["tick"].update({"bid": 0, "ask": 0})
    with pytest.raises(ValueError, match="No valid MT5 symbols"):
        mt5_feed.ingest(payload)


def test_mt5_feed_does_not_accept_unknown_timeframe():
    mt5_feed.clear()
    mt5_feed.ingest(_payload(symbol="US30", candles={"3m": _rows(3)}))
    with pytest.raises(mt5_feed.MT5FeedUnavailable):
        mt5_feed.get_candles("US30", "3m", 50)
    mt5_feed.clear()


def test_tick_only_update_preserves_previously_received_candles():
    mt5_feed.clear()
    mt5_feed.ingest(_payload(candles={"1m": _rows(1)}))
    later = datetime.now(timezone.utc)
    mt5_feed.ingest(_payload(tick_time=later, bid=4300.2))
    assert len(mt5_feed.get_candles("XAUUSD", "1m", 50)) == 50
    assert mt5_feed.get_status("XAUUSD")["bid"] == 4300.2
    mt5_feed.clear()


def test_mt5_feed_drops_still_forming_candles():
    mt5_feed.clear()
    now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    rows = _rows(1)
    rows.append({
        "timestamp": now.isoformat(),
        "open": 100, "high": 102, "low": 99, "close": 101, "volume": 10,
    })
    mt5_feed.ingest(_payload(candles={"1m": rows}))
    candles = mt5_feed.get_candles("XAUUSD", "1m", 50)
    assert all(c.timestamp + timedelta(minutes=1) <= datetime.now(timezone.utc) for c in candles)
    mt5_feed.clear()


def test_mt5_feed_drops_still_forming_daily_candles():
    mt5_feed.clear()
    now = datetime.now(timezone.utc).replace(hour=0, minute=0, second=0, microsecond=0)
    rows = _rows(1440)
    rows.append({
        "timestamp": now.isoformat(),
        "open": 100, "high": 102, "low": 99, "close": 101, "volume": 10,
    })
    mt5_feed.ingest(_payload(candles={"1d": rows}))
    candles = mt5_feed.get_candles("XAUUSD", "1d", 100)
    assert all(c.timestamp + timedelta(days=1) <= datetime.now(timezone.utc) for c in candles)
    mt5_feed.clear()


def test_out_of_order_mt5_snapshot_does_not_replace_newer_tick():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now, bid=43000))
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now - timedelta(seconds=2), bid=42000))
    assert mt5_feed.get_status("US30")["bid"] == 43000
    mt5_feed.clear()


def test_server_change_does_not_reuse_previous_server_candles():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    mt5_feed.ingest(_payload(tick_time=now, server="AMarkets-Demo", fingerprint="fingerprint-a",
                             candles={"1m": _rows(1)}))
    changed_at = now + timedelta(seconds=1)
    mt5_feed.ingest(_payload(tick_time=changed_at, server="AMarkets-Live", fingerprint="fingerprint-b"))
    status = mt5_feed.get_status("XAUUSD")
    assert status["identity_changed"] is True
    assert status["server"] == "AMarkets-Live"
    with pytest.raises(mt5_feed.MT5FeedUnavailable, match="not supplied enough closed candles"):
        mt5_feed.get_candles("XAUUSD", "1m", 50)
    mt5_feed.clear()


def test_account_change_resets_history_even_when_server_is_unchanged():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now, server="AMarkets-Live",
                             fingerprint="account-one", candles={"1m": _rows(1)}))
    switched = _payload(symbol="US30", tick_time=now + timedelta(seconds=1),
                        server="AMarkets-Live", fingerprint="account-two")
    mt5_feed.ingest(switched)
    assert mt5_feed.get_status("US30")["identity_changed"] is True
    with pytest.raises(mt5_feed.MT5FeedUnavailable):
        mt5_feed.get_candles("US30", "1m", 50)
    mt5_feed.clear()


def test_stale_quote_does_not_block_closed_candle_history():
    mt5_feed.clear()
    stale_payload = _payload(
        tick_time=datetime.now(timezone.utc) - timedelta(hours=12),
        candles={"1m": _rows(1)},
    )
    result = mt5_feed.ingest(stale_payload)
    assert result["accepted_symbols"] == ["XAUUSD"]
    assert len(mt5_feed.get_candles("XAUUSD", "1m", 50)) == 50
    with pytest.raises(mt5_feed.MT5FeedUnavailable, match="No fresh MT5 quote"):
        mt5_feed.get_status("XAUUSD")
    mt5_feed.clear()


def test_mt5_feed_rejects_stale_and_future_ticks():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    stale = _payload(tick_time=now - timedelta(seconds=30))
    with pytest.raises(ValueError, match="stale or invalid"):
        mt5_feed.ingest(stale)
    future = _payload(tick_time=now + timedelta(seconds=30))
    with pytest.raises(ValueError, match="stale or invalid"):
        mt5_feed.ingest(future)
    mt5_feed.clear()


def test_mt5_status_reports_bridge_clock_skew_without_marking_stale_quote_live():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    payload = _payload(tick_time=now, server="AMarkets-Live")
    payload["received_at"] = (now - timedelta(minutes=2)).isoformat()
    mt5_feed.ingest(payload)
    status = mt5_feed.get_status("XAUUSD")
    assert status["clock_warning"] is True
    assert status["clock_skew_seconds"] < -30
    assert status["tick_fresh"] is True
    mt5_feed.clear()


def test_server_switch_clears_snapshots_for_symbols_missing_from_new_payload():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    mt5_feed.ingest(_payload(symbol="XAUUSD", tick_time=now, server="AMarkets-Demo"))
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now + timedelta(seconds=1), server="AMarkets-Live"))
    with pytest.raises(mt5_feed.MT5FeedUnavailable, match="No MT5 snapshot"):
        mt5_feed.get_status("XAUUSD")
    assert mt5_feed.get_status("US30")["server"] == "AMarkets-Live"
    mt5_feed.clear()


def test_mt5_feed_exposes_sanitized_broker_instrument_catalog():
    mt5_feed.clear()
    payload = _payload()
    payload["instruments"] = [
        {"symbol": "EURUSD.a", "market": "forex", "trade_mode": 4,
         "visible": True, "selected": True, "catalog_complete": True,
         "terminal_symbol_count": 2, "returned_symbol_count": 2},
        {"symbol": "GOLD.a", "market": "commodities", "trade_mode": 0,
         "catalog_complete": True, "terminal_symbol_count": 2,
         "returned_symbol_count": 2},
        {"symbol": "EURUSD.a", "market": "forex", "trade_mode": 4},
        {"symbol": "", "market": "forex"},
    ]
    mt5_feed.ingest(payload)
    items = mt5_feed.get_catalog()
    assert [item["symbol"] for item in items] == ["EURUSD.a", "GOLD.a", "XAUUSD"]
    assert items[0]["analysis_supported"] is False
    assert items[0]["paper_supported"] is False
    assert items[0]["trade_status"] == "full"
    assert items[0]["can_open_new_positions"] is True
    assert items[0]["visible"] is True
    assert items[0]["selected"] is True
    assert items[0]["catalog_complete"] is True
    assert items[0]["terminal_symbol_count"] == 2
    assert items[0]["returned_symbol_count"] == 2
    assert items[0]["status"] == "terminal_symbol"
    assert items[1]["trade_status"] == "disabled"
    assert items[1]["can_open_new_positions"] is False
    assert items[2]["analysis_supported"] is True
    assert items[2]["symbol"] == "XAUUSD"
    assert items[2]["display_symbol"] == "GOLD.a"
    assert items[2]["broker_symbol"] == "GOLD.a"
    assert items[2]["status"] == "analysis_mapping"
    mt5_feed.clear()


def test_missing_account_fingerprint_cannot_mask_a_later_account_switch():
    mt5_feed.clear()
    now = datetime.now(timezone.utc)
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now, server="AMarkets-Live",
                             fingerprint="account-one", candles={"1m": _rows(1)}))
    # A bridge payload without identity must invalidate the known identity/history.
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now + timedelta(seconds=1),
                             server="AMarkets-Live", fingerprint=""))
    # A subsequent account identity must still be treated as a fresh connection.
    mt5_feed.ingest(_payload(symbol="US30", tick_time=now + timedelta(seconds=2),
                             server="AMarkets-Live", fingerprint="account-two"))
    assert mt5_feed.get_status("US30")["identity_changed"] is True
    with pytest.raises(mt5_feed.MT5FeedUnavailable):
        mt5_feed.get_candles("US30", "1m", 50)
    mt5_feed.clear()



def _account_snapshot():
    now = datetime.now(timezone.utc)
    return {
        "balance": 12500.5,
        "equity": 12480.25,
        "profit": -20.25,
        "margin": 500.0,
        "margin_free": 11980.25,
        "margin_level": 2496.05,
        "currency": "USD",
        "leverage": 500,
        "positions": [{
            "ticket": "123456",
            "symbol": "XAUUSD",
            "side": "buy",
            "volume": 0.1,
            "price_open": 4300.0,
            "price_current": 4298.0,
            "stop_loss": 4280.0,
            "take_profit": 4350.0,
            "profit": -20.0,
            "swap": -0.25,
            "opened_at": now.isoformat(),
        }],
        "deals": [{
            "ticket": "987654",
            "symbol": "XAUUSD",
            "type": "sell",
            "entry": "out",
            "volume": 0.1,
            "price": 4298.0,
            "profit": -20.0,
            "commission": -1.0,
            "swap": -0.25,
            "fee": 0.0,
            "time": now.isoformat(),
        }],
    }


def test_mt5_feed_accepts_and_returns_read_only_account_snapshot():
    mt5_feed.clear()
    payload = _payload(fingerprint="account-one")
    payload["account"] = _account_snapshot()
    result = mt5_feed.ingest(payload)
    assert result["accepted_symbols"] == ["XAUUSD"]
    account = mt5_feed.get_account()
    assert account["balance"] == 12500.5
    assert account["equity"] == 12480.25
    assert account["currency"] == "USD"
    assert account["leverage"] == 500
    assert account["positions"][0]["side"] == "buy"
    assert account["deals"][0]["ticket"] == "987654"
    assert account["server"] == "AMarkets-Demo"
    assert "login" not in account
    mt5_feed.clear()


def test_mt5_account_snapshot_rejects_invalid_currency_and_non_finite_values():
    mt5_feed.clear()
    payload = _payload()
    payload["account"] = _account_snapshot()
    payload["account"]["currency"] = "USD!"
    with pytest.raises(ValueError, match="currency is invalid"):
        mt5_feed.ingest(payload)

    payload = _payload()
    payload["account"] = _account_snapshot()
    payload["account"]["balance"] = float("nan")
    with pytest.raises(ValueError, match="finite number"):
        mt5_feed.ingest(payload)
    mt5_feed.clear()


def test_account_change_clears_previous_account_snapshot():
    mt5_feed.clear()
    first = _payload(fingerprint="account-one")
    first["account"] = _account_snapshot()
    mt5_feed.ingest(first)
    second = _payload(fingerprint="account-two")
    mt5_feed.ingest(second)
    with pytest.raises(mt5_feed.MT5FeedUnavailable, match="No read-only MT5 account snapshot"):
        mt5_feed.get_account()
    mt5_feed.clear()



def test_mt5_feed_accepts_account_only_snapshot_without_replacing_cloud_market_data():
    mt5_feed.clear()
    payload = _payload(fingerprint="account-one")
    payload["markets"] = {}
    payload["account"] = _account_snapshot()
    result = mt5_feed.ingest(payload)
    assert result["accepted_symbols"] == []
    account = mt5_feed.get_account()
    assert account["balance"] == 12500.5
    with pytest.raises(mt5_feed.MT5FeedUnavailable):
        mt5_feed.get_status("XAUUSD")
    mt5_feed.clear()


def test_account_snapshot_can_report_unavailable_deal_history_without_losing_balance():
    mt5_feed.clear()
    payload = _payload()
    payload["account"] = _account_snapshot()
    payload["account"]["history_available"] = False
    payload["account"]["deals"] = []
    mt5_feed.ingest(payload)
    account = mt5_feed.get_account()
    assert account["balance"] == 12500.5
    assert account["history_available"] is False
    assert account["deals"] == []
    mt5_feed.clear()
