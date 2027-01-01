"""Biquote economic calendar and country catalogue with bounded caches."""
from __future__ import annotations

from datetime import date, datetime, timezone
from threading import Lock
from time import monotonic
from typing import Any

import httpx

BASE_URL = "https://biquote.io"
CACHE_TTL_SECONDS = 180
_cache_lock = Lock()
_cache: dict[tuple[str, str, str, str], tuple[float, dict[str, Any]]] = {}
_country_cache: tuple[float, dict[str, Any]] | None = None


def _numeric(value: Any) -> float | None:
    if value is None or value == "":
        return None
    try:
        number = float(str(value).replace(",", "").replace("%", "").strip())
        return number if number == number and abs(number) != float("inf") else None
    except (TypeError, ValueError):
        return None


def _validate_date(value: str | None, field: str) -> str | None:
    if value is None or not value.strip():
        return None
    try:
        return date.fromisoformat(value.strip()).isoformat()
    except ValueError as exc:
        raise ValueError(f"{field} must use YYYY-MM-DD") from exc


def _normalize_event(raw: dict[str, Any]) -> dict[str, Any]:
    actual, forecast = raw.get("actual"), raw.get("forecast")
    actual_number, forecast_number = _numeric(actual), _numeric(forecast)
    difference = actual_number - forecast_number if actual_number is not None and forecast_number is not None else None
    return {
        "id": str(raw.get("id") or raw.get("eventId") or ""),
        "eventId": str(raw.get("eventId") or raw.get("id") or ""),
        "time": raw.get("time"),
        "timeMode": str(raw.get("timeMode") or "unknown").lower(),
        "countryCode": str(raw.get("countryCode") or "").upper(),
        "currency": str(raw.get("currency") or "").upper(),
        "name": str(raw.get("name") or "رویداد اقتصادی"),
        "importance": str(raw.get("importance") or "low").lower(),
        "type": raw.get("type"), "sector": raw.get("sector"),
        "unit": raw.get("unit"), "multiplier": raw.get("multiplier"),
        "digits": raw.get("digits"), "actual": actual, "forecast": forecast,
        "previous": raw.get("previous"), "revisedPrevious": raw.get("revisedPrevious"),
        "actualForecastDifference": difference,
        "source": raw.get("source") or "Biquote", "sourceUrl": raw.get("sourceUrl"),
    }


def get_calendar_countries() -> dict[str, Any]:
    """Fetch the provider's real country/currency catalogue; never synthesize a fallback."""
    global _country_cache
    now = monotonic()
    with _cache_lock:
        cached = _country_cache
        if cached and now - cached[0] < CACHE_TTL_SECONDS:
            result = dict(cached[1])
            result["cached"] = True
            return result
    try:
        response = httpx.get(f"{BASE_URL}/api/calendar/countries", timeout=15.0)
        response.raise_for_status()
        payload = response.json()
        if isinstance(payload, dict):
            payload = payload.get("countries", payload.get("data", []))
        if not isinstance(payload, list):
            raise ValueError("Unexpected calendar countries response format")
        countries = []
        for item in payload:
            if not isinstance(item, dict):
                continue
            code = str(item.get("code") or item.get("countryCode") or "").strip().upper()
            name = str(item.get("name") or code).strip()
            currency = str(item.get("currency") or "").strip().upper()
            if code and name:
                countries.append({"code": code, "name": name, "currency": currency})
        if not countries:
            raise ValueError("Biquote returned an empty country catalogue")
        result = {
            "countries": sorted(countries, key=lambda item: item["name"].casefold()),
            "source": "Biquote", "sourceUrl": f"{BASE_URL}/api/calendar/countries",
            "updated_at": datetime.now(timezone.utc).isoformat(),
            "stale": False, "cached": False, "count": len(countries),
        }
        with _cache_lock:
            _country_cache = (monotonic(), result)
        return result
    except Exception as exc:
        with _cache_lock:
            cached = _country_cache
        if cached:
            result = dict(cached[1])
            result["stale"] = True
            result["cached"] = True
            result["warning"] = f"Live country catalogue unavailable; showing cached data: {exc}"
            return result
        raise RuntimeError(f"Biquote country catalogue request failed: {exc}") from exc


def get_economic_calendar(
    date_from: str | None = None,
    date_to: str | None = None,
    countries: str | None = None,
    importance: str | None = None,
) -> dict[str, Any]:
    start, end = _validate_date(date_from, "from"), _validate_date(date_to, "to")
    if start and end and end < start:
        raise ValueError("'to' must be on or after 'from'")
    country_codes = sorted({part.strip().upper() for part in (countries or "").split(",") if part.strip() and part.strip().upper() != "ALL"})
    level = (importance or "").strip().lower()
    if level and level not in {"low", "medium", "high", "1", "2", "3"}:
        raise ValueError("importance must be low, medium, or high")
    key = (start or "", end or "", ",".join(country_codes), level)
    now = monotonic()
    with _cache_lock:
        cached = _cache.get(key)
        if cached and now - cached[0] < CACHE_TTL_SECONDS:
            result = dict(cached[1])
            result["cached"] = True
            return result
    params: dict[str, str] = {}
    if start: params["from"] = start
    if end: params["to"] = end
    if country_codes: params["countries"] = ",".join(country_codes)
    if level: params["importance"] = level
    try:
        response = httpx.get(f"{BASE_URL}/api/calendar", params=params, timeout=15.0)
        response.raise_for_status()
        payload = response.json()
        if isinstance(payload, dict):
            payload = payload.get("events", payload.get("data", []))
        if not isinstance(payload, list):
            raise ValueError("Unexpected calendar response format")
        events = [_normalize_event(item) for item in payload if isinstance(item, dict)]
        result = {
            "events": events, "source": "Biquote", "sourceUrl": f"{BASE_URL}/api/calendar",
            "updated_at": datetime.now(timezone.utc).isoformat(),
            "stale": False, "cached": False, "count": len(events),
        }
        with _cache_lock:
            _cache[key] = (monotonic(), result)
        return result
    except Exception as exc:
        with _cache_lock:
            cached = _cache.get(key)
        if cached:
            result = dict(cached[1])
            result["stale"] = True
            result["cached"] = True
            result["warning"] = f"Live calendar unavailable; showing cached data: {exc}"
            return result
        raise RuntimeError(f"Biquote calendar request failed: {exc}") from exc
