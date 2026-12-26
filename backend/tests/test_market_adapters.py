from app.market_data import adapter_for, provider_for, provider_policy_for
from app.config import settings


def test_adapter_registry_routes_each_market_family():
    assert adapter_for("BTCUSDT").provider_id == "BINANCE_PUBLIC"
    assert adapter_for("EURUSD").provider_id == "TWELVE_DATA"
    assert adapter_for("XAUUSD").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"
    assert adapter_for("US30").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"
    assert adapter_for("NAS100").provider_id == "YAHOO_FINANCE_FUTURES_PROXY"


def test_provider_policy_exposes_restrictions_without_claiming_rights(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "live")

    yahoo = provider_policy_for("XAUUSD")
    assert yahoo["usage_scope"] == "personal_use_restrictions"
    assert yahoo["commercial_redistribution"] is False

    twelve = provider_policy_for("EURUSD")
    assert twelve["usage_scope"] == "plan_dependent"
    assert twelve["commercial_redistribution"] is None

    binance = provider_policy_for("BTCUSDT")
    assert binance["usage_scope"] == "exchange_terms_apply"
    assert binance["commercial_redistribution"] is None


def test_demo_provider_policy_is_explicit(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "demo")
    policy = provider_policy_for("BTCUSDT")
    assert policy["provider_id"] == "SYNTHETIC_DEMO"
    assert policy["commercial_redistribution"] is False
