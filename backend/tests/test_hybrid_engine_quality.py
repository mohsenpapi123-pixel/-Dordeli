from datetime import datetime, timedelta, timezone

from app.hybrid_engine import analyze
from app.models import Candle


def _rising_candles(volume):
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    rows = []
    for index in range(250):
        close = 100.0 + index * 0.1
        rows.append(Candle(
            timestamp=start + timedelta(hours=index),
            open=close - 0.05,
            high=close + 0.1,
            low=close - 0.1,
            close=close,
            volume=volume,
        ))
    return rows


def test_zero_volume_does_not_receive_volume_confirmation_points():
    without_volume = analyze("EURUSD", "1h", _rising_candles(0.0))
    with_volume = analyze("EURUSD", "1h", _rising_candles(100.0))

    assert with_volume.score - without_volume.score == 10
    assert any("حجم کندل آخر یا میانگین حجم صفر است" in reason for reason in without_volume.reasons)
    assert any("حجم معاملات جهت غالب را تأیید می‌کند" in reason for reason in with_volume.reasons)


def test_signal_explains_eight_candle_momentum_contribution():
    signal = analyze("EURUSD", "1h", _rising_candles(100.0))

    assert any("مومنتوم قیمت در ۸ کندل اخیر مثبت است" in reason
               for reason in signal.reasons)
    assert signal.directional_action in {"buy", "sell"}

def _falling_candles(volume):
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    rows = []
    for index in range(250):
        close = 125.0 - index * 0.1
        rows.append(Candle(
            timestamp=start + timedelta(hours=index),
            open=close + 0.05,
            high=close + 0.1,
            low=close - 0.1,
            close=close,
            volume=volume,
        ))
    return rows


def test_directional_percentages_match_buy_or_sell_bias_and_sum_to_100():
    bullish = analyze("EURUSD", "1h", _rising_candles(100.0))
    bearish = analyze("EURUSD", "1h", _falling_candles(100.0))

    assert bullish.directional_action == "buy"
    assert bullish.probability_up_pct > bullish.probability_down_pct
    assert bullish.probability_up_pct + bullish.probability_down_pct == 100

    assert bearish.directional_action == "sell"
    assert bearish.probability_down_pct > bearish.probability_up_pct
    assert bearish.probability_up_pct + bearish.probability_down_pct == 100
