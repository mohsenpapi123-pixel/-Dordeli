from pathlib import Path


def test_windows_mt5_bridge_has_valid_python_syntax():
    bridge = Path(__file__).resolve().parents[2] / "mt5_bridge" / "run_bridge.py"
    source = bridge.read_text(encoding="utf-8")
    compile(source, str(bridge), "exec")
    assert "CANDLE_LIMIT = 500" in source
    assert "CANDLE_LIMIT + 1" in source

def test_mt5_epoch_timestamps_are_converted_directly_to_utc():
    import ast
    from datetime import datetime, timezone

    bridge = Path(__file__).resolve().parents[2] / "mt5_bridge" / "run_bridge.py"
    tree = ast.parse(bridge.read_text(encoding="utf-8"))
    function = next(
        node for node in tree.body
        if isinstance(node, ast.FunctionDef) and node.name == "_utc_iso"
    )
    isolated = ast.Module(
        body=[
            ast.ImportFrom(
                module="datetime",
                names=[ast.alias(name="datetime"), ast.alias(name="timezone")],
                level=0,
            ),
            function,
        ],
        type_ignores=[],
    )
    isolated = ast.fix_missing_locations(isolated)
    namespace = {}
    exec(compile(isolated, str(bridge), "exec"), namespace)

    # MT5 supplies Unix epoch timestamps; their UTC instant must not be
    # shifted backwards by the broker's EET/EEST timezone offset.
    result = namespace["_utc_iso"](datetime(2026, 12, 26, 12, 0, tzinfo=timezone.utc).timestamp())
    assert result == "2026-12-26T12:00:00+00:00"


def test_mt5_bridge_account_feed_uses_read_apis_only():
    import ast

    bridge = Path(__file__).resolve().parents[2] / "mt5_bridge" / "run_bridge.py"
    tree = ast.parse(bridge.read_text(encoding="utf-8"))
    called = {
        node.func.attr
        for node in ast.walk(tree)
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
    }
    assert {"account_info", "positions_get", "history_deals_get"} <= called
    assert not ({"order_send", "order_check", "order_modify", "order_close"} & called)
