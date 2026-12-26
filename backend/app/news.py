"""Forex macro/news headlines from official, attribution-friendly RSS feeds."""
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from html import unescape
import re
from threading import RLock
from urllib.request import Request, urlopen
import time
import xml.etree.ElementTree as ET

from .market_data import MarketDataUnavailable

# Both feeds publish official material with reuse terms documented by their publishers.
# Third-party marked material is outside these permissions and must be excluded.
FEEDS = [
    {"source": "Federal Reserve", "url": "https://www.federalreserve.gov/feeds/press_all.xml"},
    {"source": "European Central Bank", "url": "https://mid.ecb.europa.eu/rss/mid.xml"},
    {"source": "Bank of England", "url": "https://www.bankofengland.co.uk/rss/news"},
]
SOURCE_POLICY = (
    "Official-source feeds only. Federal Reserve Board website material is public domain unless otherwise indicated. "
    "ECB website information may be used free of charge when reproduced accurately and attributed to the European Central Bank; "
    "transformations must be disclosed, and named-author papers require prior written permission for republication. "
    "This is not a public-domain dedication. Original links and source attribution are retained; third-party marked material is excluded."
)
_CACHE_TTL = 300
_lock = RLock()
_cached = {"expires": 0.0, "items": None, "updated_at": None, "warnings": []}


def _parse_published(raw_date: str):
    if not raw_date:
        return None
    try:
        parsed = parsedate_to_datetime(raw_date)
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc).isoformat()
    except (TypeError, ValueError, OverflowError):
        try:
            parsed = datetime.fromisoformat(raw_date.replace("Z", "+00:00"))
            if parsed.tzinfo is None:
                parsed = parsed.replace(tzinfo=timezone.utc)
            return parsed.astimezone(timezone.utc).isoformat()
        except (TypeError, ValueError, OverflowError):
            return None


def _clean_summary(raw: str) -> str:
    """Convert RSS HTML fragments to readable plain text without markup."""
    value = unescape(raw or "")
    value = re.sub(r"(?is)<(script|style)\b[^>]*>.*?</\1>", " ", value)
    value = re.sub(r"(?s)<[^>]+>", " ", value)
    value = re.sub(r"\s+", " ", value).strip()
    return value[:500]


def _read_feed(source: str, url: str):
    request = Request(url, headers={"User-Agent": "OrbitTradeAI/0.2", "Accept": "application/rss+xml, application/xml"})
    try:
        with urlopen(request, timeout=8) as response:
            root = ET.fromstring(response.read())
    except Exception as exc:
        raise MarketDataUnavailable(f"News feed unavailable ({source}): {exc}") from exc
    channel = root.find("channel")
    if channel is None:
        raise MarketDataUnavailable(f"Invalid RSS response from {source}.")
    entries = []
    for item in channel.findall("item"):
        title = (item.findtext("title") or "").strip()
        link = (item.findtext("link") or "").strip()
        if not title or not link:
            continue
        description = _clean_summary(item.findtext("description") or "")
        entries.append({
            "title": title, "url": link, "source": source,
            "published_at": _parse_published((item.findtext("pubDate") or "").strip()),
            "summary": description[:500],
        })
    return entries


TOPIC_KEYWORDS = {
    "central_banks": ("central bank", "federal reserve", "fed ", "ecb", "boe", "boj", "rate decision", "interest rate", "monetary policy", "powell", "lagarde"),
    "economic_data": ("employment", "payroll", "jobs report", "gdp", "pmi", "retail sales", "economic growth", "unemployment", "claims", "industrial production"),
    "inflation": ("inflation", "cpi", "ppi", "consumer prices", "producer prices", "price pressures"),
    "geopolitics": ("geopolit", "war ", "conflict", "sanction", "tariff", "election", "trade dispute", "oil supply"),
}
TOPIC_LABELS = {
    "all": "All topics", "central_banks": "Central banks",
    "economic_data": "Economic data", "inflation": "Inflation",
    "geopolitics": "Geopolitics", "market_analysis": "Market analysis",
}


def classify_topic(title: str, summary: str = "") -> str:
    text = f"{title} {summary}".lower()
    for topic in ("central_banks", "inflation", "economic_data", "geopolitics"):
        if any(keyword in text for keyword in TOPIC_KEYWORDS[topic]):
            return topic
    return "market_analysis"


def get_forex_news(limit: int = 30, force_refresh: bool = False, topic: str = "all"):
    if not 1 <= limit <= 100:
        raise ValueError("limit must be between 1 and 100")
    if topic not in TOPIC_LABELS:
        raise ValueError("topic must be one of: " + ", ".join(TOPIC_LABELS))
    with _lock:
        if not force_refresh and _cached["items"] is not None and time.monotonic() < _cached["expires"]:
            cached_items = _cached["items"]
            selected = cached_items if topic == "all" else [item for item in cached_items if item.get("topic") == topic]
            return {
                "updated_at": _cached["updated_at"], "topic": topic,
                "topic_label": TOPIC_LABELS[topic], "available_topics": TOPIC_LABELS,
                "items": list(selected[:limit]), "source_policy": SOURCE_POLICY,
                "stale": False, "warnings": list(_cached.get("warnings", [])),
            }
        items, errors = [], []
        for feed in FEEDS:
            try:
                items.extend(_read_feed(feed["source"], feed["url"]))
            except MarketDataUnavailable as exc:
                errors.append(str(exc))
        if not items:
            # Keep last-known headlines during a temporary outage, with an explicit stale label.
            if _cached["items"] is not None:
                cached_items = _cached["items"]
                selected = cached_items if topic == "all" else [
                    item for item in cached_items if item.get("topic") == topic
                ]
                updated_at = _cached.get("updated_at")
                try:
                    age_seconds = max(0, int((datetime.now(timezone.utc) -
                        datetime.fromisoformat(updated_at)).total_seconds())) if updated_at else None
                except (TypeError, ValueError):
                    age_seconds = None
                return {
                    "updated_at": updated_at, "topic": topic,
                    "topic_label": TOPIC_LABELS[topic], "available_topics": TOPIC_LABELS,
                    "items": list(selected[:limit]), "source_policy": SOURCE_POLICY,
                    "stale": True, "stale_age_seconds": age_seconds, "warnings": errors,
                }
            raise MarketDataUnavailable("All configured official Forex news feeds are unavailable. " + "; ".join(errors))
        unique = {item["url"]: item for item in items}
        for item in unique.values():
            item["topic"] = classify_topic(item.get("title", ""), item.get("summary", ""))
            item["topic_label"] = TOPIC_LABELS[item["topic"]]
        ordered = sorted(unique.values(), key=lambda item: item["published_at"] or "", reverse=True)
        updated = datetime.now(timezone.utc).isoformat()
        _cached.update({
            "expires": time.monotonic() + _CACHE_TTL, "items": ordered,
            "updated_at": updated, "warnings": list(errors),
        })
        selected = ordered if topic == "all" else [item for item in ordered if item["topic"] == topic]
        return {
            "updated_at": updated, "topic": topic, "topic_label": TOPIC_LABELS[topic],
            "available_topics": TOPIC_LABELS, "items": selected[:limit],
            "source_policy": SOURCE_POLICY, "warnings": errors, "stale": False,
        }


def clear_news_cache():
    with _lock:
        _cached.update({"expires": 0.0, "items": None, "updated_at": None, "warnings": []})
