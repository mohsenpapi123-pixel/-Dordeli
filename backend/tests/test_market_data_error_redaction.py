from urllib.error import HTTPError

import pytest

from app import market_data


def test_provider_error_does_not_expose_api_key_from_request_url(monkeypatch):
    secret = "test-secret-market-key"
    url = f"https://provider.example/candles?symbol=EURUSD&apikey={secret}"

    def fail(_request, timeout=None):
        raise HTTPError(url, 401, "Unauthorized", hdrs=None, fp=None)

    monkeypatch.setattr(market_data, "urlopen", fail)

    with pytest.raises(market_data.MarketDataUnavailable) as caught:
        market_data._get_json(url)

    assert secret not in str(caught.value)
    assert "HTTP 401" in str(caught.value)
