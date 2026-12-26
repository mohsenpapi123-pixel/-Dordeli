from pathlib import Path


def test_windows_launcher_reuses_persistent_api_token_without_silent_rotation():
    root = Path(__file__).resolve().parents[2]
    launcher = (root / "mt5_bridge" / "start_local.ps1").read_text(encoding="utf-8")
    assert r"$env:LOCALAPPDATA" in launcher
    assert "api_token.txt" in launcher
    assert "Reusing the saved ORBIT API token" in launcher
    assert "The saved ORBIT API token file exists but is invalid. It was NOT replaced." in launcher
    assert "Move-Item -Path $temporaryTokenPath -Destination $tokenPath" in launcher
    assert "icacls.exe" in launcher
    assert 'Write-Host " YOUR ORBIT API TOKEN (unchanged across restarts)"' in launcher
    assert "Write-Host $apiToken" in launcher
    assert '$env:ORBIT_API_TOKEN = $apiToken' in launcher
