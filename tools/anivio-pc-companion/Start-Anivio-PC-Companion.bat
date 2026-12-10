@echo off
title Anivio PC Anime4K Companion
cd /d "%~dp0"

echo Checking Windows Firewall rule for port 8765...
netsh advfirewall firewall show rule name="Anivio PC Companion" >nul 2>&1
if errorlevel 1 (
    netsh advfirewall firewall add rule name="Anivio PC Companion" dir=in action=allow protocol=TCP localport=8765 >nul 2>&1
    if errorlevel 1 (
        echo [Note] Run once as Administrator if your iPhone cannot connect over LAN/Hotspot,
        echo        or allow Python/port 8765 in Windows Defender Firewall.
    ) else (
        echo Firewall rule added for TCP port 8765.
    )
)

echo Starting Anivio PC Anime4K Companion...
python server.py
pause
