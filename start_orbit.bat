@echo off
setlocal
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0mt5_bridge\start_local.ps1"
if errorlevel 1 (
  echo.
  echo ORBIT startup failed. Read the error above.
  pause
  exit /b 1
)
echo.
echo ORBIT startup commands were launched.
pause
