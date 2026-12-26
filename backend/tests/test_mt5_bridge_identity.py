import hashlib
import importlib.util
import sys
from pathlib import Path
from types import ModuleType, SimpleNamespace

import pytest


@pytest.fixture
def bridge_module(monkeypatch):
    # The bridge is deployed on Windows with the real MT5 package. Stub its
    # platform-only imports so this identity check also runs in Linux CI.
    mt5 = ModuleType("MetaTrader5")
    for name, value in {
        "TIMEFRAME_M1": 1,
        "TIMEFRAME_M5": 5,
        "TIMEFRAME_M15": 15,
        "TIMEFRAME_H1": 60,
        "TIMEFRAME_H4": 240,
        "TIMEFRAME_D1": 1440,
        "copy_rates_from_pos": None,
    }.items():
        setattr(mt5, name, value)
    requests = ModuleType("requests")
    requests.Session = lambda: None
    monkeypatch.setitem(sys.modules, "MetaTrader5", mt5)
    monkeypatch.setitem(sys.modules, "requests", requests)

    bridge_path = (
        Path(__file__).resolve().parents[2] / "mt5_bridge" / "run_bridge.py"
    )
    spec = importlib.util.spec_from_file_location("orbit_mt5_bridge_test", bridge_path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _fingerprint(server, login):
    return hashlib.sha256(f"{server}:{login}".encode("utf-8")).hexdigest()


def test_bridge_detects_account_switch_without_terminal_disconnect(bridge_module):
    account = SimpleNamespace(server="AMarkets-Live", login=123456)
    original = _fingerprint(account.server, account.login)

    assert bridge_module.account_identity_matches(
        account, "AMarkets-Live", original
    )
    assert not bridge_module.account_identity_matches(
        SimpleNamespace(server="AMarkets-Live", login=654321),
        "AMarkets-Live",
        original,
    )
    assert not bridge_module.account_identity_matches(
        SimpleNamespace(server="AMarkets-Demo", login=123456),
        "AMarkets-Live",
        original,
    )
    assert not bridge_module.account_identity_matches(None, "AMarkets-Live", original)



def test_bridge_excludes_current_forming_candle_from_history(bridge_module, monkeypatch):
    rates = [
        {"time": 1_800_000_000 + index * 60, "open": 100 + index,
         "high": 102 + index, "low": 99 + index, "close": 101 + index,
         "tick_volume": 10}
        for index in range(52)
    ]
    calls = []

    def copy_rates(symbol, timeframe, start_pos, count):
        calls.append((symbol, timeframe, start_pos, count))
        return rates

    monkeypatch.setattr(bridge_module.mt5, "copy_rates_from_pos", copy_rates)

    candles = bridge_module.read_closed_candles("GOLD.a", "1m")

    assert calls == [("GOLD.a", bridge_module.mt5.TIMEFRAME_M1, 0, 501)]
    assert len(candles) == 51
    assert candles[-1]["timestamp"] == bridge_module._utc_iso(rates[-2]["time"])
    assert candles[-1]["close"] == rates[-2]["close"]
    assert candles[-1]["close"] != rates[-1]["close"]

def test_bridge_backend_url_requires_https_for_remote_hosts(bridge_module):
    validate = bridge_module.validate_backend_url
    assert validate("http://127.0.0.1:8000") == "http://127.0.0.1:8000"
    assert validate("http://192.168.1.20:8000/") == "http://192.168.1.20:8000"
    assert validate("http://orbit-box.local:8000") == "http://orbit-box.local:8000"
    assert validate("https://api.example.com:8443") == "https://api.example.com:8443"

    for unsafe in (
        "http://api.example.com:8000",
        "http://8.8.8.8:8000",
        "https://user:pass@example.com",
        "https://example.com/api",
        "https://example.com?token=secret",
    ):
        with pytest.raises(ValueError):
            validate(unsafe)
