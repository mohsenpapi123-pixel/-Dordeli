"""SQLite-backed audit history for automated paper-bot decisions."""
import os
import sqlite3
from contextlib import closing
from pathlib import Path
from datetime import datetime, timezone
from threading import RLock


class SignalHistory:
    def __init__(self, db_path=None):
        configured = db_path or os.getenv("ORBIT_HISTORY_DB") or (Path(__file__).resolve().parents[1] / "orbit_trade_history.sqlite3")
        self.db_path = str(configured)
        self._lock = RLock()
        self._initialize()

    def _connect(self):
        if self.db_path != ":memory:":
            Path(self.db_path).expanduser().resolve().parent.mkdir(parents=True, exist_ok=True)
        connection = sqlite3.connect(self.db_path, timeout=10)
        connection.row_factory = sqlite3.Row
        return connection

    def _initialize(self):
        with self._lock, closing(self._connect()) as connection:
            connection.execute("""
                CREATE TABLE IF NOT EXISTS bot_signal_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    recorded_at TEXT NOT NULL,
                    candle_time TEXT NOT NULL,
                    symbol TEXT NOT NULL,
                    timeframe TEXT NOT NULL,
                    action TEXT NOT NULL,
                    score INTEGER NOT NULL,
                    entry REAL,
                    stop_loss REAL,
                    take_profit REAL,
                    decision TEXT NOT NULL,
                    reason TEXT,
                    order_id INTEGER
                )
            """)
            connection.execute("CREATE INDEX IF NOT EXISTS idx_bot_history_recorded ON bot_signal_history(recorded_at DESC)")
            connection.execute("""
                CREATE TABLE IF NOT EXISTS paper_trade_history (
                    trade_key TEXT PRIMARY KEY,
                    order_id INTEGER NOT NULL,
                    symbol TEXT NOT NULL,
                    side TEXT NOT NULL,
                    timeframe TEXT NOT NULL,
                    quantity REAL NOT NULL,
                    entry_price REAL NOT NULL,
                    exit_price REAL,
                    stop_loss REAL NOT NULL,
                    take_profit REAL NOT NULL,
                    risk_amount REAL NOT NULL,
                    pnl REAL NOT NULL DEFAULT 0,
                    status TEXT NOT NULL,
                    close_reason TEXT,
                    created_at TEXT NOT NULL,
                    closed_at TEXT
                )
            """)
            connection.execute("CREATE INDEX IF NOT EXISTS idx_paper_trades_closed ON paper_trade_history(status, closed_at DESC)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_paper_trades_symbol ON paper_trade_history(symbol, status)")
            connection.commit()

    def record(self, signal, candle_time, decision, reason=None, order_id=None):
        recorded_at = datetime.now(timezone.utc).isoformat()
        with self._lock, closing(self._connect()) as connection:
            cursor = connection.execute("""
                INSERT INTO bot_signal_history (recorded_at, candle_time, symbol, timeframe, action, score,
                    entry, stop_loss, take_profit, decision, reason, order_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, (recorded_at, str(candle_time), signal.symbol, signal.timeframe, signal.action,
                  int(signal.score), signal.entry, signal.stop_loss,
                  signal.take_profit_2 or signal.take_profit_1, decision, reason, order_id))
            connection.commit()
            return cursor.lastrowid

    @staticmethod
    def _trade_key(order):
        return f"{order['created_at']}|{order['id']}"

    def record_open_trade(self, order):
        """Persist a paper order before it becomes active in broker memory."""
        with self._lock, closing(self._connect()) as connection:
            connection.execute("""
                INSERT INTO paper_trade_history (
                    trade_key, order_id, symbol, side, timeframe, quantity,
                    entry_price, exit_price, stop_loss, take_profit, risk_amount,
                    pnl, status, close_reason, created_at, closed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, 0, 'open', NULL, ?, NULL)
                ON CONFLICT(trade_key) DO NOTHING
            """, (self._trade_key(order), order["id"], order["symbol"], order["side"],
                  order.get("timeframe", "1h"), order["quantity"], order["entry_price"],
                  order["stop_loss"], order["take_profit"], order["risk_amount"],
                  order["created_at"]))
            connection.commit()

    def mark_open_trades_interrupted(self):
        """Mark positions from a prior backend process; they are not resumed automatically."""
        with self._lock, closing(self._connect()) as connection:
            cursor = connection.execute("""
                UPDATE paper_trade_history
                SET status = 'interrupted', close_reason = 'backend_restart'
                WHERE status = 'open'
            """)
            connection.commit()
            return cursor.rowcount

    def close_trade(self, order):
        """Persist the final outcome of a previously recorded paper order."""
        with self._lock, closing(self._connect()) as connection:
            cursor = connection.execute("""
                UPDATE paper_trade_history
                SET exit_price = ?, pnl = ?, status = 'closed',
                    close_reason = ?, closed_at = ?
                WHERE trade_key = ? AND status = 'open'
            """, (order["exit_price"], order["pnl"], order["close_reason"],
                  order["closed_at"], self._trade_key(order)))
            if cursor.rowcount != 1:
                raise RuntimeError("Could not persist paper trade closure; refusing an unrecorded close.")
            connection.commit()

    def list_trades(self, limit=50, symbol=None, status=None):
        if not 1 <= limit <= 200:
            raise ValueError("Trade limit must be between 1 and 200.")
        clauses, params = [], []
        if symbol:
            clauses.append("symbol = ?")
            params.append(symbol.upper())
        if status:
            if status not in {"open", "closed", "interrupted"}:
                raise ValueError("Trade status must be open or closed.")
            clauses.append("status = ?")
            params.append(status)
        query = "SELECT * FROM paper_trade_history"
        if clauses:
            query += " WHERE " + " AND ".join(clauses)
        query += " ORDER BY COALESCE(closed_at, created_at) DESC LIMIT ?"
        params.append(limit)
        with self._lock, closing(self._connect()) as connection:
            return [dict(row) for row in connection.execute(query, params).fetchall()]

    def closed_trade_analytics(self, symbol=None):
        where = " WHERE status = 'closed'" + (" AND symbol = ?" if symbol else "")
        params = [symbol.upper()] if symbol else []
        with self._lock, closing(self._connect()) as connection:
            row = connection.execute("""
                SELECT COUNT(*) AS total,
                    SUM(CASE WHEN pnl > 0 THEN 1 ELSE 0 END) AS wins,
                    SUM(CASE WHEN pnl < 0 THEN 1 ELSE 0 END) AS losses,
                    SUM(pnl) AS net_pnl,
                    SUM(CASE WHEN pnl > 0 THEN pnl ELSE 0 END) AS gross_profit,
                    SUM(CASE WHEN pnl < 0 THEN pnl ELSE 0 END) AS gross_loss,
                    AVG(CASE WHEN risk_amount > 0 THEN pnl / risk_amount END) AS avg_r
                FROM paper_trade_history
            """ + where, params).fetchone()
        total = row["total"] or 0
        wins = row["wins"] or 0
        losses = row["losses"] or 0
        gross_profit = row["gross_profit"] or 0.0
        gross_loss = abs(row["gross_loss"] or 0.0)
        return {
            "closed_trade_count": total,
            "winning_trades": wins,
            "losing_trades": losses,
            "realized_pnl": round(row["net_pnl"] or 0.0, 8),
            "win_rate_pct": round(wins / total * 100, 2) if total else None,
            "profit_factor": round(gross_profit / gross_loss, 4) if gross_loss else None,
            "average_r_multiple": round(row["avg_r"], 4) if row["avg_r"] is not None else None,
        }

    def analytics(self, symbol=None):
        """Aggregate recorded decisions; these are not realized trading returns."""
        where = " WHERE symbol = ?" if symbol else ""
        params = [symbol.upper()] if symbol else []
        with self._lock, closing(self._connect()) as connection:
            total = connection.execute(
                "SELECT COUNT(*) FROM bot_signal_history" + where, params
            ).fetchone()[0]
            avg_score = connection.execute(
                "SELECT AVG(score) FROM bot_signal_history" + where, params
            ).fetchone()[0]
            decisions = connection.execute(
                "SELECT decision, COUNT(*) AS count FROM bot_signal_history" + where +
                " GROUP BY decision ORDER BY count DESC", params
            ).fetchall()
            actions = connection.execute(
                "SELECT action, COUNT(*) AS count FROM bot_signal_history" + where +
                " GROUP BY action ORDER BY count DESC", params
            ).fetchall()
            symbols = connection.execute(
                "SELECT symbol, COUNT(*) AS count FROM bot_signal_history" + where +
                " GROUP BY symbol ORDER BY count DESC", params
            ).fetchall()
            reasons = connection.execute(
                "SELECT reason, COUNT(*) AS count FROM bot_signal_history" +
                ((" WHERE reason IS NOT NULL AND reason != '' AND symbol = ?") if symbol else
                 " WHERE reason IS NOT NULL AND reason != ''") +
                " GROUP BY reason ORDER BY count DESC LIMIT 10", params
            ).fetchall()
        decision_counts = {row["decision"]: row["count"] for row in decisions}
        return {
            "total_decisions": total,
            "average_signal_score": round(avg_score, 2) if avg_score is not None else None,
            "paper_orders_created": decision_counts.get("paper_order_created", 0),
            "decisions_by_type": [{"decision": row["decision"], "count": row["count"]} for row in decisions],
            "signals_by_action": [{"action": row["action"], "count": row["count"]} for row in actions],
            "decisions_by_symbol": [{"symbol": row["symbol"], "count": row["count"]} for row in symbols],
            "top_rejection_reasons": [{"reason": row["reason"], "count": row["count"]} for row in reasons],
            "performance_note": "Win rate and realized P/L use only persisted closed paper trades. Decision counts are separate. Paper trading is simulated and excludes any fees not modeled by the paper broker."
        }

    def list(self, limit=50, symbol=None):
        if not 1 <= limit <= 200:
            raise ValueError("History limit must be between 1 and 200.")
        query = "SELECT * FROM bot_signal_history"
        params = []
        if symbol:
            query += " WHERE symbol = ?"
            params.append(symbol.upper())
        query += " ORDER BY id DESC LIMIT ?"
        params.append(limit)
        with self._lock, closing(self._connect()) as connection:
            return [dict(row) for row in connection.execute(query, params).fetchall()]


history_store = SignalHistory()
