from datetime import datetime, timezone
from threading import RLock

from .config import settings
from .market_data import get_candles, SYMBOLS, is_paper_supported
from .risk import size_position, quote_to_usd_rate
from .history import history_store


class PaperBroker:
    """In-memory paper broker. No exchange credentials or live order routes exist."""
    def __init__(self, trade_store=None):
        self.trade_store = trade_store
        if self.trade_store is not None:
            self.trade_store.mark_open_trades_interrupted()
        self.cash = settings.starting_cash
        self.orders = []
        self.next_id = 1
        self.lock = RLock()
        self.day = datetime.now(timezone.utc).date()
        self.day_start_equity = settings.starting_cash
        self.daily_realized_pnl = 0.0

    def _roll_day(self):
        today = datetime.now(timezone.utc).date()
        if today != self.day:
            self.day = today
            self.day_start_equity = self.cash
            self.daily_realized_pnl = 0.0

    def _refresh_positions(self):
        for order in self.orders:
            if order["status"] != "open":
                continue
            candle = get_candles(order["symbol"], order.get("timeframe", "1h"), 50)[-1]
            side = order["side"]
            stop_hit = candle.low <= order["stop_loss"] if side == "buy" else candle.high >= order["stop_loss"]
            target_hit = candle.high >= order["take_profit"] if side == "buy" else candle.low <= order["take_profit"]
            # Conservative same-candle assumption: if both levels are touched, stop-loss wins.
            if stop_hit or target_hit:
                exit_price = order["stop_loss"] if stop_hit else order["take_profit"]
                sign = 1 if side == "buy" else -1
                pnl_quote = (exit_price - order["entry_price"]) * order["quantity"] * sign
                pnl = pnl_quote * quote_to_usd_rate(order["symbol"], exit_price)
                closed_order = dict(order)
                closed_order.update({
                    "status": "closed",
                    "exit_price": exit_price,
                    "pnl": round(pnl, 8),
                    "closed_at": datetime.now(timezone.utc).isoformat(),
                    "close_reason": "stop_loss" if stop_hit else "take_profit",
                })
                if self.trade_store is not None:
                    self.trade_store.close_trade(closed_order)
                order.update(closed_order)
                self.cash += pnl
                self.daily_realized_pnl += pnl

    def account(self):
        with self.lock:
            self._roll_day()
            self._refresh_positions()
            unrealized = 0.0
            for order in self.orders:
                if order["status"] == "open":
                    current = get_candles(order["symbol"], order.get("timeframe", "1h"), 50)[-1].close
                    sign = 1 if order["side"] == "buy" else -1
                    unrealized_quote = (current - order["entry_price"]) * order["quantity"] * sign
                    unrealized += unrealized_quote * quote_to_usd_rate(order["symbol"], current)
            equity = self.cash + unrealized
            daily_pnl = self.daily_realized_pnl + unrealized
            return {
                "currency": "USD",
                "cash": round(self.cash, 2),
                "unrealized_pnl": round(unrealized, 2),
                "realized_pnl_today": round(self.daily_realized_pnl, 2),
                "daily_pnl": round(daily_pnl, 2),
                "equity": round(equity, 2),
                "daily_loss_limit": round(self.day_start_equity * settings.max_daily_loss_pct / 100, 2),
                "daily_loss_limit_reached": daily_pnl <= -(self.day_start_equity * settings.max_daily_loss_pct / 100),
                "mode": "PAPER_ONLY",
            }

    def place(self, request):
        with self.lock:
            self._roll_day()
            self._refresh_positions()
            account = self.account()
            if account["daily_loss_limit_reached"]:
                raise ValueError("Daily loss limit reached; new paper trades are paused until the next UTC day.")
            if request.symbol not in SYMBOLS:
                raise ValueError(f"Unsupported symbol: {request.symbol}")
            if not is_paper_supported(request.symbol):
                raise ValueError(
                    f"Paper trading is not enabled for {request.symbol} in "
                    f"{settings.market_data_mode} data mode."
                )
            price = get_candles(request.symbol, request.timeframe, 50)[-1].close

            if request.side == "buy" and not (request.stop_loss < price < request.take_profit):
                raise ValueError("For buy orders: stop_loss < current price < take_profit.")
            if request.side == "sell" and not (request.take_profit < price < request.stop_loss):
                raise ValueError("For sell orders: take_profit < current price < stop_loss.")
            if any(o["symbol"] == request.symbol and o["status"] == "open" for o in self.orders):
                raise ValueError(f"An open paper position already exists for {request.symbol}.")

            decision = size_position(
                account["equity"], price, request.stop_loss,
                risk_pct=settings.max_risk_per_trade_pct,
                max_risk_pct=settings.max_risk_per_trade_pct,
                quote_to_usd=quote_to_usd_rate(request.symbol, request.stop_loss),
            )
            if not decision.approved:
                raise ValueError(decision.reason)
            if request.quantity > decision.quantity:
                raise ValueError(
                    f"Requested quantity exceeds risk limit. Maximum allowed: {decision.quantity:.8f}"
                )

            conversion = quote_to_usd_rate(request.symbol, request.stop_loss)
            requested_risk = request.quantity * abs(price - request.stop_loss) * conversion
            open_risk = sum(
                float(order.get("risk_amount", 0.0))
                for order in self.orders if order["status"] == "open"
            )
            portfolio_risk_limit = account["equity"] * settings.max_total_open_risk_pct / 100.0
            if open_risk + requested_risk > portfolio_risk_limit:
                available_risk = max(0.0, portfolio_risk_limit - open_risk)
                raise ValueError(
                    "Total open paper-trade risk limit would be exceeded. "
                    + f"Available portfolio risk: ${available_risk:.2f}"
                )

            order = {
                "id": self.next_id,
                "symbol": request.symbol,
                "side": request.side,
                "timeframe": request.timeframe,
                "quantity": request.quantity,
                "entry_price": price,
                "stop_loss": request.stop_loss,
                "take_profit": request.take_profit,
                "risk_amount": round(requested_risk, 8),
                "status": "open",
                "pnl": 0.0,
                "created_at": datetime.now(timezone.utc).isoformat(),
            }
            if self.trade_store is not None:
                self.trade_store.record_open_trade(order)
            self.next_id += 1
            self.orders.append(order)
            return order

    def close_order(self, order_id):
        """Close an open paper position at the latest candle close."""
        with self.lock:
            self._roll_day()
            self._refresh_positions()
            order = next((item for item in self.orders if item["id"] == order_id), None)
            if order is None:
                raise ValueError(f"Paper order {order_id} was not found.")
            if order["status"] != "open":
                raise ValueError(f"Paper order {order_id} is already closed.")
            candle = get_candles(order["symbol"], order.get("timeframe", "1h"), 50)[-1]
            exit_price = candle.close
            if exit_price <= 0:
                raise ValueError("Latest market price is invalid; paper order was not closed.")
            sign = 1 if order["side"] == "buy" else -1
            pnl_quote = (exit_price - order["entry_price"]) * order["quantity"] * sign
            pnl = pnl_quote * quote_to_usd_rate(order["symbol"], exit_price)
            closed_order = dict(order)
            closed_order.update({
                "status": "closed",
                "exit_price": exit_price,
                "pnl": round(pnl, 8),
                "closed_at": datetime.now(timezone.utc).isoformat(),
                "close_reason": "manual",
            })
            if self.trade_store is not None:
                self.trade_store.close_trade(closed_order)
            order.update(closed_order)
            self.cash += pnl
            self.daily_realized_pnl += pnl
            return dict(order)

    def list_orders(self):
        with self.lock:
            self._refresh_positions()
            return [dict(order) for order in self.orders]


broker = PaperBroker(trade_store=history_store)
