import pytest

from app import news
from app.market_data import MarketDataUnavailable


class _Response:
    def __init__(self, payload):
        self.payload = payload

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self):
        return self.payload


def test_official_feed_registry_and_policy():
    assert {feed["source"] for feed in news.FEEDS} == {"Federal Reserve", "European Central Bank", "Bank of England"}
    assert all("actionforex" not in feed["url"].lower() for feed in news.FEEDS)
    bank_feed = next(feed for feed in news.FEEDS if feed["source"] == "Bank of England")
    assert bank_feed["url"] == "https://www.bankofengland.co.uk/rss/news"
    policy = news.SOURCE_POLICY.lower()
    assert "public domain" in policy
    assert "used free of charge" in policy
    assert "attributed" in policy
    assert "not a public-domain dedication" in policy
    assert "third-party" in policy


def test_read_feed_parses_rss_and_normalizes_timestamp(monkeypatch):
    payload = b"""<rss><channel><item>
      <title> Federal Reserve rate decision </title>
      <link>https://example.test/story</link>
      <pubDate>Mon, 01 Dec 2025 12:00:00 -0500</pubDate>
      <description><![CDATA[<p>Policy <strong>statement</strong> &amp; outlook</p>]]></description>
    </item></channel></rss>"""
    monkeypatch.setattr(news, "urlopen", lambda *args, **kwargs: _Response(payload))
    items = news._read_feed("Federal Reserve", "https://example.test/feed.xml")
    assert len(items) == 1
    assert items[0]["title"] == "Federal Reserve rate decision"
    assert items[0]["source"] == "Federal Reserve"
    assert items[0]["published_at"] == "2025-12-01T17:00:00+00:00"
    assert items[0]["summary"] == "Policy statement & outlook"


def test_read_feed_rejects_non_rss(monkeypatch):
    monkeypatch.setattr(news, "urlopen", lambda *args, **kwargs: _Response(b"<html/>"))
    with pytest.raises(MarketDataUnavailable, match="Invalid RSS"):
        news._read_feed("Federal Reserve", "https://example.test/feed.xml")


def test_news_aggregates_deduplicates_and_filters_topics(monkeypatch):
    news.clear_news_cache()
    responses = {
        "Federal Reserve": [
            {"title": "Federal Reserve interest rate decision", "url": "https://example.test/1",
             "source": "Federal Reserve", "published_at": "2025-01-02T00:00:00+00:00", "summary": ""},
        ],
        "Bank of England": [],
        "European Central Bank": [
            {"title": "Euro area inflation update", "url": "https://example.test/2",
             "source": "European Central Bank", "published_at": "2025-01-03T00:00:00+00:00", "summary": ""},
            {"title": "Federal Reserve interest rate decision duplicate", "url": "https://example.test/1",
             "source": "European Central Bank", "published_at": None, "summary": ""},
        ],
    }
    monkeypatch.setattr(news, "_read_feed", lambda source, url: responses[source])
    result = news.get_forex_news(force_refresh=True)
    assert len(result["items"]) == 2
    assert result["items"][0]["url"] == "https://example.test/2"
    assert result["items"][0]["topic"] == "inflation"
    assert "used free of charge" in result["source_policy"].lower()
    filtered = news.get_forex_news(topic="central_banks")
    assert len(filtered["items"]) == 1
    # The duplicate URL is last seen in the ECB feed, which is the retained record.
    assert filtered["items"][0]["source"] == "European Central Bank"
    news.clear_news_cache()


def test_news_raises_when_all_official_feeds_fail(monkeypatch):
    news.clear_news_cache()
    def fail(source, url):
        raise MarketDataUnavailable("offline")
    monkeypatch.setattr(news, "_read_feed", fail)
    with pytest.raises(MarketDataUnavailable, match="All configured official"):
        news.get_forex_news(force_refresh=True)
    news.clear_news_cache()


def test_news_returns_explicitly_stale_cache_when_all_feeds_fail(monkeypatch):
    news.clear_news_cache()
    responses = {
        "Federal Reserve": [
            {"title": "Federal Reserve rate decision", "url": "https://example.test/stale",
             "source": "Federal Reserve", "published_at": "2026-12-20T00:00:00+00:00",
             "summary": ""},
        ],
        "European Central Bank": [],
        "Bank of England": [],
    }
    monkeypatch.setattr(news, "_read_feed", lambda source, url: responses[source])
    fresh = news.get_forex_news(force_refresh=True)
    assert fresh["stale"] is False
    assert len(fresh["items"]) == 1

    def fail(source, url):
        raise MarketDataUnavailable("temporary outage")
    monkeypatch.setattr(news, "_read_feed", fail)
    stale = news.get_forex_news(force_refresh=True, topic="central_banks")
    assert stale["stale"] is True
    assert stale["items"][0]["url"] == "https://example.test/stale"
    assert stale["updated_at"] == fresh["updated_at"]
    assert stale["stale_age_seconds"] >= 0
    assert len(stale["warnings"]) == 3
    news.clear_news_cache()


def test_news_cache_hit_preserves_partial_feed_warnings(monkeypatch):
    news.clear_news_cache()
    def partial(source, url):
        if source == "European Central Bank":
            raise MarketDataUnavailable("ECB unavailable")
        return [{"title": "Fed employment outlook", "url": "https://example.test/fed",
                 "source": source, "published_at": None, "summary": ""}]
    monkeypatch.setattr(news, "_read_feed", partial)
    first = news.get_forex_news(force_refresh=True)
    cached = news.get_forex_news()
    assert first["stale"] is False
    assert cached["warnings"] == first["warnings"]
    assert len(cached["warnings"]) == 1
    news.clear_news_cache()
