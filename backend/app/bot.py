"""Background paper-trading bot. Explicitly started/stopped through the API."""
from datetime import datetime, timezone
from threading import Event, RLock, Thread

from .config import settings
from .hybrid_engine import analyze
from .market_data import SYMBOLS, get_candles, is_paper_supported
from .models import PaperOrderRequest
from .paper import broker
from .risk import size_position, quote_to_usd_rate
from .history import history_store


class PaperBot:
    def __init__(self):
        self._lock = RLock()
        self._stop = Event()
        self._thread = None
        self._last_processed_candle = {}
        self._state = {
            "running": False, "mode": "PAPER_ONLY", "timeframe": "1h",
            "symbols": [], "interval_seconds": 60, "min_score": 65,
            "last_scan": None, "last_error": None, "signals_seen": 0,
            "orders_created": 0, "duplicate_signals_skipped": 0, "last_actions": [],
        }

    def status(self):
        with self._lock:
            return dict(self._state, last_actions=list(self._state["last_actions"]))

    def start(self, symbols=None, timeframe="1h", interval_seconds=60, min_score=65):
        if symbols is None:
            symbols = [name for name in SYMBOLS if is_paper_supported(name)]
            if not symbols:
                raise ValueError("No markets are enabled for paper trading in the current data mode.")
        else:
            symbols = [s.upper() for s in symbols]
        if not symbols or any(s not in SYMBOLS for s in symbols):
            raise ValueError("Bot symbols contain an unsupported market.")
        unsupported_paper = [s for s in symbols if not is_paper_supported(s)]
        if unsupported_paper:
            raise ValueError(
                "Bot symbols are not enabled for paper trading in the current data mode: "
                + ", ".join(unsupported_paper)
            )
        if len(symbols) != len(set(symbols)):
            raise ValueError("Bot symbols must be unique; remove duplicate markets.")
        if timeframe not in {"1m", "5m", "15m", "1h", "4h", "1d"}:
            raise ValueError("Unsupported bot timeframe.")
        if not 30 <= interval_seconds <= 3600:
            raise ValueError("Scan interval must be between 30 and 3600 seconds.")
        if not 55 <= min_score <= 95:
            raise ValueError("Minimum signal score must be between 55 and 95.")
        if not settings.demo_only:
            raise ValueError("This build is configured for paper trading only.")
        with self._lock:
            if self._thread and self._thread.is_alive():
                return self.status()
            self._stop.clear()
            self._state.update({
                "running": True, "timeframe": timeframe, "symbols": symbols,
                "interval_seconds": interval_seconds, "min_score": min_score,
                "last_error": None, "last_actions": [],
            })
            self._thread = Thread(target=self._run, name="orbit-paper-bot", daemon=True)
            self._thread.start()
            return self.status()

    def stop(self):
        self._stop.set()
        with self._lock:
            self._state["running"] = False
        return self.status()

    def _run(self):
        try:
            while not self._stop.is_set():
                self._scan_once()
                with self._lock:
                    interval = self._state["interval_seconds"]
                self._stop.wait(interval)
        finally:
            with self._lock:
                self._state["running"] = False

    def _record_history(self, signal, candle_time, decision, reason=None, order_id=None):
        try:
            history_store.record(signal, candle_time, decision, reason, order_id)
        except Exception as exc:
            with self._lock:
                self._state["last_error"] = f"History persistence error: {exc}"

    def _scan_once(self):
        with self._lock:
            symbols = list(self._state["symbols"])
            timeframe = self._state["timeframe"]
            min_score = self._state["min_score"]
        actions = []
        try:
            for symbol in symbols:
                if self._stop.is_set():
                    break
                candles = get_candles(symbol, timeframe, 250)
                signal = analyze(symbol, timeframe, candles)
                candle_key = candles[-1].timestamp.isoformat()
                with self._lock:
                    self._state["signals_seen"] += 1
                if signal.action not in {"buy", "sell"} or signal.score < min_score:
                    reason = "No qualifying signal"
                    self._record_history(signal, candle_key, "skipped", reason)
                    actions.append({"symbol": symbol, "action": "skip", "reason": reason})
                    continue
                # Only one bot decision per symbol/timeframe candle, even if scans repeat.
                dedup_key = (symbol, timeframe)
                with self._lock:
                    if self._last_processed_candle.get(dedup_key) == candle_key:
                        self._state["duplicate_signals_skipped"] += 1
                        reason = "Signal already processed for this candle"
                        self._record_history(signal, candle_key, "duplicate_skipped", reason)
                        actions.append({"symbol": symbol, "action": "skip", "reason": reason})
                        continue
                    self._last_processed_candle[dedup_key] = candle_key
                account = broker.account()
                stop = signal.stop_loss
                target = signal.take_profit_2 or signal.take_profit_1
                if stop is None or target is None:
                    reason = "Signal has no valid exits"
                    self._record_history(signal, candle_key, "skipped", reason)
                    actions.append({"symbol": symbol, "action": "skip", "reason": reason})
                    continue
                sizing = size_position(
                    account["equity"], signal.entry, stop,
                    risk_pct=min(0.5, settings.max_risk_per_trade_pct),
                    max_risk_pct=settings.max_risk_per_trade_pct,
                    quote_to_usd=quote_to_usd_rate(symbol, stop),
                )
                if not sizing.approved:
                    self._record_history(signal, candle_key, "risk_rejected", sizing.reason)
                    actions.append({"symbol": symbol, "action": "skip", "reason": sizing.reason})
                    continue
                request = PaperOrderRequest(
                    symbol=symbol, side=signal.action, quantity=sizing.quantity,
                    stop_loss=stop, take_profit=target,
                    timeframe=timeframe,
                )
                try:
                    order = broker.place(request)
                    actions.append({"symbol": symbol, "action": "paper_order", "order_id": order["id"],
                                    "side": signal.action, "score": signal.score})
                    with self._lock:
                        self._state["orders_created"] += 1
                    self._record_history(signal, candle_key, "paper_order_created", None, order["id"])
                except ValueError as exc:
                    self._record_history(signal, candle_key, "order_rejected", str(exc))
                    actions.append({"symbol": symbol, "action": "skip", "reason": str(exc)})
            with self._lock:
                self._state["last_scan"] = datetime.now(timezone.utc).isoformat()
                self._state["last_error"] = None
                self._state["last_actions"] = actions[-20:]
        except Exception as exc:
            with self._lock:
                self._state["last_error"] = str(exc)
                self._state["last_scan"] = datetime.now(timezone.utc).isoformat()


paper_bot = PaperBot()
