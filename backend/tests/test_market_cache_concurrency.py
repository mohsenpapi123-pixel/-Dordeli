from datetime import datetime, timezone
from threading import Event, Thread

from app import market_data
from app.config import settings
from app.models import Candle


def test_slow_provider_request_for_one_symbol_does_not_block_another(monkeypatch):
    monkeypatch.setattr(settings, "market_data_mode", "live")
    market_data.clear_candle_cache()
    first_started = Event()
    second_started = Event()
    release_first = Event()
    now = datetime.now(timezone.utc)

    rows = [
        Candle(timestamp=now.replace(microsecond=0), open=1.0, high=1.1,
               low=0.9, close=1.0, volume=1.0)
        for _ in range(50)
    ]

    class FakeAdapter:
        provider_id = "TEST"

        def __init__(self, symbol):
            self.symbol = symbol

        def fetch(self, symbol, timeframe, limit):
            if symbol == "BTCUSDT":
                first_started.set()
                assert release_first.wait(3), "test did not release the first provider request"
            else:
                second_started.set()
            return rows[-limit:]

    monkeypatch.setattr(
        market_data, "adapter_for",
        lambda symbol: FakeAdapter(symbol),
    )
    monkeypatch.setattr(
        market_data, "_exclude_forming_intraday_candles",
        lambda candles, timeframe, provider_id=None: candles,
    )

    errors = []

    def request(symbol):
        try:
            market_data.get_candles(symbol, "1h", 50)
        except Exception as exc:  # surfaced to the test thread
            errors.append(exc)

    first = Thread(target=request, args=("BTCUSDT",), daemon=True)
    second = Thread(target=request, args=("EURUSD",), daemon=True)
    first.start()
    assert first_started.wait(2), "first provider request did not start"
    second.start()

    try:
        assert second_started.wait(1), (
            "a slow BTCUSDT provider call blocked the unrelated EURUSD request"
        )
    finally:
        release_first.set()
        first.join(3)
        second.join(3)
        market_data.clear_candle_cache()

    assert not errors
    assert not first.is_alive()
    assert not second.is_alive()
