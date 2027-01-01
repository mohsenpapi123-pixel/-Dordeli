import pytest

from app import economic_calendar as calendar


def test_actual_remains_null_and_difference_only_when_both_values_exist():
    event = calendar._normalize_event({"actual": None, "forecast": "2.5", "previous": "2.0"})
    assert event["actual"] is None
    assert event["actualForecastDifference"] is None
    event = calendar._normalize_event({"actual": "3.1", "forecast": "2.5"})
    assert event["actualForecastDifference"] == pytest.approx(0.6)


def test_date_validation_and_range():
    assert calendar._validate_date("2027-01-01", "from") == "2027-01-01"
    with pytest.raises(ValueError):
        calendar._validate_date("01/01/2027", "from")
    with pytest.raises(ValueError):
        calendar.get_economic_calendar("2027-02-01", "2027-01-01")


def test_country_all_is_not_sent_and_cache(monkeypatch):
    class Response:
        def raise_for_status(self): pass
        def json(self): return [{"id": 1, "actual": None, "forecast": "1.0"}]
    calls = []
    monkeypatch.setattr(calendar.httpx, "get", lambda url, params, timeout: (calls.append(params) or Response()))
    monkeypatch.setattr(calendar, "_cache", {})
    first = calendar.get_economic_calendar(countries="ALL")
    second = calendar.get_economic_calendar(countries="ALL")
    assert first["events"][0]["actual"] is None
    assert second["cached"] is True
    assert calls == [{}]


def test_stale_fallback(monkeypatch):
    class Response:
        def raise_for_status(self): pass
        def json(self): return [{"id": "x", "name": "CPI"}]
    monkeypatch.setattr(calendar, "_cache", {})
    monkeypatch.setattr(calendar.httpx, "get", lambda *a, **k: Response())
    first = calendar.get_economic_calendar()
    monkeypatch.setattr(calendar.httpx, "get", lambda *a, **k: (_ for _ in ()).throw(OSError("offline")))
    monkeypatch.setattr(calendar, "_cache", {("", "", "", ""): (calendar.monotonic() - 500, first)})
    stale = calendar.get_economic_calendar()
    assert stale["stale"] is True
    assert stale["events"][0]["name"] == "CPI"


def test_real_country_catalogue_and_cache(monkeypatch):
    class Response:
        def raise_for_status(self): pass
        def json(self): return [{"code": "US", "name": "United States", "currency": "USD"}]
    calls = []
    monkeypatch.setattr(calendar, "_country_cache", None)
    monkeypatch.setattr(calendar.httpx, "get", lambda url, timeout: (calls.append(url) or Response()))
    first = calendar.get_calendar_countries()
    second = calendar.get_calendar_countries()
    assert first["countries"] == [{"code": "US", "name": "United States", "currency": "USD"}]
    assert second["cached"] is True
    assert calls == [f"{calendar.BASE_URL}/api/calendar/countries"]


def test_country_catalogue_failure_does_not_fake_data(monkeypatch):
    monkeypatch.setattr(calendar, "_country_cache", None)
    monkeypatch.setattr(calendar.httpx, "get", lambda *a, **k: (_ for _ in ()).throw(OSError("offline")))
    with pytest.raises(RuntimeError, match="country catalogue request failed"):
        calendar.get_calendar_countries()


def test_calendar_passes_explicit_next_week_dates(monkeypatch):
    class Response:
        def raise_for_status(self): pass
        def json(self): return []
    calls = []
    monkeypatch.setattr(calendar, "_cache", {})
    monkeypatch.setattr(calendar.httpx, "get", lambda url, params, timeout: (calls.append(params) or Response()))
    calendar.get_economic_calendar("2027-01-04", "2027-01-10")
    assert calls == [{"from": "2027-01-04", "to": "2027-01-10"}]
